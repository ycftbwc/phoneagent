package dev.phoneagent.app.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import androidx.core.content.ContextCompat
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AssistantMemoryStore
import dev.phoneagent.app.service.NotificationSnapshot
import dev.phoneagent.app.service.PhoneAgentAccessibilityService
import dev.phoneagent.app.service.PhoneAgentNotificationListener
import dev.phoneagent.app.voice.SpeechReadAloudManager
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class NotificationPriorityCategory(val weight: Int) {
    URGENT(100),
    CALL(90),
    OTP(85),
    DELIVERY(75),
    FLIGHT_CALENDAR(70),
    VIP_RELATIONSHIP(65),
    DIRECT(50),
    NORMAL(30),
    PROMO(10),
}

data class ScoredNotification(
    val snapshot: NotificationSnapshot,
    val category: NotificationPriorityCategory,
    val score: Int,
    val reasons: List<String>,
)

data class NotificationThreadCluster(
    val packageName: String,
    val appLabel: String,
    val threadTitle: String,
    val count: Int,
    val latestTimeMs: Long,
    val latestText: String,
    val summary: String,
    val canReply: Boolean,
)

data class ExtractedOtp(
    val code: String,
    val appLabel: String,
    val packageName: String,
    val title: String,
    val postTimeMs: Long,
    val ageSeconds: Long,
)

data class ExtractedOrder(
    val carrier: String,
    val trackingNumber: String?,
    val orderId: String?,
    val status: String,
    val appLabel: String,
    val title: String,
    val postTimeMs: Long,
)

data class ActionableSuggestion(
    val type: String, // "calendar", "flight", "reminder"
    val title: String,
    val detail: String,
    val appLabel: String,
    val postTimeMs: Long,
)

