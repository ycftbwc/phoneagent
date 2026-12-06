package dev.phoneagent.app.tools

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.privilege.PrivilegeBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class FocusProfile {
    WORK,
    SLEEP,
    DRIVING,
    GAMING,
    NORMAL,
}

data class StopwatchSnapshot(
    val running: Boolean,
    val elapsedMs: Long,
    val lapsMs: List<Long>,
)

class SiriParityTools(
    private val context: Context,
    private val baseTools: AssistantTools,
    private val commandExecutor: CommandExecutor,
    private val permissionBroker: PermissionBroker,
    private val settingsProvider: () -> AgentSettings,
) {
    private val timerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val timerLock = Any()

    @Volatile
    private var sleepTimerJob: Job? = null

    @Volatile
    private var sleepTimerEndEpochMs: Long? = null

    @Volatile
    private var sleepTimerMinutes: Int? = null

    @Volatile
    private var lastScreenRecordPath: String? = null

    fun sleepTimer(action: String, minutes: Int? = null): ToolExecutionResult {
        val normalized = action.trim().lowercase()
        return when (normalized) {
            "start" -> {
                val targetMinutes = minutes ?: 30
                if (targetMinutes <= 0 || targetMinutes > 720) {
                    return baseTools.failureResult("Sleep timer minutes must be between 1 and 720")
                }
                val delayMs = targetMinutes * 60_000L
                val endEpochMs = System.currentTimeMillis() + delayMs

                synchronized(timerLock) {
                    sleepTimerJob?.cancel()
                    sleepTimerEndEpochMs = endEpochMs
                    sleepTimerMinutes = targetMinutes
                    sleepTimerJob = timerScope.launch {
                        delay(delayMs)
                        executeSleepTimerActions()
                    }
                }

                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("action", "start")
                        put("active", true)
                        put("minutes", targetMinutes)
                        put("endsAtEpochMs", endEpochMs)
                    },
                    displaySummary = "Sleep timer set for $targetMinutes minute(s)",
                    usedBackend = "Native",
                )
            }

            "cancel", "stop" -> {
                val wasActive: Boolean
                synchronized(timerLock) {
                    wasActive = sleepTimerJob?.isActive == true
                    sleepTimerJob?.cancel()
                    sleepTimerJob = null
                    sleepTimerEndEpochMs = null
                    sleepTimerMinutes = null
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("action", "cancel")
                        put("active", false)
                        put("wasActive", wasActive)
                    },
                    displaySummary = if (wasActive) "Sleep timer cancelled" else "No active sleep timer to cancel",
                    usedBackend = "Native",
                )
            }

            "status" -> {
                val now = System.currentTimeMillis()
                val active: Boolean
                val endMs: Long?
                val totalMin: Int?
                synchronized(timerLock) {
                    active = sleepTimerJob?.isActive == true && (sleepTimerEndEpochMs ?: 0L) > now
                    endMs = if (active) sleepTimerEndEpochMs else null
                    totalMin = if (active) sleepTimerMinutes else null
                }
                val remainingMs = if (endMs != null) (endMs - now).coerceAtLeast(0L) else 0L
                val remainingMin = ((remainingMs + 59_999L) / 60_000L).toInt()
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("action", "status")
                        put("active", active)
                        put("remainingMs", remainingMs)
                        put("remainingMinutes", remainingMin)
                        totalMin?.let { put("configuredMinutes", it) }
                    },
                    displaySummary = if (active) {
                        "Sleep timer active: ~$remainingMin minute(s) remaining"
                    } else {
                        "Sleep timer is not active"
                    },
                    usedBackend = "Native",
                )
            }

            else -> baseTools.failureResult("Unsupported sleep timer action: $action (use start, cancel, or status)")
        }
    }

    private fun executeSleepTimerActions() {
        runCatching {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            audio?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            audio?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        }
        if (permissionBroker.canWriteSettings()) {
            runCatching {
                val resolver = context.contentResolver
                Settings.System.putInt(
                    resolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                )
                Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 15)
            }
        }
        synchronized(timerLock) {
            sleepTimerJob = null
            sleepTimerEndEpochMs = null
            sleepTimerMinutes = null
        }
    }

    fun setFlashlightBrightness(levelPercent: Int): ToolExecutionResult {
        val clamped = levelPercent.coerceIn(0, 100)
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return baseTools.failureResult("CameraManager unavailable")

        return try {
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return baseTools.failureResult("No camera with flashlight found")

            if (clamped == 0) {
                cameraManager.setTorchMode(cameraId, false)
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("cameraId", cameraId)
                        put("levelPercent", 0)
                        put("enabled", false)
                    },
                    displaySummary = "Flashlight turned off",
                    usedBackend = "Native",
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val chars = cameraManager.getCameraCharacteristics(cameraId)
                val maxLevel = chars.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL)
                if (maxLevel != null && maxLevel > 1) {
                    val strength = ((clamped / 100.0) * maxLevel).roundToInt().coerceIn(1, maxLevel)
                    val appliedStrength = runCatching {
                        cameraManager.turnOnTorchWithStrengthLevel(cameraId, strength)
                        true
                    }.getOrDefault(false)
                    if (appliedStrength) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("cameraId", cameraId)
                                put("levelPercent", clamped)
                                put("enabled", true)
                                put("strengthLevel", strength)
                                put("maxStrengthLevel", maxLevel)
                                put("supportsVariableStrength", true)
                            },
                            displaySummary = "Flashlight brightness set to $clamped% ($strength/$maxLevel)",
                            usedBackend = "Native",
                        )
                    }
                }
            }

            cameraManager.setTorchMode(cameraId, clamped > 0)
            ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    put("cameraId", cameraId)
                    put("levelPercent", clamped)
                    put("enabled", true)
                    put("supportsVariableStrength", false)
                },
                displaySummary = "Flashlight turned on (device does not support variable torch strength; used standard on)",
                usedBackend = "Native",
            )
        } catch (t: Throwable) {
            baseTools.failureResult("Failed to set flashlight brightness: ${t.message ?: t::class.simpleName}")
        }
    }

    fun applyFocusProfile(profile: String): ToolExecutionResult {
        val parsed = parseFocusProfile(profile)
            ?: return baseTools.failureResult("Unknown focus profile: $profile (use work, sleep, driving, gaming, or normal)")

        val applied = mutableListOf<String>()
        val skipped = mutableListOf<String>()

        val targetDnd: Int
        val targetRinger: Int
        val targetMediaPct: Int
        val targetBrightnessPct: Int?
        val autoBrightness: Boolean?

        when (parsed) {
            FocusProfile.WORK -> {
                targetDnd = NotificationManager.INTERRUPTION_FILTER_PRIORITY
                targetRinger = AudioManager.RINGER_MODE_VIBRATE
                targetMediaPct = 20
                targetBrightnessPct = 65
                autoBrightness = false
            }
            FocusProfile.SLEEP -> {
                targetDnd = NotificationManager.INTERRUPTION_FILTER_ALARMS
                targetRinger = AudioManager.RINGER_MODE_SILENT
                targetMediaPct = 0
                targetBrightnessPct = 10
                autoBrightness = false
            }
            FocusProfile.DRIVING -> {
                targetDnd = NotificationManager.INTERRUPTION_FILTER_PRIORITY
                targetRinger = AudioManager.RINGER_MODE_NORMAL
                targetMediaPct = 75
                targetBrightnessPct = 80
                autoBrightness = false
            }
            FocusProfile.GAMING -> {
                targetDnd = NotificationManager.INTERRUPTION_FILTER_PRIORITY
                targetRinger = AudioManager.RINGER_MODE_VIBRATE
                targetMediaPct = 70
                targetBrightnessPct = 85
                autoBrightness = false
            }
            FocusProfile.NORMAL -> {
                targetDnd = NotificationManager.INTERRUPTION_FILTER_ALL
                targetRinger = AudioManager.RINGER_MODE_NORMAL
                targetMediaPct = 50
                targetBrightnessPct = null
                autoBrightness = true
            }
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (nm != null && permissionBroker.canAccessNotificationPolicy()) {
            val dndOk = runCatching {
                nm.setInterruptionFilter(targetDnd)
                true
            }.getOrDefault(false)
            if (dndOk) applied += "dnd" else skipped += "dnd(failed)"
        } else {
            skipped += "dnd(no_policy_access)"
        }

        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audio != null) {
            val ringerOk = runCatching {
                audio.ringerMode = targetRinger
                true
            }.getOrDefault(false)
            if (ringerOk) applied += "ringer" else skipped += "ringer(restricted)"

            val volOk = runCatching {
                val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val targetVol = ((targetMediaPct / 100.0) * maxVol).roundToInt().coerceIn(0, maxVol)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                true
            }.getOrDefault(false)
            if (volOk) applied += "media_volume" else skipped += "media_volume(restricted)"
        } else {
            skipped += "audio(unavailable)"
        }

        if (permissionBroker.canWriteSettings()) {
            val brightOk = runCatching {
                val resolver = context.contentResolver
                if (autoBrightness != null) {
                    Settings.System.putInt(
                        resolver,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        if (autoBrightness) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                        else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                    )
                }
                if (targetBrightnessPct != null) {
                    val value = ((targetBrightnessPct / 100.0) * 255).roundToInt().coerceIn(1, 255)
                    Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value)
                }
                true
            }.getOrDefault(false)
            if (brightOk) applied += "brightness" else skipped += "brightness(failed)"
        } else {
            skipped += "brightness(no_write_settings)"
        }

        val output = buildJsonObject {
            put("profile", parsed.name)
            put("applied", buildJsonArray { applied.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            put("skipped", buildJsonArray { skipped.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        }
        return ToolExecutionResult(
            ok = true,
            output = output,
            displaySummary = "Applied ${parsed.name} focus profile (updated: ${applied.joinToString(", ").ifEmpty { "none" }})",
            usedBackend = "Native",
        )
    }

    @Suppress("DEPRECATION")
    fun setCallAudioRoute(route: String): ToolExecutionResult {
        val normalized = route.trim().lowercase()
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return baseTools.failureResult("AudioManager unavailable")

        return try {
            when (normalized) {
                "speaker", "speakerphone" -> {
                    var usedApi31 = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val speakerDev = audio.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                        }
                        if (speakerDev != null) {
                            usedApi31 = audio.setCommunicationDevice(speakerDev)
                        }
                    }
                    if (!usedApi31) {
                        runCatching { audio.stopBluetoothSco() }
                        audio.isBluetoothScoOn = false
                        audio.isSpeakerphoneOn = true
                    }
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("route", "speaker")
                            put("speakerphoneOn", true)
                        },
                        displaySummary = "Call audio routed to speaker",
                        usedBackend = "Native",
                    )
                }

                "bluetooth", "bt", "headset" -> {
                    var routed = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val btDev = audio.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                        }
                        if (btDev != null) {
                            routed = audio.setCommunicationDevice(btDev)
                        }
                    }
                    if (!routed) {
                        audio.isSpeakerphoneOn = false
                        runCatching {
                            audio.startBluetoothSco()
                            audio.isBluetoothScoOn = true
                            routed = true
                        }
                    }
                    if (!routed) {
                        return baseTools.failureResult("No Bluetooth call audio device available")
                    }
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("route", "bluetooth")
                            put("bluetoothScoOn", true)
                        },
                        displaySummary = "Call audio routed to Bluetooth",
                        usedBackend = "Native",
                    )
                }

                "earpiece", "phone", "default" -> {
                    var usedApi31 = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val earpieceDev = audio.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE ||
                                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        }
                        if (earpieceDev != null) {
                            usedApi31 = audio.setCommunicationDevice(earpieceDev)
                        } else {
                            audio.clearCommunicationDevice()
                            usedApi31 = true
                        }
                    }
                    if (!usedApi31) {
                        audio.isSpeakerphoneOn = false
                        runCatching { audio.stopBluetoothSco() }
                        audio.isBluetoothScoOn = false
                    }
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("route", "earpiece")
                            put("speakerphoneOn", false)
                        },
                        displaySummary = "Call audio routed to earpiece",
                        usedBackend = "Native",
                    )
                }

                else -> baseTools.failureResult("Unsupported call audio route: $route (use speaker, bluetooth, or earpiece)")
            }
        } catch (t: Throwable) {
            baseTools.failureResult("Failed to set call audio route: ${t.message ?: t::class.simpleName}")
        }
    }

    suspend fun screenRecord(action: String, durationSec: Int = 30): ToolExecutionResult {
        val normalized = action.trim().lowercase()
        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)

        if (backend == PrivilegeBackend.NONE) {
            return baseTools.failureResult(
                "Screen recording requires Shizuku or Root access (current backend: Native)."
            )
        }

        return when (normalized) {
            "start" -> {
                val clampedSec = durationSec.coerceIn(1, 180)
                val outPath = "/sdcard/Movies/PhoneAgent_rec_${System.currentTimeMillis()}.mp4"
                val cmd = "mkdir -p /sdcard/Movies && nohup screenrecord --time-limit $clampedSec ${baseTools.shellQuote(outPath)} >/dev/null 2>&1 &"
                val (used, res) = commandExecutor.exec(cmd, pref)
                if (res.exitCode == 0) {
                    lastScreenRecordPath = outPath
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "start")
                            put("durationSec", clampedSec)
                            put("filePath", outPath)
                        },
                        displaySummary = "Started screen recording (${clampedSec}s) via ${used.name} -> $outPath",
                        usedBackend = used.name,
                    )
                } else {
                    baseTools.failureResult("Screen record start failed (${used.name}): ${res.stderr.ifBlank { "exit ${res.exitCode}" }}")
                }
            }

            "stop" -> {
                val (used, res) = commandExecutor.exec("pkill -INT screenrecord || killall -INT screenrecord", pref)
                val path = lastScreenRecordPath
                if (res.exitCode == 0) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "stop")
                            put("stopped", true)
                            path?.let { put("filePath", it) }
                        },
                        displaySummary = if (path != null) {
                            "Stopped screen recording via ${used.name} (saved to $path)"
                        } else {
                            "Stopped screen recording via ${used.name}"
                        },
                        usedBackend = used.name,
                    )
                } else {
                    baseTools.failureResult("No active screenrecord process stopped (${used.name}): ${res.stderr.ifBlank { "exit ${res.exitCode}" }}")
                }
            }

            else -> baseTools.failureResult("Unsupported screen record action: $action (use start or stop)")
        }
    }

    fun emergencyCheckIn(
        contact: String,
        message: String?,
        includeGps: Boolean = true,
    ): ToolExecutionResult {
        val cleanContact = contact.trim()
        if (cleanContact.isEmpty()) {
            return baseTools.failureResult("Contact name or number is required for emergency check-in")
        }

        val coords = if (includeGps) resolveLastKnownGps() else null
        val mapsLink = coords?.let { (lat, lon) ->
            String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", lat, lon)
        }
        val bodyText = message?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Emergency check-in: I'm sharing my status and location with you."
        val preparedSummary = buildString {
            append("Check-in for ").append(cleanContact).append(": ").append(bodyText)
            if (mapsLink != null) {
                append(" Location: ").append(mapsLink)
            } else if (includeGps) {
                append(" (Location unavailable — permission missing or no cached fix)")
            }
        }

        val output = buildJsonObject {
            put("contact", cleanContact)
            put("message", bodyText)
            put("preparedMessage", preparedSummary)
            put("includeGps", includeGps)
            put("autoSent", false)
            put("autoDialed", false)
            put("requiresUserConfirmation", true)
            if (coords != null) {
                put("latitude", coords.first)
                put("longitude", coords.second)
            }
            if (mapsLink != null) {
                put("mapsLink", mapsLink)
            }
        }

        return ToolExecutionResult(
            ok = true,
            output = output,
            displaySummary = "Prepared check-in for $cleanContact (NOT auto-sent): $preparedSummary",
            usedBackend = "Native",
        )
    }

    fun spellAndPronounce(text: String): ToolExecutionResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return baseTools.failureResult("Text is required for spell_and_pronounce")
        }

        val nato = toNatoPhonetic(trimmed)
        val breakdown = buildJsonArray {
            for (ch in trimmed) {
                if (ch.isWhitespace()) continue
                val label = when {
                    ch.isLetter() -> {
                        val phonetic = NATO_LETTERS[ch.uppercaseChar()] ?: ch.toString()
                        val caseLabel = if (ch.isUpperCase()) "uppercase" else "lowercase"
                        "$ch -> $phonetic ($caseLabel)"
                    }
                    ch.isDigit() -> {
                        val phonetic = NATO_DIGITS[ch] ?: ch.toString()
                        "$ch -> $phonetic (digit)"
                    }
                    else -> "$ch -> ${describeSymbol(ch)} (symbol)"
                }
                add(kotlinx.serialization.json.JsonPrimitive(label))
            }
        }

        val tips = buildList {
            val words = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
            add("Length: ${trimmed.length} character(s) across ${words.size} word(s).")
            if (trimmed.any { it.isUpperCase() } && trimmed.any { it.isLowerCase() }) {
                add("Mixed case: specify uppercase vs lowercase letters if dictating a code or password.")
            }
            if (trimmed.any { it.isDigit() }) {
                add("Contains digits: pronounce '9' as 'Niner' and '0' as 'Zero' to avoid confusion with 'O'.")
            }
            if (trimmed.any { !it.isLetterOrDigit() && !it.isWhitespace() }) {
                add("Contains punctuation/symbols: call out symbols explicitly.")
            }
        }

        val output = buildJsonObject {
            put("text", trimmed)
            put("natoPhonetic", nato)
            put("breakdown", breakdown)
            put("pronunciationTips", buildJsonArray { tips.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        }

        return ToolExecutionResult(
            ok = true,
            output = output,
            displaySummary = "\"$trimmed\" -> $nato",
            usedBackend = "Native",
        )
    }

    @SuppressLint("MissingPermission")
    private fun resolveLastKnownGps(): Pair<Double, Double>? {
        val hasCoarse = permissionBroker.hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        val hasFine = permissionBroker.hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        if (!hasCoarse && !hasFine) return null

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        )
        var best: Location? = null
        for (provider in providers) {
            val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        return best?.let { it.latitude to it.longitude }
    }

    private fun describeSymbol(ch: Char): String = when (ch) {
        '-' -> "dash/hyphen"
        '_' -> "underscore"
        '.' -> "dot/period"
        ',' -> "comma"
        '@' -> "at sign"
        '/' -> "slash"
        '#' -> "hash/pound"
        '!' -> "exclamation mark"
        '?' -> "question mark"
        '+' -> "plus"
        '=' -> "equals"
        ':' -> "colon"
        else -> "symbol '$ch'"
    }

    companion object {
        private val stopwatchLock = Any()
        private var swRunning: Boolean = false
        private var swStartEpochMs: Long = 0L
        private var swAccumulatedMs: Long = 0L
        private val swLapsMs: MutableList<Long> = mutableListOf()

        private val TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

        private val CITY_ZONE_MAP: Map<String, String> = mapOf(
            "tokyo" to "Asia/Tokyo",
            "osaka" to "Asia/Tokyo",
            "new york" to "America/New_York",
            "nyc" to "America/New_York",
            "london" to "Europe/London",
            "istanbul" to "Europe/Istanbul",
            "ankara" to "Europe/Istanbul",
            "paris" to "Europe/Paris",
            "berlin" to "Europe/Berlin",
            "munich" to "Europe/Berlin",
            "dubai" to "Asia/Dubai",
            "abu dhabi" to "Asia/Dubai",
            "seoul" to "Asia/Seoul",
            "singapore" to "Asia/Singapore",
            "sydney" to "Australia/Sydney",
            "melbourne" to "Australia/Melbourne",
            "los angeles" to "America/Los_Angeles",
            "la" to "America/Los_Angeles",
            "san francisco" to "America/Los_Angeles",
            "seattle" to "America/Los_Angeles",
            "chicago" to "America/Chicago",
            "dallas" to "America/Chicago",
            "houston" to "America/Chicago",
            "toronto" to "America/Toronto",
            "montreal" to "America/Toronto",
            "vancouver" to "America/Vancouver",
            "sao paulo" to "America/Sao_Paulo",
            "são paulo" to "America/Sao_Paulo",
            "rio de janeiro" to "America/Sao_Paulo",
            "cairo" to "Africa/Cairo",
            "mumbai" to "Asia/Kolkata",
            "delhi" to "Asia/Kolkata",
            "new delhi" to "Asia/Kolkata",
            "bangalore" to "Asia/Kolkata",
            "bengaluru" to "Asia/Kolkata",
            "beijing" to "Asia/Shanghai",
            "shanghai" to "Asia/Shanghai",
            "hong kong" to "Asia/Hong_Kong",
            "taipei" to "Asia/Taipei",
            "moscow" to "Europe/Moscow",
            "madrid" to "Europe/Madrid",
            "rome" to "Europe/Rome",
            "amsterdam" to "Europe/Amsterdam",
            "zurich" to "Europe/Zurich",
            "vienna" to "Europe/Vienna",
            "athens" to "Europe/Athens",
            "lisbon" to "Europe/Lisbon",
            "dublin" to "Europe/Dublin",
            "stockholm" to "Europe/Stockholm",
            "warsaw" to "Europe/Warsaw",
            "riyadh" to "Asia/Riyadh",
            "doha" to "Asia/Qatar",
            "tel aviv" to "Asia/Jerusalem",
            "jerusalem" to "Asia/Jerusalem",
            "bangkok" to "Asia/Bangkok",
            "jakarta" to "Asia/Jakarta",
            "kuala lumpur" to "Asia/Kuala_Lumpur",
            "manila" to "Asia/Manila",
            "karachi" to "Asia/Karachi",
            "dhaka" to "Asia/Dhaka",
            "auckland" to "Pacific/Auckland",
            "honolulu" to "Pacific/Honolulu",
            "anchorage" to "America/Anchorage",
            "denver" to "America/Denver",
            "phoenix" to "America/Phoenix",
            "mexico city" to "America/Mexico_City",
            "bogota" to "America/Bogota",
            "lima" to "America/Lima",
            "buenos aires" to "America/Argentina/Buenos_Aires",
            "santiago" to "America/Santiago",
            "johannesburg" to "Africa/Johannesburg",
            "lagos" to "Africa/Lagos",
            "nairobi" to "Africa/Nairobi",
            "casablanca" to "Africa/Casablanca",
            "utc" to "UTC",
            "gmt" to "GMT",
        )

        private val NATO_LETTERS: Map<Char, String> = mapOf(
            'A' to "Alfa",
            'B' to "Bravo",
            'C' to "Charlie",
            'D' to "Delta",
            'E' to "Echo",
            'F' to "Foxtrot",
            'G' to "Golf",
            'H' to "Hotel",
            'I' to "India",
            'J' to "Juliett",
            'K' to "Kilo",
            'L' to "Lima",
            'M' to "Mike",
            'N' to "November",
            'O' to "Oscar",
            'P' to "Papa",
            'Q' to "Quebec",
            'R' to "Romeo",
            'S' to "Sierra",
            'T' to "Tango",
            'U' to "Uniform",
            'V' to "Victor",
            'W' to "Whiskey",
            'X' to "X-ray",
            'Y' to "Yankee",
            'Z' to "Zulu",
        )

        private val NATO_DIGITS: Map<Char, String> = mapOf(
            '0' to "Zero",
            '1' to "One",
            '2' to "Two",
            '3' to "Three",
            '4' to "Four",
            '5' to "Five",
            '6' to "Six",
            '7' to "Seven",
            '8' to "Eight",
            '9' to "Niner",
        )

        fun worldClock(
            cityOrZone: String,
            compareWithZone: String? = null,
            nowEpochMs: Long = System.currentTimeMillis(),
        ): ToolExecutionResult {
            val targetZone = resolveZoneId(cityOrZone)
                ?: return ToolExecutionResult(
                    ok = false,
                    output = buildJsonObject { put("error", "Unknown city or time zone: $cityOrZone") },
                    displaySummary = "Unknown city or time zone: $cityOrZone",
                    usedBackend = "Native",
                )

            val instant = Instant.ofEpochMilli(nowEpochMs)
            val targetZdt = instant.atZone(targetZone)
            val formattedTime = TIME_FORMATTER.format(targetZdt)
            val offsetId = if (targetZdt.offset.id == "Z") "+00:00" else targetZdt.offset.id

            val compareZone = if (!compareWithZone.isNullOrBlank()) {
                resolveZoneId(compareWithZone)
                    ?: return ToolExecutionResult(
                        ok = false,
                        output = buildJsonObject { put("error", "Unknown comparison city or time zone: $compareWithZone") },
                        displaySummary = "Unknown comparison city or time zone: $compareWithZone",
                        usedBackend = "Native",
                    )
            } else {
                null
            }

            val compareZdt = compareZone?.let { instant.atZone(it) }
            val hourDiff = compareZdt?.let {
                (targetZdt.offset.totalSeconds - it.offset.totalSeconds) / 3600.0
            }

            val output = buildJsonObject {
                put("query", cityOrZone.trim())
                put("zoneId", targetZone.id)
                put("localTime", formattedTime)
                put("utcOffset", offsetId)
                if (compareZone != null && compareZdt != null && hourDiff != null) {
                    val compareOffsetId = if (compareZdt.offset.id == "Z") "+00:00" else compareZdt.offset.id
                    put("compareZoneId", compareZone.id)
                    put("compareLocalTime", TIME_FORMATTER.format(compareZdt))
                    put("compareUtcOffset", compareOffsetId)
                    put("hourDifference", hourDiff)
                }
            }

            val summary = buildString {
                append("${targetZone.id}: $formattedTime (UTC$offsetId)")
                if (compareZone != null && compareZdt != null && hourDiff != null) {
                    val diffStr = if (hourDiff % 1.0 == 0.0) {
                        val intDiff = hourDiff.toInt()
                        if (intDiff >= 0) "+${intDiff}h" else "${intDiff}h"
                    } else {
                        val sign = if (hourDiff >= 0) "+" else "-"
                        String.format(Locale.US, "%s%.1fh", sign, abs(hourDiff))
                    }
                    append(" | $diffStr vs ${compareZone.id} (${TIME_FORMATTER.format(compareZdt)})")
                }
            }

            return ToolExecutionResult(
                ok = true,
                output = output,
                displaySummary = summary,
                usedBackend = "Native",
            )
        }

        private fun resolveZoneId(input: String): ZoneId? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null

            val normalizedKey = trimmed.lowercase(Locale.US)
                .replace('_', ' ')
                .replace('-', ' ')
                .replace(Regex("\\s+"), " ")
            CITY_ZONE_MAP[normalizedKey]?.let { mapped ->
                return runCatching { ZoneId.of(mapped) }.getOrNull()
            }

            runCatching { ZoneId.of(trimmed) }.getOrNull()?.let { return it }

            val lowerTrimmed = trimmed.lowercase(Locale.US)
            val available = ZoneId.getAvailableZoneIds()
            available.firstOrNull { it.equals(trimmed, ignoreCase = true) }?.let {
                return runCatching { ZoneId.of(it) }.getOrNull()
            }
            val suffix = "/${lowerTrimmed.replace(' ', '_')}"
            available.firstOrNull { it.lowercase(Locale.US).endsWith(suffix) }?.let {
                return runCatching { ZoneId.of(it) }.getOrNull()
            }

            return null
        }

        fun computeStopwatchState(
            action: String,
            nowMs: Long = System.currentTimeMillis(),
        ): StopwatchSnapshot {
            val normalized = action.trim().lowercase(Locale.US)
            synchronized(stopwatchLock) {
                when (normalized) {
                    "start" -> {
                        if (!swRunning) {
                            swRunning = true
                            swStartEpochMs = nowMs
                        }
                    }
                    "stop" -> {
                        if (swRunning) {
                            swAccumulatedMs += (nowMs - swStartEpochMs).coerceAtLeast(0L)
                            swRunning = false
                        }
                    }
                    "lap" -> {
                        val elapsed = currentElapsedLocked(nowMs)
                        swLapsMs.add(elapsed)
                    }
                    "reset" -> {
                        swRunning = false
                        swStartEpochMs = 0L
                        swAccumulatedMs = 0L
                        swLapsMs.clear()
                    }
                    "status" -> Unit
                    else -> throw IllegalArgumentException("Unsupported stopwatch action: $action")
                }
                return StopwatchSnapshot(
                    running = swRunning,
                    elapsedMs = currentElapsedLocked(nowMs),
                    lapsMs = swLapsMs.toList(),
                )
            }
        }

        private fun currentElapsedLocked(nowMs: Long): Long {
            val activeDelta = if (swRunning) (nowMs - swStartEpochMs).coerceAtLeast(0L) else 0L
            return swAccumulatedMs + activeDelta
        }

        fun stopwatch(
            action: String,
            nowMs: Long = System.currentTimeMillis(),
        ): ToolExecutionResult {
            val normalized = action.trim().lowercase(Locale.US)
            if (normalized !in setOf("start", "lap", "stop", "reset", "status")) {
                return ToolExecutionResult(
                    ok = false,
                    output = buildJsonObject {
                        put("error", "Unsupported stopwatch action: $action (use start, lap, stop, reset, or status)")
                    },
                    displaySummary = "Unsupported stopwatch action: $action",
                    usedBackend = "Native",
                )
            }

            val snap = computeStopwatchState(normalized, nowMs)
            val formatted = formatDurationMs(snap.elapsedMs)
            val output = buildJsonObject {
                put("action", normalized)
                put("running", snap.running)
                put("elapsedMs", snap.elapsedMs)
                put("formattedElapsed", formatted)
                put("lapsMs", buildJsonArray { snap.lapsMs.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            }
            val stateLabel = if (snap.running) "running" else "stopped"
            val lapSuffix = if (snap.lapsMs.isNotEmpty()) ", ${snap.lapsMs.size} lap(s)" else ""
            return ToolExecutionResult(
                ok = true,
                output = output,
                displaySummary = "Stopwatch ($stateLabel): $formatted$lapSuffix",
                usedBackend = "Native",
            )
        }

        private fun formatDurationMs(ms: Long): String {
            val safeMs = ms.coerceAtLeast(0L)
            val totalSeconds = safeMs / 1000L
            val millis = safeMs % 1000L
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0) {
                String.format(Locale.US, "%d:%02d:%02d.%03d", hours, minutes, seconds, millis)
            } else {
                String.format(Locale.US, "%02d:%02d.%03d", minutes, seconds, millis)
            }
        }

        fun toNatoPhonetic(text: String): String {
            if (text.isBlank()) return ""
            val tokens = mutableListOf<String>()
            for (ch in text) {
                when {
                    ch.isWhitespace() -> Unit
                    ch.isLetter() -> {
                        val upper = ch.uppercaseChar()
                        tokens += NATO_LETTERS[upper] ?: upper.toString()
                    }
                    ch.isDigit() -> {
                        tokens += NATO_DIGITS[ch] ?: ch.toString()
                    }
                    else -> tokens += ch.toString()
                }
            }
            return tokens.joinToString(" ")
        }

        fun parseFocusProfile(name: String): FocusProfile? = when (name.trim().lowercase(Locale.US)) {
            "work" -> FocusProfile.WORK
            "sleep" -> FocusProfile.SLEEP
            "driving" -> FocusProfile.DRIVING
            "gaming" -> FocusProfile.GAMING
            "normal" -> FocusProfile.NORMAL
            else -> null
        }
    }
}
