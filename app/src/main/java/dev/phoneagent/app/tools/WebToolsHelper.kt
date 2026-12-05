package dev.phoneagent.app.tools

import dev.phoneagent.app.security.SecretRedactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class WebSearchHit(
    val title: String,
    val url: String,
    val snippet: String,
    val source: String = "web",
)

data class RssNewsItem(
    val title: String,
    val url: String,
    val publishedAt: String,
    val source: String,
)

class WebToolsHelper(
    private val client: OkHttpClient,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private data class CachedRates(val fetchedAtMs: Long, val rates: Map<String, Double>)
    private val currencyCache = ConcurrentHashMap<String, CachedRates>()

    suspend fun webSearch(query: String): ToolExecutionResult = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", "Search query is empty") },
                displaySummary = "Search query is empty",
            )
        }

        val hits = collectFreeSearchHits(cleanQuery, maxHits = 8)
        if (hits.isEmpty()) {
            return@withContext ToolExecutionResult(
                ok = false,
                output = buildJsonObject {
                    put("query", cleanQuery)
                    put("error", "No live web results found (check internet connectivity).")
                },
                displaySummary = "No web results for: $cleanQuery",
                usedBackend = "FreeWebSearch",
            )
        }

        val resultsJson = buildJsonArray {
            hits.forEach { hit ->
                add(
                    buildJsonObject {
                        put("title", SecretRedactor.redact(hit.title))
                        put("url", hit.url)
                        put("snippet", SecretRedactor.redact(hit.snippet))
                        put("source", hit.source)
                    }
                )
            }
        }
        val instantSummary = hits.firstOrNull { it.snippet.isNotBlank() }?.snippet.orEmpty()
        ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("query", cleanQuery)
                put("count", hits.size)
                if (instantSummary.isNotBlank()) put("topSnippet", SecretRedactor.redact(instantSummary))
                put("results", resultsJson)
            },
            displaySummary = "Free web search (${hits.size} results): $cleanQuery",
            usedBackend = "FreeWebSearch",
        )
    }

    suspend fun deepResearch(topic: String, focusAngles: List<String> = emptyList()): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            val cleanTopic = topic.trim()
            if (cleanTopic.isEmpty()) {
                return@withContext ToolExecutionResult(
                    ok = false,
                    output = buildJsonObject { put("error", "Research topic is empty") },
                    displaySummary = "Research topic is empty",
                )
            }

            val queries = buildList {
                add(cleanTopic)
                if (focusAngles.isNotEmpty()) {
                    focusAngles.take(2).forEach { angle ->
                        if (angle.isNotBlank()) add("$cleanTopic ${angle.trim()}")
                    }
                } else {
                    add("$cleanTopic overview guide")
                    add("$cleanTopic latest news 2026")
                }
            }.distinct()

            val searchBatches = coroutineScope {
                queries.map { q -> async { collectFreeSearchHits(q, maxHits = 5) } }.awaitAll()
            }

            val uniqueHits = LinkedHashMap<String, WebSearchHit>()
            searchBatches.flatten().forEach { hit ->
                if (hit.url.startsWith("http") && !uniqueHits.containsKey(hit.url)) {
                    uniqueHits[hit.url] = hit
                }
            }

            val toExtract = uniqueHits.values.take(4)
            val extracts = coroutineScope {
                toExtract.map { hit ->
                    async {
                        val page = readWebpage(hit.url, maxChars = 3500)
                        hit to if (page.ok) {
                            page.output["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        } else {
                            hit.snippet
                        }
                    }
                }.awaitAll()
            }

            val sourcesJson = buildJsonArray {
                uniqueHits.values.take(10).forEach { hit ->
                    add(
                        buildJsonObject {
                            put("title", SecretRedactor.redact(hit.title))
                            put("url", hit.url)
                            put("snippet", SecretRedactor.redact(hit.snippet))
                        }
                    )
                }
            }

            val extractedJson = buildJsonArray {
                extracts.forEach { (hit, text) ->
                    if (text.isNotBlank()) {
                        add(
                            buildJsonObject {
                                put("title", SecretRedactor.redact(hit.title))
                                put("url", hit.url)
                                put("excerpt", SecretRedactor.redact(text.take(3500)))
                            }
                        )
                    }
                }
            }

            if (uniqueHits.isEmpty()) {
                return@withContext ToolExecutionResult(
                    ok = false,
                    output = buildJsonObject { put("error", "Could not gather web sources for $cleanTopic") },
                    displaySummary = "Deep research failed (no sources)",
                    usedBackend = "FreeDeepResearch",
                )
            }

            ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    put("topic", cleanTopic)
                    put("queriesRun", buildJsonArray { queries.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    put("sourceCount", uniqueHits.size)
                    put("extractedPages", extractedJson)
                    put("sources", sourcesJson)
                },
                displaySummary = "Deep Research gathered ${uniqueHits.size} sources (${extracts.size} extracted)",
                usedBackend = "FreeDeepResearch",
            )
        }

    suspend fun searchPlaces(query: String, lat: Double? = null, lon: Double? = null): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            val clean = query.trim()
            if (clean.isEmpty()) {
                return@withContext ToolExecutionResult(
                    ok = false,
                    output = buildJsonObject { put("error", "Place query is empty") },
                    displaySummary = "Place query is empty",
                )
            }
            val enc = URLEncoder.encode(clean, "UTF-8")
            val viewbox = if (lat != null && lon != null) {
                String.format(Locale.US, "&viewbox=%.4f,%.4f,%.4f,%.4f&bounded=0", lon - 0.35, lat + 0.35, lon + 0.35, lat - 0.35)
            } else {
                ""
            }
            val url = "https://nominatim.openstreetmap.org/search?q=$enc&format=jsonv2&addressdetails=1&extratags=1&limit=8$viewbox"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "PhoneAgentAndroid/0.5 (local-assistant)")
                .get()
                .build()

            runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@withContext ToolExecutionResult(
                            ok = false,
                            output = buildJsonObject { put("error", "Places lookup HTTP ${resp.code}") },
                            displaySummary = "Places lookup failed (HTTP ${resp.code})",
                            usedBackend = "OpenStreetMap",
                        )
                    }
                    val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
                    val places = buildJsonArray {
                        arr.forEach { el ->
                            val o = el.jsonObject
                            val pLat = o["lat"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                            val pLon = o["lon"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                            val extra = o["extratags"]?.jsonObject
                            add(
                                buildJsonObject {
                                    put("name", o["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank {
                                        o["display_name"]?.jsonPrimitive?.contentOrNull.orEmpty().substringBefore(",")
                                    })
                                    put("address", o["display_name"]?.jsonPrimitive?.contentOrNull.orEmpty())
                                    put("category", listOfNotNull(
                                        o["category"]?.jsonPrimitive?.contentOrNull,
                                        o["type"]?.jsonPrimitive?.contentOrNull,
                                    ).joinToString("/"))
                                    pLat?.let { put("latitude", it) }
                                    pLon?.let { put("longitude", it) }
                                    if (lat != null && lon != null && pLat != null && pLon != null) {
                                        put("distanceKm", ((haversineKm(lat, lon, pLat, pLon) * 10.0).toInt() / 10.0))
                                    }
                                    extra?.get("opening_hours")?.jsonPrimitive?.contentOrNull?.let { put("openingHours", it) }
                                    extra?.get("phone")?.jsonPrimitive?.contentOrNull?.let { put("phone", it) }
                                    extra?.get("website")?.jsonPrimitive?.contentOrNull?.let { put("website", it) }
                                }
                            )
                        }
                    }
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("query", clean)
                            put("count", arr.size)
                            put("places", places)
                        },
                        displaySummary = "Found ${arr.size} place(s) for '$clean'",
                        usedBackend = "OpenStreetMap",
                    )
                }
            }.getOrElse { err ->
                ToolExecutionResult(
                    ok = false,
                    output = buildJsonObject { put("error", err.message ?: "Places search failed") },
                    displaySummary = "Places search error",
                    usedBackend = "OpenStreetMap",
                )
            }
        }

    suspend fun youtubeInfo(urlOrQuery: String): ToolExecutionResult = withContext(Dispatchers.IO) {
        val raw = urlOrQuery.trim()
        if (raw.isEmpty()) {
            return@withContext ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", "Provide a YouTube URL or search query") },
                displaySummary = "Empty YouTube query",
            )
        }

        val isUrl = raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true) ||
            raw.contains("youtu.be/") ||
            raw.contains("youtube.com/")

        if (!isUrl) {
            val hits = collectFreeSearchHits("site:youtube.com $raw", maxHits = 6)
            return@withContext ToolExecutionResult(
                ok = hits.isNotEmpty(),
                output = buildJsonObject {
                    put("query", raw)
                    put("videos", buildJsonArray {
                        hits.forEach { hit ->
                            add(
                                buildJsonObject {
                                    put("title", hit.title)
                                    put("url", hit.url)
                                    put("snippet", hit.snippet)
                                }
                            )
                        }
                    })
                },
                displaySummary = if (hits.isNotEmpty()) "Found ${hits.size} YouTube videos" else "No YouTube videos found",
                usedBackend = "YouTubeFree",
            )
        }

        val targetUrl = if (raw.startsWith("http", ignoreCase = true)) raw else "https://$raw"
        val err = validatePublicHttpUrl(targetUrl)
        if (err != null) {
            return@withContext ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", err) },
                displaySummary = err,
            )
        }

        val encUrl = URLEncoder.encode(targetUrl, "UTF-8")
        val oembedReq = Request.Builder()
            .url("https://www.youtube.com/oembed?url=$encUrl&format=json")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) PhoneAgent/0.5")
            .get()
            .build()

        var title = ""
        var author = ""
        runCatching {
            client.newCall(oembedReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    author = obj["author_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                }
            }
        }

        var description = ""
        var captionExcerpt = ""
        runCatching {
            val pageReq = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) PhoneAgent/0.5")
                .header("Accept-Language", "en-US,en;q=0.9")
                .get()
                .build()
            client.newCall(pageReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val html = resp.body?.string().orEmpty().take(450_000)
                    val descMatch = Regex("""<meta\s+name="description"\s+content="([^"]*)"""").find(html)
                    description = decodeHtmlEntities(descMatch?.groupValues?.getOrNull(1).orEmpty()).take(1500)
                    val captionMatch = Regex(""""captionTracks":\[\{"baseUrl":"([^"]+)"""").find(html)
                    val captionUrlRaw = captionMatch?.groupValues?.getOrNull(1)
                        ?.replace("\\u0026", "&")
                    if (!captionUrlRaw.isNullOrBlank() && validatePublicHttpUrl(captionUrlRaw) == null) {
                        val capReq = Request.Builder().url(captionUrlRaw).get().build()
                        client.newCall(capReq).execute().use { cResp ->
                            if (cResp.isSuccessful) {
                                val xml = cResp.body?.string().orEmpty().take(120_000)
                                captionExcerpt = Regex("""<text[^>]*>(.*?)</text>""", RegexOption.DOT_MATCHES_ALL)
                                    .findAll(xml)
                                    .map { decodeHtmlEntities(it.groupValues[1]) }
                                    .joinToString(" ")
                                    .replace(Regex("""\s+"""), " ")
                                    .take(4000)
                            }
                        }
                    }
                }
            }
        }

        val ok = title.isNotBlank() || description.isNotBlank() || captionExcerpt.isNotBlank()
        ToolExecutionResult(
            ok = ok,
            output = buildJsonObject {
                put("url", targetUrl)
                if (title.isNotBlank()) put("title", title)
                if (author.isNotBlank()) put("channel", author)
                if (description.isNotBlank()) put("description", description)
                if (captionExcerpt.isNotBlank()) put("transcriptExcerpt", captionExcerpt)
            },
            displaySummary = if (title.isNotBlank()) "YouTube: $title" else "Fetched YouTube info",
            usedBackend = "YouTubeFree",
        )
    }

    suspend fun newsBriefing(
        topicOrQuery: String? = null,
        cryptoIds: String? = null,
        stockSymbol: String? = null,
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        val cleanTopic = topicOrQuery?.trim().orEmpty()
        val newsItems = mutableListOf<RssNewsItem>()
        val cryptoJson = buildJsonObject {
            val ids = cryptoIds?.split(",")?.map { it.trim().lowercase(Locale.US) }?.filter { it.isNotEmpty() }.orEmpty()
            if (ids.isNotEmpty()) {
                val url = "https://api.coingecko.com/api/v3/simple/price?ids=${URLEncoder.encode(ids.joinToString(","), "UTF-8")}&vs_currencies=usd,eur&include_24hr_change=true"
                runCatching {
                    client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                            obj.forEach { (k, v) -> put(k, v) }
                        }
                    }
                }
            }
        }

        val stockJson = buildJsonObject {
            val sym = stockSymbol?.trim()?.uppercase(Locale.US).orEmpty()
            if (sym.isNotEmpty() && sym.matches(Regex("""^[A-Z0-9.\-^]{1,12}$"""))) {
                val url = "https://query1.finance.yahoo.com/v8/finance/chart/${URLEncoder.encode(sym, "UTF-8")}?interval=1d&range=5d"
                runCatching {
                    client.newCall(
                        Request.Builder()
                            .url(url)
                            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) PhoneAgent/0.5")
                            .get()
                            .build()
                    ).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                            val meta = root["chart"]?.jsonObject?.get("result")?.jsonArray
                                ?.firstOrNull()?.jsonObject?.get("meta")?.jsonObject
                            if (meta != null) {
                                put("symbol", meta["symbol"]?.jsonPrimitive?.contentOrNull ?: sym)
                                meta["currency"]?.jsonPrimitive?.contentOrNull?.let { put("currency", it) }
                                meta["regularMarketPrice"]?.jsonPrimitive?.doubleOrNull?.let { put("price", it) }
                                meta["chartPreviousClose"]?.jsonPrimitive?.doubleOrNull?.let { put("previousClose", it) }
                            }
                        }
                    }
                }
            }
        }

        if (cleanTopic.isNotEmpty() || (cryptoJson.isEmpty() && stockJson.isEmpty())) {
            val rssUrl = buildGoogleNewsRssUrl(cleanTopic)
            runCatching {
                client.newCall(
                    Request.Builder()
                        .url(rssUrl)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) PhoneAgent/0.5")
                        .get()
                        .build()
                ).execute().use { resp ->
                    if (resp.isSuccessful) {
                        newsItems += parseRssItems(resp.body?.string().orEmpty().take(200_000), limit = 8)
                    }
                }
            }
        }

        val ok = newsItems.isNotEmpty() || cryptoJson.isNotEmpty() || stockJson.isNotEmpty()
        ToolExecutionResult(
            ok = ok,
            output = buildJsonObject {
                if (cleanTopic.isNotBlank()) put("topic", cleanTopic)
                if (newsItems.isNotEmpty()) {
                    put("headlines", buildJsonArray {
                        newsItems.forEach { n ->
                            add(buildJsonObject {
                                put("title", n.title)
                                put("source", n.source)
                                put("publishedAt", n.publishedAt)
                                put("url", n.url)
                            })
                        }
                    })
                }
                if (cryptoJson.isNotEmpty()) put("crypto", cryptoJson)
                if (stockJson.isNotEmpty()) put("stock", stockJson)
            },
            displaySummary = buildString {
                if (newsItems.isNotEmpty()) append("${newsItems.size} news headlines")
                if (cryptoJson.isNotEmpty()) append(if (isNotEmpty()) ", crypto quotes" else "Crypto quotes")
                if (stockJson.isNotEmpty()) append(if (isNotEmpty()) ", stock quote" else "Stock quote")
                if (isEmpty()) append("No briefing data available")
            },
            usedBackend = "FreeFeeds",
        )
    }

    suspend fun dictionaryLookup(word: String): ToolExecutionResult = withContext(Dispatchers.IO) {
        val clean = word.trim().lowercase(Locale.US)
        if (clean.isEmpty()) {
            return@withContext ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", "Word cannot be empty") },
                displaySummary = "Empty word",
            )
        }
        val enc = URLEncoder.encode(clean, "UTF-8")
        val req = Request.Builder()
            .url("https://api.dictionaryapi.dev/api/v2/entries/en/$enc")
            .get()
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext ToolExecutionResult(
                        ok = false,
                        output = buildJsonObject { put("error", "Word '$clean' not found (HTTP ${resp.code})") },
                        displaySummary = "No definition found for '$clean'",
                        usedBackend = "DictionaryAPI",
                    )
                }
                val entry = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray.firstOrNull()?.jsonObject
                    ?: return@withContext ToolExecutionResult(
                        ok = false,
                        output = buildJsonObject { put("error", "Empty dictionary entry") },
                        displaySummary = "No definition found",
                    )
                val phonetic = entry["phonetic"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val meanings = entry["meanings"]?.jsonArray.orEmpty()
                val formatted = buildJsonArray {
                    meanings.take(4).forEach { mEl ->
                        val m = mEl.jsonObject
                        val pos = m["partOfSpeech"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val defs = m["definitions"]?.jsonArray.orEmpty().take(3).mapNotNull { d ->
                            d.jsonObject["definition"]?.jsonPrimitive?.contentOrNull
                        }
                        add(
                            buildJsonObject {
                                put("partOfSpeech", pos)
                                put("definitions", buildJsonArray { defs.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                            }
                        )
                    }
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("word", clean)
                        if (phonetic.isNotBlank()) put("phonetic", phonetic)
                        put("meanings", formatted)
                    },
                    displaySummary = "Defined '$clean'",
                    usedBackend = "DictionaryAPI",
                )
            }
        }.getOrElse { err ->
            ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", err.message ?: "Dictionary lookup failed") },
                displaySummary = "Dictionary error",
                usedBackend = "DictionaryAPI",
            )
        }
    }

    suspend fun convertCurrency(amount: Double, fromCurrency: String, toCurrency: String): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            val from = fromCurrency.trim().uppercase(Locale.US)
            val to = toCurrency.trim().uppercase(Locale.US)
            if (from.length !in 3..5 || to.length !in 3..5) {
                return@withContext ToolExecutionResult(
                    ok = false,
                    output = buildJsonObject { put("error", "Use 3-letter ISO currency codes (e.g., USD, EUR, TRY, JPY)") },
                    displaySummary = "Invalid currency code",
                )
            }
            val now = System.currentTimeMillis()
            val cached = currencyCache[from]
            val rates = if (cached != null && now - cached.fetchedAtMs < 3_600_000L) {
                cached.rates
            } else {
                val req = Request.Builder()
                    .url("https://open.er-api.com/v6/latest/${URLEncoder.encode(from, "UTF-8")}")
                    .get()
                    .build()
                val fetched = runCatching {
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                        val rateObj = root["rates"]?.jsonObject ?: return@use null
                        rateObj.mapValues { (_, v) -> v.jsonPrimitive.doubleOrNull ?: 0.0 }
                            .filterValues { it > 0.0 }
                    }
                }.getOrNull()
                if (fetched == null) {
                    return@withContext ToolExecutionResult(
                        ok = false,
                        output = buildJsonObject { put("error", "Unable to fetch live FX rates for $from") },
                        displaySummary = "Currency rate lookup failed",
                        usedBackend = "OpenExchangeRatesFree",
                    )
                }
                currencyCache[from] = CachedRates(now, fetched)
                fetched
            }
            val rate = rates[to]
                ?: return@withContext ToolExecutionResult(
                    ok = false,
                    output = buildJsonObject { put("error", "Unknown target currency: $to") },
                    displaySummary = "Unknown currency: $to",
                )
            val converted = amount * rate
            ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    put("amount", amount)
                    put("from", from)
                    put("to", to)
                    put("rate", rate)
                    put("result", converted)
                },
                displaySummary = String.format(Locale.US, "%.2f %s = %.2f %s", amount, from, converted, to),
                usedBackend = "OpenExchangeRatesFree",
            )
        }

    suspend fun readWebpage(rawUrl: String, maxChars: Int = 6000): ToolExecutionResult = withContext(Dispatchers.IO) {
        val url = rawUrl.trim()
        val validationError = validatePublicHttpUrl(url)
        if (validationError != null) {
            return@withContext ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", validationError) },
                displaySummary = validationError,
            )
        }

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) PhoneAgent/0.5")
            .get()
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext ToolExecutionResult(
                        ok = false,
                        output = buildJsonObject { put("error", "HTTP ${resp.code}") },
                        displaySummary = "Failed to fetch URL (HTTP ${resp.code})",
                    )
                }
                val finalUrl = resp.request.url.toString()
                val postRedirectError = validatePublicHttpUrl(finalUrl)
                if (postRedirectError != null) {
                    return@withContext ToolExecutionResult(
                        ok = false,
                        output = buildJsonObject { put("error", postRedirectError) },
                        displaySummary = postRedirectError,
                    )
                }
                val rawBody = resp.body?.string().orEmpty().take(250_000)
                val cleanText = stripHtml(rawBody).take(maxChars)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("url", SecretRedactor.redact(finalUrl))
                        put("content", SecretRedactor.redact(cleanText))
                    },
                    displaySummary = "Read webpage (${cleanText.length} chars)",
                    usedBackend = "Network",
                )
            }
        }.getOrElse { err ->
            ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", err.message ?: "Fetch failed") },
                displaySummary = "Webpage read error",
            )
        }
    }

    suspend fun getWeather(
        locationName: String?,
        lat: Double? = null,
        lon: Double? = null,
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        var resolvedLat = lat
        var resolvedLon = lon
        var resolvedLabel = locationName?.trim().orEmpty()

        if ((resolvedLat == null || resolvedLon == null) && resolvedLabel.isNotEmpty()) {
            val encoded = URLEncoder.encode(resolvedLabel, "UTF-8")
            val geoReq = Request.Builder()
                .url("https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json")
                .get()
                .build()
            val geoOk = runCatching {
                client.newCall(geoReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    val first = root["results"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@use false
                    resolvedLat = first["latitude"]?.jsonPrimitive?.doubleOrNull
                    resolvedLon = first["longitude"]?.jsonPrimitive?.doubleOrNull
                    val name = first["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val country = first["country"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (name.isNotBlank()) {
                        resolvedLabel = listOf(name, country).filter { it.isNotBlank() }.joinToString(", ")
                    }
                    resolvedLat != null && resolvedLon != null
                }
            }.getOrDefault(false)

            if (!geoOk) {
                return@withContext ToolExecutionResult(
                    ok = false,
                    output = buildJsonObject { put("error", "Could not find location: $resolvedLabel") },
                    displaySummary = "Location not found: $resolvedLabel",
                )
            }
        }

        if (resolvedLat == null || resolvedLon == null) {
            return@withContext ToolExecutionResult(
                ok = false,
                output = buildJsonObject {
                    put("error", "Specify a city/location or grant location permission for current weather.")
                },
                displaySummary = "Location required for weather",
            )
        }

        val forecastUrl = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation,weather_code,wind_speed_10m&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=3",
            resolvedLat,
            resolvedLon,
        )
        val req = Request.Builder().url(forecastUrl).get().build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext ToolExecutionResult(
                        ok = false,
                        output = buildJsonObject { put("error", "Weather API HTTP ${resp.code}") },
                        displaySummary = "Weather error HTTP ${resp.code}",
                    )
                }
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val current = root["current"]?.jsonObject
                val temp = current?.get("temperature_2m")?.jsonPrimitive?.doubleOrNull
                val feels = current?.get("apparent_temperature")?.jsonPrimitive?.doubleOrNull
                val humidity = current?.get("relative_humidity_2m")?.jsonPrimitive?.intOrNull
                val wind = current?.get("wind_speed_10m")?.jsonPrimitive?.doubleOrNull
                val code = current?.get("weather_code")?.jsonPrimitive?.intOrNull ?: -1
                val condition = wmoCodeToText(code)
                val label = resolvedLabel.ifBlank { "%.2f, %.2f".format(Locale.US, resolvedLat, resolvedLon) }

                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("location", label)
                        put("condition", condition)
                        temp?.let { put("temperatureC", it) }
                        feels?.let { put("feelsLikeC", it) }
                        humidity?.let { put("humidityPercent", it) }
                        wind?.let { put("windKmh", it) }
                        root["daily"]?.let { put("dailyForecast", it) }
                    },
                    displaySummary = "$label: ${temp ?: "?"}C, $condition",
                    usedBackend = "OpenMeteo",
                )
            }
        }.getOrElse { err ->
            ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", err.message ?: "Weather fetch failed") },
                displaySummary = "Weather fetch failed",
            )
        }
    }

    private suspend fun collectFreeSearchHits(query: String, maxHits: Int): List<WebSearchHit> = coroutineScope {
        val enc = URLEncoder.encode(query, "UTF-8")
        val ddgHtmlFuture = async {
            runCatching {
                val req = Request.Builder()
                    .url("https://html.duckduckgo.com/html/?q=$enc")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) PhoneAgent/0.5")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) emptyList()
                    else parseDuckDuckGoHtml(resp.body?.string().orEmpty().take(200_000))
                }
            }.getOrDefault(emptyList())
        }

        val ddgInstantFuture = async {
            runCatching {
                val req = Request.Builder()
                    .url("https://api.duckduckgo.com/?q=$enc&format=json&no_html=1&skip_disambig=1")
                    .header("User-Agent", "PhoneAgentAndroid/0.5")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList()
                    val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    val hits = mutableListOf<WebSearchHit>()
                    val abs = obj["AbstractText"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val absUrl = obj["AbstractURL"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val heading = obj["Heading"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (abs.isNotBlank() && absUrl.isNotBlank()) {
                        hits += WebSearchHit(heading.ifBlank { query }, absUrl, abs, source = "instant")
                    }
                    obj["RelatedTopics"]?.jsonArray.orEmpty().take(3).forEach { rel ->
                        val ro = rel as? JsonObject ?: return@forEach
                        val txt = ro["Text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val u = ro["FirstURL"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (txt.isNotBlank() && u.isNotBlank()) {
                            hits += WebSearchHit(txt.take(70), u, txt, source = "instant")
                        }
                    }
                    hits
                }
            }.getOrDefault(emptyList())
        }

        val wikiFuture = async {
            runCatching {
                val req = Request.Builder()
                    .url("https://en.wikipedia.org/w/api.php?action=opensearch&search=$enc&limit=3&format=json")
                    .header("User-Agent", "PhoneAgentAndroid/0.5")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList()
                    val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
                    val titles = arr.getOrNull(1)?.jsonArray.orEmpty()
                    val urls = arr.getOrNull(3)?.jsonArray.orEmpty()
                    titles.indices.mapNotNull { i ->
                        val t = titles[i].jsonPrimitive.contentOrNull.orEmpty()
                        val u = urls.getOrNull(i)?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (t.isNotBlank() && u.isNotBlank()) {
                            WebSearchHit(t, u, "Wikipedia entry: $t", source = "wikipedia")
                        } else null
                    }
                }
            }.getOrDefault(emptyList())
        }

        val combined = LinkedHashMap<String, WebSearchHit>()
        (ddgInstantFuture.await() + ddgHtmlFuture.await() + wikiFuture.await()).forEach { hit ->
            if (!combined.containsKey(hit.url)) {
                combined[hit.url] = hit
            }
        }
        combined.values.take(maxHits)
    }

    companion object {
        private val BLOCKED_HOSTS = setOf(
            "localhost", "localhost.localdomain", "ip6-localhost", "ip6-loopback",
            "metadata", "metadata.google.internal", "169.254.169.254",
        )
        private val BLOCKED_SUFFIXES = listOf(".local", ".internal", ".localhost", ".lan", ".home", ".arpa")

        fun validatePublicHttpUrl(rawUrl: String): String? {
            if (rawUrl.isBlank() || rawUrl.length > 4096) return "Invalid URL length"
            val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return "Malformed URL"
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme != "http" && scheme != "https") return "Unsupported URL scheme: $scheme"
            if (!uri.userInfo.isNullOrEmpty()) return "URL must not contain embedded credentials"
            val host = uri.host?.trim()?.lowercase()?.trimEnd('.') ?: return "URL missing host"
            if (host in BLOCKED_HOSTS || BLOCKED_SUFFIXES.any { host.endsWith(it) }) {
                return "Blocked local/internal hostname: $host"
            }
            val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull()
                ?: return "Unable to resolve host: $host"
            for (addr in addresses) {
                if (isBlockedAddress(addr)) {
                    return "Blocked non-public IP address for host: $host"
                }
            }
            return null
        }

        fun decodeDuckDuckGoUrl(rawHref: String): String {
            val trimmed = decodeHtmlEntities(rawHref).trim()
            val normalized = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
            val uri = runCatching { URI(normalized) }.getOrNull() ?: return normalized
            val query = uri.rawQuery.orEmpty()
            query.split("&").forEach { param ->
                val idx = param.indexOf('=')
                if (idx > 0 && param.substring(0, idx) == "uddg") {
                    return runCatching { URLDecoder.decode(param.substring(idx + 1), "UTF-8") }
                        .getOrDefault(normalized)
                }
            }
            return normalized
        }

        fun parseDuckDuckGoHtml(html: String): List<WebSearchHit> {
            val linkRegex = Regex(
                """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
            )
            val snipRegex = Regex(
                """<a[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</a>""",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
            )
            val links = linkRegex.findAll(html).toList()
            val snips = snipRegex.findAll(html).map { stripHtml(it.groupValues[1]) }.toList()
            return links.mapIndexedNotNull { idx, m ->
                val url = decodeDuckDuckGoUrl(m.groupValues[1])
                if (!url.startsWith("http://") && !url.startsWith("https://")) return@mapIndexedNotNull null
                val title = stripHtml(m.groupValues[2])
                if (title.isBlank()) return@mapIndexedNotNull null
                WebSearchHit(
                    title = title,
                    url = url,
                    snippet = snips.getOrNull(idx).orEmpty(),
                    source = "duckduckgo",
                )
            }
        }

        fun buildGoogleNewsRssUrl(topicOrQuery: String): String {
            val clean = topicOrQuery.trim()
            if (clean.isEmpty()) return "https://news.google.com/rss?hl=en-US&gl=US&ceid=US:en"
            val section = when (clean.lowercase(Locale.US)) {
                "world" -> "WORLD"
                "business", "finance", "markets" -> "BUSINESS"
                "tech", "technology" -> "TECHNOLOGY"
                "science" -> "SCIENCE"
                "sports" -> "SPORTS"
                "health" -> "HEALTH"
                "entertainment" -> "ENTERTAINMENT"
                else -> null
            }
            return if (section != null) {
                "https://news.google.com/rss/headlines/section/topic/$section?hl=en-US&gl=US&ceid=US:en"
            } else {
                "https://news.google.com/rss/search?q=${URLEncoder.encode(clean, "UTF-8")}&hl=en-US&gl=US&ceid=US:en"
            }
        }

        fun parseRssItems(xml: String, limit: Int = 8): List<RssNewsItem> {
            val itemRegex = Regex("""<item>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
            fun tag(block: String, name: String): String {
                val r = Regex("""<$name[^>]*>(.*?)</$name>""", RegexOption.DOT_MATCHES_ALL)
                val raw = r.find(block)?.groupValues?.getOrNull(1).orEmpty()
                return decodeHtmlEntities(raw.removePrefix("<![CDATA[").removeSuffix("]]>")).trim()
            }
            return itemRegex.findAll(xml).take(limit).mapNotNull { m ->
                val block = m.groupValues[1]
                val title = tag(block, "title")
                val link = tag(block, "link")
                val pub = tag(block, "pubDate")
                val src = tag(block, "source").ifBlank { title.substringAfterLast(" - ", "") }
                if (title.isBlank()) null else RssNewsItem(title, link, pub, src)
            }.toList()
        }

        private fun isBlockedAddress(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress || addr.isMulticastAddress
            ) {
                return true
            }
            if (addr is Inet4Address) {
                val b = addr.address
                val first = b[0].toInt() and 0xFF
                val second = b[1].toInt() and 0xFF
                if (first == 0 || first == 127 || first == 10) return true
                if (first == 100 && second in 64..127) return true
                if (first == 169 && second == 254) return true
                if (first == 172 && second in 16..31) return true
                if (first == 192 && second == 168) return true
            }
            if (addr is Inet6Address) {
                val b = addr.address
                val first = b[0].toInt() and 0xFF
                if ((first and 0xFE) == 0xFC) return true
            }
            return false
        }

        private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6371.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
            return 2 * r * atan2(sqrt(a), sqrt(1 - a))
        }

        private fun decodeHtmlEntities(text: String): String = text
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")

        private fun stripHtml(html: String): String = decodeHtmlEntities(
            html
                .replace(Regex("""(?is)<script[^>]*>.*?</script>"""), " ")
                .replace(Regex("""(?is)<style[^>]*>.*?</style>"""), " ")
                .replace(Regex("""(?is)<[^>]+>"""), " ")
        ).replace(Regex("""\s+"""), " ").trim()

        private fun wmoCodeToText(code: Int): String = when (code) {
            0 -> "Clear sky"
            1, 2, 3 -> "Partly cloudy"
            45, 48 -> "Fog"
            51, 53, 55 -> "Drizzle"
            61, 63, 65 -> "Rain"
            71, 73, 75 -> "Snow"
            80, 81, 82 -> "Rain showers"
            95, 96, 99 -> "Thunderstorm"
            else -> "Conditions code $code"
        }
    }
}