class NotificationIntelAndProactiveTools(
    private val context: Context,
    private val baseTools: AssistantTools,
    private val memoryStore: AssistantMemoryStore,
    private val webToolsHelper: WebToolsHelper,
    private val readAloudManager: SpeechReadAloudManager,
    private val settingsProvider: () -> AgentSettings,
    private val onToggleReduceInterruptions: (suspend (Boolean) -> Unit)? = null,
) {

    suspend fun notificationIntelligence(
        action: String,
        target: String? = null,
        limit: Int = 50,
    ): ToolExecutionResult {
        val normalized = action.trim().lowercase(Locale.US)
        val settings = settingsProvider()
        val boundedLimit = limit.coerceIn(1, 150)

        if (normalized == "set_reduce_interruptions" || normalized == "reduce_interruptions") {
            val enabled = when (target?.trim()?.lowercase(Locale.US)) {
                "on", "true", "enable", "enabled", "1", "yes" -> true
                "off", "false", "disable", "disabled", "0", "no" -> false
                else -> return baseTools.failureResult(
                    "Specify target='on' or target='off' for set_reduce_interruptions."
                )
            }
            val toggle = onToggleReduceInterruptions
                ?: return baseTools.failureResult("Reduce Interruptions toggle callback is not configured.")
            toggle.invoke(enabled)
            return ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    put("reduceInterruptions", enabled)
                },
                displaySummary = if (enabled) {
                    "Reduce Interruptions enabled: only urgent, OTP, call, delivery, and VIP notifications break through."
                } else {
                    "Reduce Interruptions disabled."
                },
                usedBackend = "NotificationIntel",
            )
        }

        val allHistory = PhoneAgentNotificationListener.getNotificationHistory(
            limit = boundedLimit,
            excludedApps = settings.excludedApps,
        )
        val filtered = if (!target.isNullOrBlank()) {
            val needle = target.trim().lowercase(Locale.US)
            allHistory.filter {
                it.appLabel.lowercase(Locale.US).contains(needle) ||
                    it.packageName.lowercase(Locale.US).contains(needle) ||
                    it.title.lowercase(Locale.US).contains(needle) ||
                    it.text.lowercase(Locale.US).contains(needle)
            }
        } else {
            allHistory
        }

        val vipNames = collectVipNames()

        return when (normalized) {
            "digest", "summary", "cluster" -> {
                val clusters = clusterNotificationThreads(filtered)
                val clustersJson = buildJsonArray {
                    clusters.forEach { c ->
                        add(
                            buildJsonObject {
                                put("appLabel", c.appLabel)
                                put("packageName", c.packageName)
                                put("threadTitle", c.threadTitle)
                                put("count", c.count)
                                put("latestTimeMs", c.latestTimeMs)
                                put("summary", c.summary)
                                put("canReply", c.canReply)
                            }
                        )
                    }
                }
                val summaryLines = clusters.take(8).joinToString("; ") { c ->
                    if (c.count > 1) "${c.appLabel} (${c.threadTitle} x${c.count}): ${c.latestText.take(70)}"
                    else "${c.appLabel} (${c.threadTitle}): ${c.latestText.take(70)}"
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("totalNotifications", filtered.size)
                        put("threadCount", clusters.size)
                        put("threads", clustersJson)
                    },
                    displaySummary = if (clusters.isEmpty()) {
                        "No notifications in digest."
                    } else {
                        "Digest (${clusters.size} threads from ${filtered.size} notifications): $summaryLines"
                    },
                    usedBackend = "NotificationIntel",
                )
            }

            "priority", "rank", "urgent" -> {
                val ranked = rankNotifications(filtered, vipNames)
                val rankedJson = buildJsonArray {
                    ranked.forEach { item ->
                        add(
                            buildJsonObject {
                                put("appLabel", item.snapshot.appLabel)
                                put("packageName", item.snapshot.packageName)
                                put("title", item.snapshot.title)
                                put("text", item.snapshot.text.take(240))
                                put("category", item.category.name)
                                put("score", item.score)
                                put("reasons", buildJsonArray { item.reasons.forEach { add(JsonPrimitive(it)) } })
                                put("postTimeMs", item.snapshot.postTimeMs)
                            }
                        )
                    }
                }
                val topLine = ranked.take(5).joinToString("; ") {
                    "[${it.category.name}:${it.score}] ${it.snapshot.appLabel} - ${it.snapshot.title}: ${it.snapshot.text.take(50)}"
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("count", ranked.size)
                        put("ranked", rankedJson)
                    },
                    displaySummary = if (ranked.isEmpty()) {
                        "No notifications to rank."
                    } else {
                        "Top priority notifications: $topLine"
                    },
                    usedBackend = "NotificationIntel",
                )
            }

            "orders", "packages", "deliveries", "tracking" -> {
                val orders = extractOrders(filtered)
                val ordersJson = buildJsonArray {
                    orders.forEach { o ->
                        add(
                            buildJsonObject {
                                put("carrier", o.carrier)
                                put("trackingNumber", o.trackingNumber.orEmpty())
                                put("orderId", o.orderId.orEmpty())
                                put("status", o.status)
                                put("appLabel", o.appLabel)
                                put("title", o.title)
                                put("postTimeMs", o.postTimeMs)
                            }
                        )
                    }
                }
                val summary = if (orders.isEmpty()) {
                    "No package deliveries or tracking numbers found in recent notifications."
                } else {
                    orders.take(5).joinToString("; ") { o ->
                        val ref = o.trackingNumber ?: o.orderId ?: "no-id"
                        "${o.carrier} ($ref): ${o.status}"
                    }
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("count", orders.size)
                        put("orders", ordersJson)
                    },
                    displaySummary = summary,
                    usedBackend = "NotificationIntel",
                )
            }

            "otps", "otp", "codes", "verification" -> {
                val nowMs = System.currentTimeMillis()
                val otps = extractOtps(filtered, nowMs)
                val otpsJson = buildJsonArray {
                    otps.forEach { otp ->
                        add(
                            buildJsonObject {
                                put("code", otp.code)
                                put("appLabel", otp.appLabel)
                                put("packageName", otp.packageName)
                                put("title", otp.title)
                                put("ageSeconds", otp.ageSeconds)
                                put("postTimeMs", otp.postTimeMs)
                            }
                        )
                    }
                }
                val summary = if (otps.isEmpty()) {
                    "No recent OTP or verification codes found."
                } else {
                    otps.take(4).joinToString("; ") { otp ->
                        "${otp.code} (${otp.appLabel}, ${otp.ageSeconds}s ago)"
                    }
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("count", otps.size)
                        put("otps", otpsJson)
                    },
                    displaySummary = summary,
                    usedBackend = "NotificationIntel",
                )
            }

            "suggestions", "actions", "calendar", "reminders" -> {
                val suggestions = extractSuggestions(filtered)
                val sugJson = buildJsonArray {
                    suggestions.forEach { s ->
                        add(
                            buildJsonObject {
                                put("type", s.type)
                                put("title", s.title)
                                put("detail", s.detail)
                                put("appLabel", s.appLabel)
                                put("postTimeMs", s.postTimeMs)
                            }
                        )
                    }
                }
                val summary = if (suggestions.isEmpty()) {
                    "No actionable calendar events, flights, or reminder tasks found."
                } else {
                    suggestions.take(5).joinToString("; ") { "[${it.type}] ${it.title} (${it.appLabel})" }
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("count", suggestions.size)
                        put("suggestions", sugJson)
                    },
                    displaySummary = summary,
                    usedBackend = "NotificationIntel",
                )
            }

            else -> baseTools.failureResult(
                "Unsupported notificationIntelligence action '$action'. Use digest, priority, orders, otps, suggestions, or set_reduce_interruptions."
            )
        }
    }

    fun manageParkedCar(
        action: String,
        note: String? = null,
        floor: String? = null,
    ): ToolExecutionResult {
        return when (action.trim().lowercase(Locale.US)) {
            "save", "park", "mark" -> {
                val coords = resolveLastKnownCoords()
                    ?: return baseTools.failureResult(
                        "Unable to read current GPS/network location to save parked car."
                    )
                val address = reverseGeocodeBestEffort(coords.first, coords.second)
                val combinedNote = buildList {
                    floor?.trim()?.takeIf { it.isNotEmpty() }?.let { add("Floor: $it") }
                    note?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                }.joinToString(" | ")
                val saved = memoryStore.saveParkedCar(
                    lat = coords.first,
                    lon = coords.second,
                    addressLabel = address,
                    note = combinedNote,
                )
                val label = saved.addressLabel.ifBlank {
                    String.format(Locale.US, "%.5f, %.5f", saved.latitude, saved.longitude)
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("latitude", saved.latitude)
                        put("longitude", saved.longitude)
                        put("addressLabel", saved.addressLabel)
                        put("note", saved.note)
                        put("savedAtMs", saved.savedAtMs)
                    },
                    displaySummary = buildString {
                        append("Saved parked car at $label")
                        if (saved.note.isNotBlank()) append(" (${saved.note})")
                    },
                    usedBackend = "MemoryStore",
                )
            }

            "locate", "find", "where", "status" -> {
                val saved = memoryStore.getParkedCar()
                    ?: return baseTools.failureResult("No parked car location is currently saved.")
                val current = resolveLastKnownCoords()
                val distanceMeters = current?.let {
                    haversineMeters(it.first, it.second, saved.latitude, saved.longitude)
                }
                val bearing = current?.let {
                    bearingDegrees(it.first, it.second, saved.latitude, saved.longitude)
                }
                val compass = bearing?.let { compassDirection(it) }
                val locationLabel = saved.addressLabel.ifBlank {
                    String.format(Locale.US, "%.5f, %.5f", saved.latitude, saved.longitude)
                }
                val summary = buildString {
                    append("Parked car at $locationLabel")
                    if (distanceMeters != null && compass != null) {
                        append(" — ${distanceMeters.roundToInt()}m $compass")
                    }
                    if (saved.note.isNotBlank()) {
                        append(" (${saved.note})")
                    }
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("latitude", saved.latitude)
                        put("longitude", saved.longitude)
                        put("addressLabel", saved.addressLabel)
                        put("note", saved.note)
                        put("savedAtMs", saved.savedAtMs)
                        if (distanceMeters != null) put("distanceMeters", distanceMeters.roundToInt())
                        if (compass != null) put("direction", compass)
                    },
                    displaySummary = summary,
                    usedBackend = "MemoryStore",
                )
            }

            "navigate", "walk", "directions" -> {
                val saved = memoryStore.getParkedCar()
                    ?: return baseTools.failureResult("No parked car location is currently saved.")
                val uri = Uri.parse(
                    String.format(
                        Locale.US,
                        "https://www.google.com/maps/dir/?api=1&destination=%.6f,%.6f&travelmode=walking",
                        saved.latitude,
                        saved.longitude,
                    )
                )
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val launched = runCatching {
                    context.startActivity(intent)
                    true
                }.getOrDefault(false)
                if (!launched) {
                    return baseTools.failureResult("Could not launch Maps for parked car navigation.")
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("latitude", saved.latitude)
                        put("longitude", saved.longitude)
                        put("mapsUrl", uri.toString())
                        put("mode", "walking")
                    },
                    displaySummary = "Navigating on foot to parked car (${saved.addressLabel.ifBlank { "${saved.latitude}, ${saved.longitude}" }})",
                    usedBackend = "Native",
                )
            }

            "clear", "delete", "remove" -> {
                val cleared = memoryStore.clearParkedCar()
                if (cleared) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("cleared", true) },
                        displaySummary = "Cleared saved parked car location.",
                        usedBackend = "MemoryStore",
                    )
                } else {
                    baseTools.failureResult("No parked car location was saved.")
                }
            }

            else -> baseTools.failureResult(
                "Unsupported parked car action '$action'. Use save, locate, navigate, or clear."
            )
        }
    }

    suspend fun navigateWithOptions(
        destination: String,
        mode: String = "driving",
        avoid: String? = null,
        stopsCsv: String? = null,
        shareEtaMinutes: Int? = null,
    ): ToolExecutionResult {
        val cleanDest = destination.trim()
        if (cleanDest.isEmpty()) {
            return baseTools.failureResult("Destination is required for navigation.")
        }

        val normalizedMode = normalizeTravelMode(mode)
        val stops = stopsCsv?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val avoidFlags = parseAvoidFlags(avoid)
        val mapsUrl = buildMapsNavigationUrl(
            destination = cleanDest,
            mode = normalizedMode,
            avoidFlags = avoidFlags,
            stops = stops,
        )
        val etaMessage = shareEtaMinutes?.let { mins ->
            formatEtaShareMessage(
                destination = cleanDest,
                etaMinutes = mins,
                mode = normalizedMode,
                mapsUrl = mapsUrl,
            )
        }

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(mapsUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val output = buildJsonObject {
            put("destination", cleanDest)
            put("mode", normalizedMode)
            put("mapsUrl", mapsUrl)
            if (avoidFlags.isNotEmpty()) {
                put("avoid", buildJsonArray { avoidFlags.forEach { add(JsonPrimitive(it)) } })
            }
            if (stops.isNotEmpty()) {
                put("stops", buildJsonArray { stops.forEach { add(JsonPrimitive(it)) } })
            }
            if (etaMessage != null) {
                put("shareEtaMessage", etaMessage)
            }
        }
        val summary = buildString {
            append("Navigating to $cleanDest ($normalizedMode)")
            if (stops.isNotEmpty()) append(" via ${stops.joinToString(" -> ")}")
            if (avoidFlags.isNotEmpty()) append(" avoiding ${avoidFlags.joinToString(", ")}")
            if (etaMessage != null) append(" | ETA message ready to share")
        }
        return baseTools.startIntentSafely(
            intent = intent,
            summary = summary,
            output = output,
        )
    }

    suspend fun accessibilityReader(
        action: String,
        text: String? = null,
        url: String? = null,
        rate: Float? = null,
    ): ToolExecutionResult {
        val normalized = action.trim().lowercase(Locale.US)
        if (normalized == "stop") {
            readAloudManager.stop()
            return ToolExecutionResult(
                ok = true,
                output = buildJsonObject { put("stopped", true) },
                displaySummary = "Stopped read-aloud.",
                usedBackend = "TTS",
            )
        }

        val settings = settingsProvider()
        val speakRate = (rate ?: settings.speakRateMultiplier).coerceIn(0.6f, 2.0f)

        val rawSource: String = when (normalized) {
            "read_screen" -> {
                val svc = PhoneAgentAccessibilityService.instance
                    ?: return baseTools.failureResult("Accessibility service is not connected.")
                val (pkg, nodes) = svc.captureScreenNodes(maxNodes = 200)
                val activePkg = pkg.orEmpty()
                if (activePkg.isNotEmpty() &&
                    PhoneAgentNotificationListener.isPackageExcluded(activePkg, activePkg, settings.excludedApps)
                ) {
                    return baseTools.failureResult("Active app '$activePkg' is in excludedApps.")
                }
                val collected = nodes.mapNotNull { n ->
                    n.text.trim().takeIf { it.isNotEmpty() }
                        ?: n.contentDescription.trim().takeIf { it.isNotEmpty() }
                }.distinct().joinToString("\n")
                if (collected.isBlank()) {
                    return baseTools.failureResult("No readable text nodes found on screen.")
                }
                collected
            }

            "clean_clipboard" -> {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    ?: return baseTools.failureResult("Clipboard service unavailable.")
                val clipText = cm.primaryClip?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                if (clipText.isNullOrBlank()) {
                    return baseTools.failureResult("Clipboard is empty.")
                }
                clipText
            }

            "clean_and_read", "clean_only" -> {
                when {
                    !text.isNullOrBlank() -> text.trim()
                    !url.isNullOrBlank() -> {
                        val fetched = webToolsHelper.readWebpage(url.trim())
                        if (!fetched.ok) return fetched
                        fetched.output["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    }
                    else -> {
                        val svc = PhoneAgentAccessibilityService.instance
                            ?: return baseTools.failureResult(
                                "Provide text, url, or enable Accessibility service to read the screen."
                            )
                        val (pkg, nodes) = svc.captureScreenNodes(maxNodes = 200)
                        val activePkg = pkg.orEmpty()
                        if (activePkg.isNotEmpty() &&
                            PhoneAgentNotificationListener.isPackageExcluded(activePkg, activePkg, settings.excludedApps)
                        ) {
                            return baseTools.failureResult("Active app '$activePkg' is in excludedApps.")
                        }
                        nodes.mapNotNull { n ->
                            n.text.trim().takeIf { it.isNotEmpty() }
                                ?: n.contentDescription.trim().takeIf { it.isNotEmpty() }
                        }.distinct().joinToString("\n")
                    }
                }
            }

            else -> return baseTools.failureResult(
                "Unsupported accessibilityReader action '$action'. Use clean_and_read, clean_only, read_screen, clean_clipboard, or stop."
            )
        }

        val cleaned = stripReaderClutter(rawSource)
        if (cleaned.isBlank()) {
            return baseTools.failureResult("No readable content remained after stripping clutter.")
        }
        val (prose, bullets) = formatReadableProseAndBullets(cleaned)

        val shouldSpeak = normalized == "clean_and_read" ||
            normalized == "read_screen" ||
            normalized == "clean_clipboard"
        if (shouldSpeak) {
            val speakPayload = buildString {
                append(prose)
                if (bullets.isNotEmpty()) {
                    append(". Key points: ")
                    append(bullets.joinToString(". "))
                }
            }
            readAloudManager.speak(
                messageId = "reader_${System.currentTimeMillis()}",
                text = speakPayload,
                speechRate = speakRate,
            )
        }

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", normalized)
                put("cleanedText", cleaned)
                put("prose", prose)
                put("bullets", buildJsonArray { bullets.forEach { add(JsonPrimitive(it)) } })
                put("speaking", shouldSpeak)
                put("speechRate", speakRate)
            },
            displaySummary = if (shouldSpeak) {
                "Reading cleaned content (${cleaned.length} chars, ${bullets.size} key point(s)) at ${speakRate}x."
            } else {
                "Cleaned content (${cleaned.length} chars, ${bullets.size} key point(s))."
            },
            usedBackend = if (shouldSpeak) "TTS" else "Native",
        )
    }

    private fun collectVipNames(): Set<String> {
        val profile = memoryStore.getUserProfile()
        return buildSet {
            profile.relationships.keys.forEach { if (it.isNotBlank()) add(it.trim()) }
            profile.relationships.values.forEach { if (it.isNotBlank()) add(it.trim()) }
            if (profile.emergencyContact.isNotBlank()) add(profile.emergencyContact.trim())
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveLastKnownCoords(): Pair<Double, Double>? {
        val hasFine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        )
        var best: Location? = null
        for (p in providers) {
            val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
            if (best == null || loc.time > best.time) best = loc
        }
        return best?.let { it.latitude to it.longitude }
    }

    @Suppress("DEPRECATION")
    private fun reverseGeocodeBestEffort(lat: Double, lon: Double): String {
        return runCatching {
            if (!Geocoder.isPresent()) return@runCatching ""
            val geocoder = Geocoder(context, Locale.getDefault())
            val addr = geocoder.getFromLocation(lat, lon, 1)?.firstOrNull() ?: return@runCatching ""
            listOfNotNull(
                addr.thoroughfare,
                addr.subThoroughfare,
                addr.locality,
                addr.adminArea,
            ).filter { it.isNotBlank() }.joinToString(", ")
        }.getOrDefault("")
    }

    companion object {
        private val URGENT_KEYWORDS = listOf(
            "urgent", "emergency", "911", "112", "security alert", "fraud",
            "unauthorized", "sos", "critical", "acil", "guvenlik uyarisi",
        )
        private val CALL_KEYWORDS = listOf(
            "missed call", "incoming call", "voicemail", "calling", "cevapsiz cagri", "gelen arama",
        )
        private val OTP_CONTEXT_REGEX = Regex(
            """(?i)\b(otp|code|verification|verify|passcode|pin|2fa|two-factor|auth|kod|dogrulama|tek kullanimlik)\b"""
        )
        private val OTP_DIGIT_REGEX = Regex("""(?<!\d)(\d{4,8})(?!\d)""")
        private val DELIVERY_KEYWORDS = listOf(
            "delivered", "out for delivery", "shipped", "in transit", "package",
            "parcel", "tracking", "courier", "kargo", "teslim", "yolda", "subeye",
        )
        private val FLIGHT_CALENDAR_KEYWORDS = listOf(
            "flight", "boarding", "gate ", "departure", "terminal", "check-in",
            "calendar", "meeting", "appointment", "event", "starts in", "reminder",
            "ucus", "toplanti", "randevu",
        )
        private val PROMO_KEYWORDS = listOf(
            "% off", "discount", "sale", "promo", "coupon", "deal of the day",
            "limited time", "unsubscribe", "newsletter", "flash sale", "indirim", "kampanya",
        )

        private val CARRIER_PATTERNS: List<Pair<String, Regex?>> = listOf(
            "UPS" to Regex("""\b(1Z[0-9A-Z]{16})\b""", RegexOption.IGNORE_CASE),
            "FedEx" to Regex("""\b(\d{12}|\d{15}|\d{20})\b"""),
            "DHL" to Regex("""\b(\d{10}|JJD\d{14,18})\b""", RegexOption.IGNORE_CASE),
            "USPS" to Regex("""\b(9[2345]\d{18,20})\b"""),
            "Amazon" to Regex("""\b(TBA\d{9,15})\b""", RegexOption.IGNORE_CASE),
            "Royal Mail" to Regex("""\b([A-Z]{2}\d{9}GB)\b""", RegexOption.IGNORE_CASE),
            "Trendyol" to Regex("""\b(\d{9,12})\b"""),
            "Hepsiburada" to Regex("""\b(\d{9,12})\b"""),
            "Yurtici" to Regex("""\b(\d{10,14})\b"""),
            "Aras" to Regex("""\b(\d{10,14})\b"""),
            "MNG" to Regex("""\b([A-Z]{0,2}\d{9,14})\b""", RegexOption.IGNORE_CASE),
        )

        private val ORDER_ID_REGEX = Regex(
            """(?i)(?:order(?:\s*(?:id|#|no|number))?|siparis(?:\s*(?:no|numarasi))?)\s*[:#-]?\s*([A-Z0-9-]{5,22})"""
        )

        fun scoreNotification(
            snapshot: NotificationSnapshot,
            vipNames: Set<String> = emptySet(),
        ): ScoredNotification {
            val hay = "${snapshot.title} ${snapshot.text}".lowercase(Locale.US)
            val reasons = mutableListOf<String>()
            var bestCategory = NotificationPriorityCategory.NORMAL

            fun promote(cat: NotificationPriorityCategory, reason: String) {
                reasons.add(reason)
                if (cat.weight > bestCategory.weight) {
                    bestCategory = cat
                }
            }

            if (URGENT_KEYWORDS.any { hay.contains(it) }) {
                promote(NotificationPriorityCategory.URGENT, "urgent_keyword")
            }
            if (CALL_KEYWORDS.any { hay.contains(it) } ||
                snapshot.packageName.contains("dialer", ignoreCase = true)
            ) {
                promote(NotificationPriorityCategory.CALL, "call_activity")
            }
            if (OTP_CONTEXT_REGEX.containsMatchIn(hay) && OTP_DIGIT_REGEX.containsMatchIn(hay)) {
                promote(NotificationPriorityCategory.OTP, "otp_code")
            }
            if (DELIVERY_KEYWORDS.any { hay.contains(it) }) {
                promote(NotificationPriorityCategory.DELIVERY, "delivery_update")
            }
            if (FLIGHT_CALENDAR_KEYWORDS.any { hay.contains(it) }) {
                promote(NotificationPriorityCategory.FLIGHT_CALENDAR, "flight_or_calendar")
            }
            val matchedVip = vipNames.firstOrNull { vip ->
                vip.isNotBlank() && hay.contains(vip.trim().lowercase(Locale.US))
            }
            if (matchedVip != null) {
                promote(NotificationPriorityCategory.VIP_RELATIONSHIP, "vip:$matchedVip")
            }
            if (snapshot.canReply && bestCategory == NotificationPriorityCategory.NORMAL) {
                promote(NotificationPriorityCategory.DIRECT, "direct_replyable")
            }
            if (bestCategory == NotificationPriorityCategory.NORMAL &&
                PROMO_KEYWORDS.any { hay.contains(it) }
            ) {
                bestCategory = NotificationPriorityCategory.PROMO
                reasons.add("promo_keyword")
            }

            var score = bestCategory.weight
            if (matchedVip != null && bestCategory != NotificationPriorityCategory.VIP_RELATIONSHIP) {
                score += 15
            }
            if (snapshot.canReply) {
                score += 5
            }

            return ScoredNotification(
                snapshot = snapshot,
                category = bestCategory,
                score = score,
                reasons = reasons.ifEmpty { listOf("normal") },
            )
        }

        fun rankNotifications(
            notifications: List<NotificationSnapshot>,
            vipNames: Set<String> = emptySet(),
        ): List<ScoredNotification> {
            return notifications
                .map { scoreNotification(it, vipNames) }
                .sortedWith(
                    compareByDescending<ScoredNotification> { it.score }
                        .thenByDescending { it.snapshot.postTimeMs }
                )
        }

        fun shouldBreakThroughReduceInterruptions(
            snapshot: NotificationSnapshot,
            vipNames: Set<String> = emptySet(),
        ): Boolean {
            val scored = scoreNotification(snapshot, vipNames)
            return scored.category in setOf(
                NotificationPriorityCategory.URGENT,
                NotificationPriorityCategory.CALL,
                NotificationPriorityCategory.OTP,
                NotificationPriorityCategory.DELIVERY,
                NotificationPriorityCategory.FLIGHT_CALENDAR,
                NotificationPriorityCategory.VIP_RELATIONSHIP,
            )
        }

        fun clusterNotificationThreads(
            notifications: List<NotificationSnapshot>,
        ): List<NotificationThreadCluster> {
            if (notifications.isEmpty()) return emptyList()
            return notifications
                .groupBy { snap ->
                    val thread = snap.title.trim().ifEmpty { snap.appLabel.ifEmpty { snap.packageName } }
                    "${snap.packageName.lowercase(Locale.US)}|${thread.lowercase(Locale.US)}"
                }
                .values
                .map { group ->
                    val sorted = group.sortedByDescending { it.postTimeMs }
                    val latest = sorted.first()
                    val threadTitle = latest.title.trim().ifEmpty { latest.appLabel }
                    val appLabel = latest.appLabel.ifBlank { latest.packageName }
                    val summary = if (sorted.size == 1) {
                        "$appLabel — $threadTitle: ${latest.text.take(120)}"
                    } else {
                        val preview = sorted.take(2).joinToString(" / ") { it.text.take(60) }
                        "$appLabel — $threadTitle (${sorted.size} msgs): $preview"
                    }
                    NotificationThreadCluster(
                        packageName = latest.packageName,
                        appLabel = appLabel,
                        threadTitle = threadTitle,
                        count = sorted.size,
                        latestTimeMs = latest.postTimeMs,
                        latestText = latest.text,
                        summary = summary,
                        canReply = sorted.any { it.canReply },
                    )
                }
                .sortedByDescending { it.latestTimeMs }
        }

        fun extractOtps(
            notifications: List<NotificationSnapshot>,
            nowMs: Long = System.currentTimeMillis(),
        ): List<ExtractedOtp> {
            val out = mutableListOf<ExtractedOtp>()
            for (snap in notifications.sortedByDescending { it.postTimeMs }) {
                val hay = "${snap.title} ${snap.text}"
                if (!OTP_CONTEXT_REGEX.containsMatchIn(hay)) continue
                val codeMatch = OTP_DIGIT_REGEX.find(hay) ?: continue
                val code = codeMatch.groupValues[1]
                val ageSeconds = ((nowMs - snap.postTimeMs).coerceAtLeast(0L)) / 1000L
                out.add(
                    ExtractedOtp(
                        code = code,
                        appLabel = snap.appLabel.ifBlank { snap.packageName },
                        packageName = snap.packageName,
                        title = snap.title,
                        postTimeMs = snap.postTimeMs,
                        ageSeconds = ageSeconds,
                    )
                )
            }
            return out.distinctBy { "${it.packageName}|${it.code}" }
        }

        fun extractOrders(notifications: List<NotificationSnapshot>): List<ExtractedOrder> {
            val out = mutableListOf<ExtractedOrder>()
            for (snap in notifications.sortedByDescending { it.postTimeMs }) {
                val hay = "${snap.appLabel} ${snap.title} ${snap.text}"
                val lower = hay.lowercase(Locale.US)
                val carrierMatch = CARRIER_PATTERNS.firstOrNull { (carrierName, _) ->
                    lower.contains(carrierName.lowercase(Locale.US)) ||
                        (carrierName == "Yurtici" && lower.contains("yurtiçi"))
                }
                val isDeliveryContext = carrierMatch != null ||
                    DELIVERY_KEYWORDS.any { lower.contains(it) } ||
                    ORDER_ID_REGEX.containsMatchIn(hay)
                if (!isDeliveryContext) continue

                val tracking = carrierMatch?.second?.find(hay)?.groupValues?.getOrNull(1)
                    ?: Regex("""\b(1Z[0-9A-Z]{16}|TBA\d{9,15}|[A-Z]{2}\d{9}GB)\b""", RegexOption.IGNORE_CASE)
                        .find(hay)?.groupValues?.getOrNull(1)
                val orderId = ORDER_ID_REGEX.find(hay)?.groupValues?.getOrNull(1)
                val status = inferDeliveryStatus(lower)
                val carrier = carrierMatch?.first ?: inferCarrierFromTracking(tracking) ?: snap.appLabel.ifBlank { "Carrier" }

                out.add(
                    ExtractedOrder(
                        carrier = carrier,
                        trackingNumber = tracking,
                        orderId = orderId,
                        status = status,
                        appLabel = snap.appLabel.ifBlank { snap.packageName },
                        title = snap.title,
                        postTimeMs = snap.postTimeMs,
                    )
                )
            }
            return out
        }

        private fun inferDeliveryStatus(lower: String): String = when {
            lower.contains("delivered") || lower.contains("teslim edildi") -> "Delivered"
            lower.contains("out for delivery") || lower.contains("dagitimda") -> "Out for delivery"
            lower.contains("arrived") || lower.contains("pickup") -> "Arrived / Ready for pickup"
            lower.contains("shipped") || lower.contains("in transit") || lower.contains("yolda") -> "In transit"
            lower.contains("delayed") || lower.contains("gecik") -> "Delayed"
            else -> "Order update"
        }

        private fun inferCarrierFromTracking(tracking: String?): String? {
            if (tracking.isNullOrBlank()) return null
            val upper = tracking.uppercase(Locale.US)
            return when {
                upper.startsWith("1Z") -> "UPS"
                upper.startsWith("TBA") -> "Amazon"
                upper.endsWith("GB") -> "Royal Mail"
                else -> null
            }
        }

        fun extractSuggestions(notifications: List<NotificationSnapshot>): List<ActionableSuggestion> {
            val out = mutableListOf<ActionableSuggestion>()
            for (snap in notifications.sortedByDescending { it.postTimeMs }) {
                val hay = "${snap.title} ${snap.text}"
                val lower = hay.lowercase(Locale.US)
                val type = when {
                    listOf("flight", "boarding", "gate ", "ucus", "departure").any { lower.contains(it) } -> "flight"
                    listOf("calendar", "meeting", "appointment", "invite", "toplanti", "randevu").any { lower.contains(it) } -> "calendar"
                    listOf("due", "bill", "pay", "deadline", "renew", "reminder", "son odeme").any { lower.contains(it) } -> "reminder"
                    else -> null
                } ?: continue
                out.add(
                    ActionableSuggestion(
                        type = type,
                        title = snap.title.ifBlank { snap.appLabel },
                        detail = snap.text.take(180),
                        appLabel = snap.appLabel.ifBlank { snap.packageName },
                        postTimeMs = snap.postTimeMs,
                    )
                )
            }
            return out
        }

        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(a), sqrt(1 - a))
            return r * c
        }

        fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val phi1 = Math.toRadians(lat1)
            val phi2 = Math.toRadians(lat2)
            val dLambda = Math.toRadians(lon2 - lon1)
            val y = sin(dLambda) * cos(phi2)
            val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
            val deg = Math.toDegrees(atan2(y, x))
            return (deg + 360.0) % 360.0
        }

        fun compassDirection(bearingDeg: Double): String {
            val dirs = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
            val idx = (((bearingDeg % 360.0) + 360.0) % 360.0 / 45.0).roundToInt() % 8
            return dirs[idx]
        }

        fun normalizeTravelMode(mode: String): String = when (mode.trim().lowercase(Locale.US)) {
            "walk", "walking", "foot" -> "walking"
            "transit", "bus", "train", "subway", "metro" -> "transit"
            "bike", "bicycle", "bicycling", "cycling" -> "bicycling"
            else -> "driving"
        }

        fun parseAvoidFlags(avoid: String?): List<String> {
            if (avoid.isNullOrBlank()) return emptyList()
            val valid = setOf("tolls", "highways", "ferries")
            return avoid.split(",", ";", " ")
                .map { it.trim().lowercase(Locale.US) }
                .mapNotNull { token ->
                    when {
                        token in valid -> token
                        token == "toll" -> "tolls"
                        token == "highway" || token == "motorway" -> "highways"
                        token == "ferry" -> "ferries"
                        else -> null
                    }
                }
                .distinct()
        }

        fun buildMapsNavigationUrl(
            destination: String,
            mode: String = "driving",
            avoidFlags: List<String> = emptyList(),
            stops: List<String> = emptyList(),
        ): String {
            fun enc(v: String): String = URLEncoder.encode(v, StandardCharsets.UTF_8.name())
            val sb = StringBuilder("https://www.google.com/maps/dir/?api=1")
            sb.append("&destination=").append(enc(destination))
            sb.append("&travelmode=").append(enc(normalizeTravelMode(mode)))
            if (stops.isNotEmpty()) {
                sb.append("&waypoints=").append(enc(stops.joinToString("|")))
            }
            if (avoidFlags.isNotEmpty()) {
                sb.append("&avoid=").append(enc(avoidFlags.joinToString(",")))
            }
            return sb.toString()
        }

        fun formatEtaShareMessage(
            destination: String,
            etaMinutes: Int,
            mode: String,
            mapsUrl: String,
        ): String {
            val mins = etaMinutes.coerceAtLeast(1)
            return "On my way to $destination ($mode) — ETA ~$mins min. Track route: $mapsUrl"
        }

        private val CLUTTER_LINE_PATTERNS = listOf(
            Regex("""(?i)^(skip to (main )?content|menu|navigation|home|search|sign in|log in|subscribe|cookie(s)?|accept all|privacy policy|terms of service|share|print|advertisement|sponsored|read more|related articles|back to top)$"""),
            Regex("""(?i)^(home\s*[>|/]\s*.*|copyright\s*©?.*)$"""),
        )

        fun stripReaderClutter(raw: String): String {
            if (raw.isBlank()) return ""
            val lines = raw.replace("\r\n", "\n")
                .split("\n")
                .map { it.replace(Regex("""\s+"""), " ").trim() }
                .filter { it.isNotEmpty() }

            val kept = mutableListOf<String>()
            val seen = HashSet<String>()
            for (line in lines) {
                if (CLUTTER_LINE_PATTERNS.any { it.matches(line) }) continue
                if (line.length <= 2 && !line.any { it.isLetterOrDigit() }) continue
                val key = line.lowercase(Locale.US)
                if (seen.add(key)) {
                    kept.add(line)
                }
            }
            return kept.joinToString("\n")
        }

        fun formatReadableProseAndBullets(cleaned: String): Pair<String, List<String>> {
            val sentences = cleaned
                .split(Regex("""(?<=[.!?])\s+|\n+"""))
                .map { it.trim() }
                .filter { it.length >= 12 }
            if (sentences.isEmpty()) {
                return cleaned.take(500) to emptyList()
            }
            val prose = sentences.take(3).joinToString(" ")
            val bullets = sentences.drop(3).take(5)
            return prose to bullets
        }
    }
}
