package dev.phoneagent.app.tools

import dev.phoneagent.app.gemini.redactApiKey
import dev.phoneagent.app.security.SecretRedactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

class WebToolsHelper(
    private val client: OkHttpClient,
    private val apiKeyProvider: () -> String?,
    private val modelProvider: () -> String,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun webSearch(query: String): ToolExecutionResult = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", "Search query is empty") },
                displaySummary = "Search query is empty",
            )
        }
        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            return@withContext ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", "Gemini API key is not configured") },
                displaySummary = "Missing API key for web search",
            )
        }

        val model = modelProvider().trim().removePrefix("models/").ifEmpty { "gemini-flash-lite-latest" }
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val payload = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "parts",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put(
                                                "text",
                                                "Search the live web and give a concise, accurate, up-to-date answer for: $cleanQuery"
                                            )
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            )
            put(
                "tools",
                buildJsonArray {
                    add(buildJsonObject { put("googleSearch", buildJsonObject {}) })
                }
            )
        }

        val req = Request.Builder()
            .url(endpoint)
            .header("x-goog-api-key", apiKey)
            .post(json.encodeToString(payload).toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val safeErr = redactApiKey("HTTP ${resp.code}: ${body.take(240)}", apiKey)
                    return@withContext ToolExecutionResult(
                        ok = false,
                        output = buildJsonObject { put("error", safeErr) },
                        displaySummary = "Web search failed (HTTP ${resp.code})",
                        usedBackend = "GeminiSearch",
                    )
                }
                val root = json.parseToJsonElement(body).jsonObject
                val candidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                val answer = candidate?.get("content")?.jsonObject?.get("parts")?.jsonArray
                    ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                    ?.joinToString("")?.trim().orEmpty()

                val chunks = candidate?.get("groundingMetadata")?.jsonObject
                    ?.get("groundingChunks")?.jsonArray.orEmpty()
                val sources = buildJsonArray {
                    chunks.take(5).forEach { el ->
                        val web = el.jsonObject["web"]?.jsonObject ?: return@forEach
                        val title = web["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val uri = web["uri"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (uri.isNotBlank()) {
                            add(buildJsonObject {
                                put("title", title)
                                put("url", uri)
                            })
                        }
                    }
                }

                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("query", cleanQuery)
                        put("answer", SecretRedactor.redact(answer))
                        put("sources", sources)
                    },
                    displaySummary = "Web search: $cleanQuery",
                    usedBackend = "GeminiSearch",
                )
            }
        }.getOrElse { err ->
            val safe = redactApiKey(err.message ?: err::class.simpleName.orEmpty(), apiKey)
            ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", safe) },
                displaySummary = "Web search error",
                usedBackend = "GeminiSearch",
            )
        }
    }

    suspend fun readWebpage(rawUrl: String): ToolExecutionResult = withContext(Dispatchers.IO) {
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
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) PhoneAgent/1.0")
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
                val rawBody = resp.body?.string().orEmpty().take(200_000)
                val cleanText = stripHtml(rawBody).take(6000)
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
                // 100.64.0.0/10 CGNAT or 0.0.0.0/8 or 169.254.0.0/16
                if (first == 0 || first == 127 || first == 10) return true
                if (first == 100 && second in 64..127) return true
                if (first == 169 && second == 254) return true
                if (first == 172 && second in 16..31) return true
                if (first == 192 && second == 168) return true
            }
            if (addr is Inet6Address) {
                val b = addr.address
                val first = b[0].toInt() and 0xFF
                // fc00::/7 unique local
                if ((first and 0xFE) == 0xFC) return true
            }
            return false
        }

        private fun stripHtml(html: String): String {
            return html
                .replace(Regex("""(?is)<script[^>]*>.*?</script>"""), " ")
                .replace(Regex("""(?is)<style[^>]*>.*?</style>"""), " ")
                .replace(Regex("""(?is)<[^>]+>"""), " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }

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
