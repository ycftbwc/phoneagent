package dev.phoneagent.app.tools

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import dev.phoneagent.app.MainActivity
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AssistantMemoryStore
import dev.phoneagent.app.data.NamedTimerItem
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.privilege.PrivilegeBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

data class HelpTopic(
    val id: String,
    val title: String,
    val keywords: List<String>,
    val summary: String,
    val steps: List<String>,
)

data class DeviceHelpMatch(
    val topic: HelpTopic,
    val score: Int,
)

class SiriAccessibilityAndTimersTools(
    private val context: Context,
    private val baseTools: AssistantTools,
    private val commandExecutor: CommandExecutor,
    private val permissionBroker: PermissionBroker,
    private val memoryStore: AssistantMemoryStore,
    private val settingsProvider: () -> AgentSettings,
) {
    private val timerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val timerWatchers = ConcurrentHashMap<String, Job>()

    fun manageMultiTimers(
        action: String,
        label: String? = null,
        seconds: Int? = null,
        minutes: Int? = null,
    ): ToolExecutionResult {
        return manageMultiTimersWithStore(
            memoryStore = memoryStore,
            action = action,
            label = label,
            seconds = seconds,
            minutes = minutes,
            nowEpochMs = System.currentTimeMillis(),
            onScheduleWatcher = ::scheduleTimerWatcher,
            onCancelWatcher = ::cancelTimerWatcher,
        )
    }

    suspend fun setRepeatingAlarm(
        hour: Int,
        minute: Int,
        label: String? = null,
        daysCsv: String? = null,
    ): ToolExecutionResult {
        if (hour !in 0..23 || minute !in 0..59) {
            return baseTools.failureResult("Invalid alarm time: hour must be 0-23 and minute 0-59")
        }
        val parsedDays = parseAlarmDays(daysCsv)
        if (!daysCsv.isNullOrBlank() && parsedDays.isEmpty()) {
            return baseTools.failureResult(
                "Could not parse alarm days from '$daysCsv'. Use e.g. 'mon,wed,fri', 'weekdays', 'weekends', or 'daily'."
            )
        }

        val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (cleanLabel != null) {
                putExtra(AlarmClock.EXTRA_MESSAGE, cleanLabel)
            }
            if (parsedDays.isNotEmpty()) {
                putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(parsedDays))
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val formattedTime = String.format(Locale.US, "%02d:%02d", hour, minute)
        val dayNames = parsedDays.map(::calendarDayShortName)
        val summary = buildString {
            append("Set alarm for $formattedTime")
            if (cleanLabel != null) append(" ($cleanLabel)")
            if (dayNames.isNotEmpty()) append(" on ${dayNames.joinToString(", ")}")
        }

        val output = buildJsonObject {
            put("hour", hour)
            put("minute", minute)
            put("timeFormatted", formattedTime)
            if (cleanLabel != null) put("label", cleanLabel)
            put("days", buildJsonArray { dayNames.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            put("skipUi", true)
        }

        return baseTools.startIntentSafely(
            intent = intent,
            summary = summary,
            output = output,
            privilegedShellCmd = null,
        )
    }

    fun manageVocalShortcuts(
        action: String,
        phrase: String? = null,
        actionType: String? = null,
        target: String? = null,
    ): ToolExecutionResult {
        return manageVocalShortcutsWithStore(
            memoryStore = memoryStore,
            action = action,
            phrase = phrase,
            actionType = actionType,
            target = target,
        )
    }

    fun deviceHelp(query: String): ToolExecutionResult {
        return deviceHelpResponse(query)
    }

    suspend fun extendedSystemControl(
        setting: String,
        value: String? = null,
        enabled: Boolean? = null,
    ): ToolExecutionResult {
        val norm = setting.trim().lowercase()
        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        val privileged = backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT

        when (norm) {
            "rotation_lock", "lock_rotation", "screen_rotation_lock", "orientation_lock" -> {
                val lock = enabled ?: parseBooleanValue(value)
                    ?: return baseTools.failureResult("Specify enabled=true/false for rotation_lock")
                val accelValue = if (lock) 0 else 1

                if (privileged) {
                    val (used, res) = commandExecutor.exec(
                        "settings put system accelerometer_rotation $accelValue",
                        pref,
                    )
                    if (res.exitCode == 0) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "rotation_lock")
                                put("locked", lock)
                                put("accelerometerRotation", accelValue)
                            },
                            displaySummary = "Rotation lock ${if (lock) "enabled" else "disabled"} via ${used.name}",
                            usedBackend = used.name,
                        )
                    }
                }

                if (permissionBroker.canWriteSettings()) {
                    val wrote = runCatching {
                        Settings.System.putInt(
                            context.contentResolver,
                            Settings.System.ACCELEROMETER_ROTATION,
                            accelValue,
                        )
                        true
                    }.getOrDefault(false)
                    if (wrote) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "rotation_lock")
                                put("locked", lock)
                                put("accelerometerRotation", accelValue)
                            },
                            displaySummary = "Rotation lock ${if (lock) "enabled" else "disabled"}",
                            usedBackend = "Native",
                        )
                    }
                }

                return openFallbackSettings(
                    action = Settings.ACTION_DISPLAY_SETTINGS,
                    settingName = "rotation_lock",
                    summary = "Opened display settings to adjust rotation lock",
                )
            }

            "auto_brightness", "adaptive_brightness", "brightness_mode" -> {
                val enableAuto = enabled ?: parseBooleanValue(value)
                    ?: return baseTools.failureResult("Specify enabled=true/false for auto_brightness")
                val modeVal = if (enableAuto) {
                    Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                } else {
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                }

                if (privileged) {
                    val (used, res) = commandExecutor.exec(
                        "settings put system screen_brightness_mode $modeVal",
                        pref,
                    )
                    if (res.exitCode == 0) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "auto_brightness")
                                put("enabled", enableAuto)
                            },
                            displaySummary = "Auto-brightness ${if (enableAuto) "enabled" else "disabled"} via ${used.name}",
                            usedBackend = used.name,
                        )
                    }
                }

                if (permissionBroker.canWriteSettings()) {
                    val wrote = runCatching {
                        Settings.System.putInt(
                            context.contentResolver,
                            Settings.System.SCREEN_BRIGHTNESS_MODE,
                            modeVal,
                        )
                        true
                    }.getOrDefault(false)
                    if (wrote) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "auto_brightness")
                                put("enabled", enableAuto)
                            },
                            displaySummary = "Auto-brightness ${if (enableAuto) "enabled" else "disabled"}",
                            usedBackend = "Native",
                        )
                    }
                }

                return openFallbackSettings(
                    action = Settings.ACTION_DISPLAY_SETTINGS,
                    settingName = "auto_brightness",
                    summary = "Opened display settings to adjust adaptive brightness",
                )
            }

            "screen_timeout", "display_timeout", "sleep_timeout", "timeout" -> {
                val timeoutMs = normalizeTimeoutMs(value)
                    ?: return baseTools.failureResult(
                        "Provide a valid screen timeout value such as '30s', '2m', or '60000ms'"
                    )

                if (privileged) {
                    val (used, res) = commandExecutor.exec(
                        "settings put system screen_off_timeout $timeoutMs",
                        pref,
                    )
                    if (res.exitCode == 0) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "screen_timeout")
                                put("timeoutMs", timeoutMs)
                                put("formatted", formatDurationReadable(timeoutMs))
                            },
                            displaySummary = "Screen timeout set to ${formatDurationReadable(timeoutMs)} via ${used.name}",
                            usedBackend = used.name,
                        )
                    }
                }

                if (permissionBroker.canWriteSettings()) {
                    val wrote = runCatching {
                        Settings.System.putInt(
                            context.contentResolver,
                            Settings.System.SCREEN_OFF_TIMEOUT,
                            timeoutMs.toInt(),
                        )
                        true
                    }.getOrDefault(false)
                    if (wrote) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "screen_timeout")
                                put("timeoutMs", timeoutMs)
                                put("formatted", formatDurationReadable(timeoutMs))
                            },
                            displaySummary = "Screen timeout set to ${formatDurationReadable(timeoutMs)}",
                            usedBackend = "Native",
                        )
                    }
                }

                return openFallbackSettings(
                    action = Settings.ACTION_DISPLAY_SETTINGS,
                    settingName = "screen_timeout",
                    summary = "Opened display settings to adjust screen timeout",
                )
            }

            "dark_mode", "night_mode", "dark_theme", "dark" -> {
                val enableDark = enabled ?: parseBooleanValue(value)
                    ?: return baseTools.failureResult("Specify enabled=true/false for dark_mode")

                if (privileged) {
                    val (used, res) = commandExecutor.exec(
                        "cmd uimode night ${if (enableDark) "yes" else "no"}",
                        pref,
                    )
                    if (res.exitCode == 0) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "dark_mode")
                                put("enabled", enableDark)
                            },
                            displaySummary = "Dark mode ${if (enableDark) "enabled" else "disabled"} via ${used.name}",
                            usedBackend = used.name,
                        )
                    }
                }

                val uiModeApplied = runCatching {
                    val um = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
                    if (um != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        um.setApplicationNightMode(
                            if (enableDark) UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
                        )
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)

                if (uiModeApplied) {
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("setting", "dark_mode")
                            put("enabled", enableDark)
                            put("scope", "app")
                        },
                        displaySummary = "App dark mode ${if (enableDark) "enabled" else "disabled"} (open Display settings for system-wide toggle)",
                        usedBackend = "Native",
                    )
                }

                return openFallbackSettings(
                    action = Settings.ACTION_DISPLAY_SETTINGS,
                    settingName = "dark_mode",
                    summary = "Opened display settings to toggle dark mode",
                )
            }

            "color_inversion", "invert_colors", "invert", "negative_colors" -> {
                val enableInv = enabled ?: parseBooleanValue(value)
                    ?: return baseTools.failureResult("Specify enabled=true/false for color_inversion")
                val valInt = if (enableInv) 1 else 0

                if (privileged) {
                    val (used, res) = commandExecutor.exec(
                        "settings put secure accessibility_display_inversion_enabled $valInt",
                        pref,
                    )
                    if (res.exitCode == 0) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "color_inversion")
                                put("enabled", enableInv)
                            },
                            displaySummary = "Color inversion ${if (enableInv) "enabled" else "disabled"} via ${used.name}",
                            usedBackend = used.name,
                        )
                    }
                }

                return openFallbackSettings(
                    action = Settings.ACTION_ACCESSIBILITY_SETTINGS,
                    settingName = "color_inversion",
                    summary = "Opened accessibility settings to toggle color inversion",
                )
            }

            "grayscale", "monochrome", "color_correction", "daltonizer" -> {
                val enableGray = enabled ?: parseBooleanValue(value)
                    ?: return baseTools.failureResult("Specify enabled=true/false for grayscale")

                if (privileged) {
                    val cmd = if (enableGray) {
                        "settings put secure accessibility_display_daltonizer_enabled 1 && settings put secure accessibility_display_daltonizer 0"
                    } else {
                        "settings put secure accessibility_display_daltonizer_enabled 0"
                    }
                    val (used, res) = commandExecutor.exec(cmd, pref)
                    if (res.exitCode == 0) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "grayscale")
                                put("enabled", enableGray)
                            },
                            displaySummary = "Grayscale mode ${if (enableGray) "enabled" else "disabled"} via ${used.name}",
                            usedBackend = used.name,
                        )
                    }
                }

                return openFallbackSettings(
                    action = Settings.ACTION_ACCESSIBILITY_SETTINGS,
                    settingName = "grayscale",
                    summary = "Opened accessibility settings to toggle grayscale/color correction",
                )
            }

            "font_scale", "text_size", "font_size", "display_font_scale" -> {
                val scale = parseFontScale(value)
                    ?: return baseTools.failureResult(
                        "Specify a font scale value like '0.85', '1.0', '1.15', '1.3', or 'small'/'normal'/'large'/'largest'"
                    )

                if (privileged) {
                    val (used, res) = commandExecutor.exec(
                        "settings put system font_scale $scale",
                        pref,
                    )
                    if (res.exitCode == 0) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "font_scale")
                                put("fontScale", scale)
                            },
                            displaySummary = "Font scale set to $scale via ${used.name}",
                            usedBackend = used.name,
                        )
                    }
                }

                if (permissionBroker.canWriteSettings()) {
                    val wrote = runCatching {
                        Settings.System.putFloat(
                            context.contentResolver,
                            Settings.System.FONT_SCALE,
                            scale,
                        )
                        true
                    }.getOrDefault(false)
                    if (wrote) {
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("setting", "font_scale")
                                put("fontScale", scale)
                            },
                            displaySummary = "Font scale set to $scale",
                            usedBackend = "Native",
                        )
                    }
                }

                return openFallbackSettings(
                    action = Settings.ACTION_DISPLAY_SETTINGS,
                    settingName = "font_scale",
                    summary = "Opened display settings to adjust font size",
                )
            }

            else -> return baseTools.failureResult(
                "Unsupported extended setting: $setting. Supported: rotation_lock, auto_brightness, screen_timeout, dark_mode, color_inversion, grayscale, font_scale."
            )
        }
    }

    private suspend fun openFallbackSettings(
        action: String,
        settingName: String,
        summary: String,
    ): ToolExecutionResult {
        return baseTools.startIntentSafely(
            intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            summary = summary,
            output = buildJsonObject {
                put("setting", settingName)
                put("fallbackOpened", action)
            },
            privilegedShellCmd = "am start --user 0 -a $action",
        )
    }

    private fun scheduleTimerWatcher(item: NamedTimerItem) {
        timerWatchers[item.id]?.cancel()
        val delayMs = computeRemainingTimerMs(item, System.currentTimeMillis())
        if (!item.running || delayMs <= 0L) return

        val job = timerScope.launch {
            delay(delayMs)
            val current = memoryStore.listNamedTimers().firstOrNull { it.id == item.id } ?: return@launch
            if (!current.running) return@launch
            val rem = computeRemainingTimerMs(current, System.currentTimeMillis())
            if (rem <= 0L) {
                memoryStore.upsertNamedTimer(
                    current.copy(
                        running = false,
                        remainingMs = 0L,
                        targetEndEpochMs = 0L,
                    )
                )
                postTimerCompleteNotification(current)
            }
        }
        timerWatchers[item.id] = job
    }

    private fun cancelTimerWatcher(timerId: String) {
        if (timerId == "*" || timerId.equals("all", ignoreCase = true)) {
            timerWatchers.values.forEach { it.cancel() }
            timerWatchers.clear()
        } else {
            timerWatchers.remove(timerId)?.cancel()
        }
    }

    private fun postTimerCompleteNotification(timer: NamedTimerItem) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(TIMER_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        TIMER_CHANNEL_ID,
                        "PhoneAgent Timers",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "Alerts when named countdown timers finish"
                        enableVibration(true)
                        enableLights(true)
                    }
                )
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pi = PendingIntent.getActivity(
                context,
                timer.id.hashCode(),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(context, TIMER_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("Timer finished: ${timer.label}")
                .setContentText("${formatDurationReadable(timer.totalMs)} countdown complete.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(timer.id.hashCode(), notif)
        }
    }

    companion object {
        private const val TIMER_CHANNEL_ID = "phoneagent_timers"
        private const val MIN_TIMEOUT_MS = 5_000L
        private const val MAX_TIMEOUT_MS = 1_800_000L

        fun computeRemainingTimerMs(
            timer: NamedTimerItem,
            nowEpochMs: Long = System.currentTimeMillis(),
        ): Long {
            if (!timer.running) return timer.remainingMs.coerceAtLeast(0L)
            if (timer.targetEndEpochMs > 0L) {
                return (timer.targetEndEpochMs - nowEpochMs).coerceAtLeast(0L)
            }
            return timer.remainingMs.coerceAtLeast(0L)
        }

        fun formatDurationReadable(durationMs: Long): String {
            val totalSeconds = (durationMs.coerceAtLeast(0L) / 1000L)
            if (totalSeconds == 0L) return "0s"
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return buildList {
                if (hours > 0L) add("${hours}h")
                if (minutes > 0L) add("${minutes}m")
                if (seconds > 0L) add("${seconds}s")
            }.joinToString(" ")
        }

        fun parseAlarmDays(daysCsv: String?): List<Int> {
            val raw = daysCsv?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return emptyList()
            val result = linkedSetOf<Int>()
            val tokens = raw.split(',', ';', '|', ' ')
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            var index = 0
            while (index < tokens.size) {
                val token = tokens[index]
                if (token == "every" && index + 1 < tokens.size && tokens[index + 1] == "day") {
                    result.addAll(ALL_DAYS)
                    index += 2
                    continue
                }
                when (token) {
                    "daily", "everyday", "all" -> result.addAll(ALL_DAYS)
                    "weekdays", "weekday", "workdays", "workday" -> result.addAll(WEEKDAYS)
                    "weekends", "weekend" -> result.addAll(WEEKENDS)
                    "sun", "sunday", "su" -> result.add(Calendar.SUNDAY)
                    "mon", "monday", "mo" -> result.add(Calendar.MONDAY)
                    "tue", "tues", "tuesday", "tu" -> result.add(Calendar.TUESDAY)
                    "wed", "wednesday", "we" -> result.add(Calendar.WEDNESDAY)
                    "thu", "thur", "thurs", "thursday", "th" -> result.add(Calendar.THURSDAY)
                    "fri", "friday", "fr" -> result.add(Calendar.FRIDAY)
                    "sat", "saturday", "sa" -> result.add(Calendar.SATURDAY)
                }
                index++
            }
            return result.toList()
        }

        fun normalizeTimeoutMs(raw: String?): Long? {
            val text = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val match = Regex("""^(\d+(?:\.\d+)?)\s*(ms|milliseconds?|s|sec|secs|seconds?|m|min|mins|minutes?|h|hr|hrs|hours?)?$""")
                .matchEntire(text) ?: return null
            val numeric = match.groupValues[1].toDoubleOrNull() ?: return null
            if (numeric <= 0.0) return null
            val unit = match.groupValues[2]
            val rawMs = when {
                unit.startsWith("ms") || unit.startsWith("millisecond") -> numeric.roundToLongSafe()
                unit.startsWith("h") -> (numeric * 3_600_000.0).roundToLongSafe()
                unit.startsWith("m") -> (numeric * 60_000.0).roundToLongSafe()
                unit.startsWith("s") -> (numeric * 1_000.0).roundToLongSafe()
                else -> {
                    // Bare number: treat <= 3600 as seconds, larger values as milliseconds
                    if (numeric <= 3_600.0) (numeric * 1_000.0).roundToLongSafe()
                    else numeric.roundToLongSafe()
                }
            }
            return rawMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        }

        fun searchHelpTopics(query: String, limit: Int = 3): List<DeviceHelpMatch> {
            val clean = query.trim().lowercase()
            if (clean.isEmpty()) {
                return HELP_TOPICS.take(limit).map { DeviceHelpMatch(it, score = 1) }
            }
            val queryTokens = clean.split(Regex("""[^a-z0-9]+"""))
                .filter { it.length >= 2 && it !in STOP_WORDS }

            return HELP_TOPICS.mapNotNull { topic ->
                var score = 0
                val titleLower = topic.title.lowercase()
                val summaryLower = topic.summary.lowercase()
                val stepsLower = topic.steps.joinToString(" ").lowercase()

                if (titleLower.contains(clean)) score += 40
                for (kw in topic.keywords) {
                    val kwLower = kw.lowercase()
                    if (clean.contains(kwLower)) score += 25
                    for (tok in queryTokens) {
                        if (kwLower == tok) score += 15
                        else if (kwLower.contains(tok)) score += 8
                    }
                }
                for (tok in queryTokens) {
                    if (titleLower.contains(tok)) score += 12
                    if (summaryLower.contains(tok)) score += 5
                    if (stepsLower.contains(tok)) score += 3
                }
                if (score > 0) DeviceHelpMatch(topic, score) else null
            }.sortedByDescending { it.score }
                .take(limit)
        }

        internal fun manageMultiTimersWithStore(
            memoryStore: AssistantMemoryStore,
            action: String,
            label: String? = null,
            seconds: Int? = null,
            minutes: Int? = null,
            nowEpochMs: Long = System.currentTimeMillis(),
            onScheduleWatcher: ((NamedTimerItem) -> Unit)? = null,
            onCancelWatcher: ((String) -> Unit)? = null,
        ): ToolExecutionResult {
            val normAction = action.trim().lowercase()
            syncExpiredTimers(memoryStore, nowEpochMs, onCancelWatcher)

            when (normAction) {
                "start", "create", "new" -> {
                    val totalMs = ((minutes ?: 0).toLong() * 60_000L) + ((seconds ?: 0).toLong() * 1_000L)
                    if (totalMs <= 0L) {
                        return failure("Specify a positive timer duration in seconds or minutes")
                    }
                    val existing = memoryStore.listNamedTimers()
                    val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "Timer ${existing.size + 1}"
                    val item = NamedTimerItem(
                        label = cleanLabel,
                        totalMs = totalMs,
                        remainingMs = totalMs,
                        running = true,
                        targetEndEpochMs = nowEpochMs + totalMs,
                        createdAtMs = nowEpochMs,
                    )
                    memoryStore.upsertNamedTimer(item)
                    onScheduleWatcher?.invoke(item)
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "start")
                            put("timer", timerToJson(item, nowEpochMs))
                        },
                        displaySummary = "Started '${item.label}' timer for ${formatDurationReadable(totalMs)}",
                    )
                }

                "pause", "hold" -> {
                    val targets = findMatchingTimers(memoryStore.listNamedTimers(), label, allowAllWhenBlank = false)
                        ?: return failure("Multiple timers active; specify a label or 'all' to pause.")
                    if (targets.isEmpty()) return failure("No matching timer found to pause.")

                    val updated = targets.map { t ->
                        val rem = computeRemainingTimerMs(t, nowEpochMs)
                        onCancelWatcher?.invoke(t.id)
                        val next = t.copy(
                            running = false,
                            remainingMs = rem,
                            targetEndEpochMs = 0L,
                        )
                        memoryStore.upsertNamedTimer(next)
                        next
                    }
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "pause")
                            put("timers", buildJsonArray { updated.forEach { add(timerToJson(it, nowEpochMs)) } })
                        },
                        displaySummary = "Paused ${updated.joinToString(", ") { "'${it.label}' (${formatDurationReadable(it.remainingMs)} left)" }}",
                    )
                }

                "resume", "unpause" -> {
                    val targets = findMatchingTimers(memoryStore.listNamedTimers(), label, allowAllWhenBlank = false)
                        ?: return failure("Multiple timers found; specify a label or 'all' to resume.")
                    if (targets.isEmpty()) return failure("No matching timer found to resume.")

                    val updated = targets.map { t ->
                        val rem = computeRemainingTimerMs(t, nowEpochMs)
                        if (rem <= 0L) {
                            t
                        } else {
                            val next = t.copy(
                                running = true,
                                remainingMs = rem,
                                targetEndEpochMs = nowEpochMs + rem,
                            )
                            memoryStore.upsertNamedTimer(next)
                            onScheduleWatcher?.invoke(next)
                            next
                        }
                    }
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "resume")
                            put("timers", buildJsonArray { updated.forEach { add(timerToJson(it, nowEpochMs)) } })
                        },
                        displaySummary = "Resumed ${updated.joinToString(", ") { "'${it.label}'" }}",
                    )
                }

                "add_time", "add", "extend" -> {
                    val deltaMs = ((minutes ?: 0).toLong() * 60_000L) + ((seconds ?: 0).toLong() * 1_000L)
                    if (deltaMs == 0L) {
                        return failure("Specify non-zero seconds or minutes to add to the timer.")
                    }
                    val targets = findMatchingTimers(memoryStore.listNamedTimers(), label, allowAllWhenBlank = false)
                        ?: return failure("Multiple timers found; specify a label or 'all' to adjust.")
                    if (targets.isEmpty()) return failure("No matching timer found to add time.")

                    val updated = targets.map { t ->
                        val currentRem = computeRemainingTimerMs(t, nowEpochMs)
                        val newRem = (currentRem + deltaMs).coerceAtLeast(0L)
                        val newTotal = maxOf(t.totalMs, newRem)
                        onCancelWatcher?.invoke(t.id)
                        val next = if (t.running && newRem > 0L) {
                            t.copy(
                                totalMs = newTotal,
                                remainingMs = newRem,
                                running = true,
                                targetEndEpochMs = nowEpochMs + newRem,
                            )
                        } else {
                            t.copy(
                                totalMs = newTotal,
                                remainingMs = newRem,
                                running = false,
                                targetEndEpochMs = 0L,
                            )
                        }
                        memoryStore.upsertNamedTimer(next)
                        if (next.running) onScheduleWatcher?.invoke(next)
                        next
                    }
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "add_time")
                            put("deltaMs", deltaMs)
                            put("timers", buildJsonArray { updated.forEach { add(timerToJson(it, nowEpochMs)) } })
                        },
                        displaySummary = "Updated ${updated.joinToString(", ") { "'${it.label}' -> ${formatDurationReadable(computeRemainingTimerMs(it, nowEpochMs))} left" }}",
                    )
                }

                "cancel", "delete", "remove", "stop" -> {
                    val allTimers = memoryStore.listNamedTimers()
                    if (label?.trim()?.lowercase() in setOf("all", "*")) {
                        onCancelWatcher?.invoke("all")
                        memoryStore.removeNamedTimer("all")
                        return ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("action", "cancel")
                                put("removedCount", allTimers.size)
                            },
                            displaySummary = "Cancelled all timers (${allTimers.size})",
                        )
                    }
                    val targets = findMatchingTimers(allTimers, label, allowAllWhenBlank = false)
                        ?: return failure("Multiple timers found; specify a label or 'all' to cancel.")
                    if (targets.isEmpty()) return failure("No matching timer found to cancel.")

                    targets.forEach { t ->
                        onCancelWatcher?.invoke(t.id)
                        memoryStore.removeNamedTimer(t.id)
                    }
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "cancel")
                            put("removedCount", targets.size)
                            put("removedLabels", buildJsonArray {
                                targets.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.label)) }
                            })
                        },
                        displaySummary = "Cancelled ${targets.joinToString(", ") { "'${it.label}'" }}",
                    )
                }

                "status", "list" -> {
                    val all = memoryStore.listNamedTimers()
                    val filtered = if (label.isNullOrBlank() || label.trim().lowercase() in setOf("all", "*")) {
                        all
                    } else {
                        findMatchingTimers(all, label, allowAllWhenBlank = true).orEmpty()
                    }
                    val summary = if (filtered.isEmpty()) {
                        "No active timers."
                    } else {
                        filtered.joinToString("; ") { t ->
                            val rem = computeRemainingTimerMs(t, nowEpochMs)
                            val state = when {
                                rem <= 0L -> "finished"
                                t.running -> "running"
                                else -> "paused"
                            }
                            "'${t.label}': ${formatDurationReadable(rem)} ($state)"
                        }
                    }
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", normAction)
                            put("count", filtered.size)
                            put("timers", buildJsonArray {
                                filtered.forEach { add(timerToJson(it, nowEpochMs)) }
                            })
                        },
                        displaySummary = summary,
                    )
                }

                else -> return failure(
                    "Unknown timer action '$action'. Use start, pause, resume, add_time, cancel, delete, status, or list."
                )
            }
        }

        internal fun manageVocalShortcutsWithStore(
            memoryStore: AssistantMemoryStore,
            action: String,
            phrase: String? = null,
            actionType: String? = null,
            target: String? = null,
        ): ToolExecutionResult {
            return when (action.trim().lowercase()) {
                "add", "save", "create" -> {
                    val cleanPhrase = phrase?.trim().orEmpty()
                    val cleanTarget = target?.trim().orEmpty()
                    if (cleanPhrase.isEmpty() || cleanTarget.isEmpty()) {
                        return failure("Both 'phrase' and 'target' are required to add a vocal shortcut.")
                    }
                    val item = memoryStore.saveVocalShortcut(
                        phrase = cleanPhrase,
                        actionType = actionType ?: "prompt",
                        target = cleanTarget,
                    )
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "add")
                            put("id", item.id)
                            put("phrase", item.phrase)
                            put("actionType", item.actionType)
                            put("target", item.target)
                        },
                        displaySummary = "Saved vocal shortcut '${item.phrase}' -> [${item.actionType}] ${item.target}",
                    )
                }

                "list" -> {
                    val list = memoryStore.listVocalShortcuts()
                    val summary = if (list.isEmpty()) {
                        "No vocal shortcuts saved."
                    } else {
                        list.joinToString("; ") { "'${it.phrase}' -> ${it.actionType}:${it.target}" }
                    }
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "list")
                            put("count", list.size)
                            put("shortcuts", buildJsonArray {
                                list.forEach { sc ->
                                    add(
                                        buildJsonObject {
                                            put("id", sc.id)
                                            put("phrase", sc.phrase)
                                            put("actionType", sc.actionType)
                                            put("target", sc.target)
                                            put("enabled", sc.enabled)
                                        }
                                    )
                                }
                            })
                        },
                        displaySummary = summary,
                    )
                }

                "delete", "remove" -> {
                    val needle = phrase?.trim()?.takeIf { it.isNotEmpty() }
                        ?: target?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return failure("Specify 'phrase' or shortcut id to delete.")
                    val deleted = memoryStore.deleteVocalShortcut(needle)
                    if (!deleted) {
                        return failure("No vocal shortcut matched '$needle'.")
                    }
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "delete")
                            put("deleted", needle)
                        },
                        displaySummary = "Deleted vocal shortcut '$needle'",
                    )
                }

                "test", "match" -> {
                    val utterance = phrase?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return failure("Specify 'phrase' to test vocal shortcut matching.")
                    val matched = memoryStore.matchVocalShortcut(utterance)
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("action", "test")
                            put("utterance", utterance)
                            put("matched", matched != null)
                            if (matched != null) {
                                put("id", matched.id)
                                put("phrase", matched.phrase)
                                put("actionType", matched.actionType)
                                put("target", matched.target)
                            }
                        },
                        displaySummary = if (matched != null) {
                            "Matched '${matched.phrase}' -> [${matched.actionType}] ${matched.target}"
                        } else {
                            "No vocal shortcut matched '$utterance'"
                        },
                    )
                }

                else -> failure("Unknown vocal shortcut action '$action'. Use add, list, delete, or test.")
            }
        }

        internal fun deviceHelpResponse(query: String): ToolExecutionResult {
            val matches = searchHelpTopics(query, limit = 3)
            if (matches.isEmpty()) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("query", query)
                        put("matchCount", 0)
                        put("availableTopics", buildJsonArray {
                            HELP_TOPICS.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.title)) }
                        })
                    },
                    displaySummary = "No exact help topic matched '$query'. Available topics: ${HELP_TOPICS.joinToString(", ") { it.title }}",
                )
            }

            val top = matches.first().topic
            val summary = buildString {
                append("${top.title}: ${top.summary}\n")
                top.steps.forEachIndexed { idx, step ->
                    append("${idx + 1}. $step")
                    if (idx < top.steps.lastIndex) append("\n")
                }
            }

            return ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    put("query", query)
                    put("matchCount", matches.size)
                    put("topics", buildJsonArray {
                        matches.forEach { m ->
                            add(
                                buildJsonObject {
                                    put("id", m.topic.id)
                                    put("title", m.topic.title)
                                    put("score", m.score)
                                    put("summary", m.topic.summary)
                                    put("steps", buildJsonArray {
                                        m.topic.steps.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                                    })
                                }
                            )
                        }
                    })
                },
                displaySummary = summary,
            )
        }

        private fun syncExpiredTimers(
            memoryStore: AssistantMemoryStore,
            nowEpochMs: Long,
            onCancelWatcher: ((String) -> Unit)?,
        ) {
            memoryStore.listNamedTimers().forEach { t ->
                if (t.running) {
                    val rem = computeRemainingTimerMs(t, nowEpochMs)
                    if (rem <= 0L) {
                        onCancelWatcher?.invoke(t.id)
                        memoryStore.upsertNamedTimer(
                            t.copy(
                                running = false,
                                remainingMs = 0L,
                                targetEndEpochMs = 0L,
                            )
                        )
                    }
                }
            }
        }

        private fun findMatchingTimers(
            timers: List<NamedTimerItem>,
            label: String?,
            allowAllWhenBlank: Boolean,
        ): List<NamedTimerItem>? {
            val clean = label?.trim().orEmpty()
            if (clean.equals("all", ignoreCase = true) || clean == "*") {
                return timers
            }
            if (clean.isEmpty()) {
                return when {
                    allowAllWhenBlank -> timers
                    timers.size <= 1 -> timers
                    else -> null
                }
            }
            val exact = timers.filter {
                it.label.equals(clean, ignoreCase = true) || it.id.equals(clean, ignoreCase = true)
            }
            if (exact.isNotEmpty()) return exact
            return timers.filter { it.label.contains(clean, ignoreCase = true) }
        }

        private fun timerToJson(timer: NamedTimerItem, nowEpochMs: Long): JsonObject {
            val rem = computeRemainingTimerMs(timer, nowEpochMs)
            return buildJsonObject {
                put("id", timer.id)
                put("label", timer.label)
                put("totalMs", timer.totalMs)
                put("remainingMs", rem)
                put("remainingFormatted", formatDurationReadable(rem))
                put("running", timer.running && rem > 0L)
                put("expired", rem <= 0L)
            }
        }

        private fun failure(message: String): ToolExecutionResult = ToolExecutionResult(
            ok = false,
            output = buildJsonObject { put("error", message) },
            displaySummary = message,
            usedBackend = "Native",
        )

        private fun parseBooleanValue(value: String?): Boolean? {
            return when (value?.trim()?.lowercase()) {
                "true", "1", "on", "yes", "enable", "enabled", "lock", "locked" -> true
                "false", "0", "off", "no", "disable", "disabled", "unlock", "unlocked" -> false
                else -> null
            }
        }

        private fun parseFontScale(value: String?): Float? {
            val raw = value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val mapped = when (raw) {
                "small", "xs" -> 0.85f
                "normal", "default", "medium", "100%" -> 1.0f
                "large", "lg" -> 1.15f
                "largest", "xl", "extra_large" -> 1.3f
                else -> raw.removeSuffix("%").let { clean ->
                    val num = clean.toFloatOrNull() ?: return null
                    if (raw.endsWith("%")) num / 100f else num
                }
            }
            return mapped.coerceIn(0.5f, 2.0f)
        }

        private fun Double.roundToLongSafe(): Long = kotlin.math.round(this).toLong()

        private fun calendarDayShortName(day: Int): String = when (day) {
            Calendar.SUNDAY -> "Sun"
            Calendar.MONDAY -> "Mon"
            Calendar.TUESDAY -> "Tue"
            Calendar.WEDNESDAY -> "Wed"
            Calendar.THURSDAY -> "Thu"
            Calendar.FRIDAY -> "Fri"
            Calendar.SATURDAY -> "Sat"
            else -> day.toString()
        }

        private val WEEKDAYS = listOf(
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
        )

        private val WEEKENDS = listOf(
            Calendar.SATURDAY,
            Calendar.SUNDAY,
        )

        private val ALL_DAYS = listOf(
            Calendar.SUNDAY,
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
            Calendar.SATURDAY,
        )

        private val STOP_WORDS = setOf(
            "how", "do", "does", "can", "the", "and", "for", "with", "use", "set", "up", "to", "in", "on", "my"
        )

        private val HELP_TOPICS = listOf(
            HelpTopic(
                id = "shizuku_setup",
                title = "Shizuku Setup",
                keywords = listOf("shizuku", "adb", "privilege", "shell", "root", "system settings"),
                summary = "Grant PhoneAgent elevated ADB-level privileges without root using Shizuku.",
                steps = listOf(
                    "Install and open the Shizuku app on your Android device.",
                    "Start Shizuku via Wireless Debugging (Android 11+) or USB ADB from a computer.",
                    "Open PhoneAgent Settings -> Privilege Preference and choose 'Auto (Shizuku first)' or 'Shizuku only'.",
                    "Tap 'Authorize Shizuku' when prompted and allow PhoneAgent.",
                ),
            ),
            HelpTopic(
                id = "accessibility_service",
                title = "Accessibility Service",
                keywords = listOf("accessibility", "screen", "ui", "tap", "click", "automation"),
                summary = "Enable PhoneAgent Accessibility Service for UI reading, safe screen clicking, and gesture control.",
                steps = listOf(
                    "Open Android Settings -> Accessibility -> Downloaded apps (or Installed services).",
                    "Select PhoneAgent and toggle 'Use PhoneAgent' on.",
                    "If Android restricts the toggle on Android 13+, open App Info for PhoneAgent -> three-dot menu -> 'Allow restricted settings'.",
                ),
            ),
            HelpTopic(
                id = "notification_listener",
                title = "Notification Listener",
                keywords = listOf("notification", "listener", "read notifications", "announce", "reply"),
                summary = "Allow PhoneAgent to read, summarize, and auto-announce incoming notifications.",
                steps = listOf(
                    "Open PhoneAgent Settings -> Permissions or Android Settings -> Notifications -> Notification access.",
                    "Select PhoneAgent and grant Notification Listener access.",
                    "Configure 'Auto-Announce Notifications' in Settings (Off, Headphones & Bluetooth, or Always).",
                ),
            ),
            HelpTopic(
                id = "floating_bubble",
                title = "Floating Bubble",
                keywords = listOf("floating", "bubble", "overlay", "draw over", "assistant button"),
                summary = "Keep a movable PhoneAgent quick-launch bubble on top of other apps.",
                steps = listOf(
                    "Open PhoneAgent Settings -> Enable 'Floating Bubble'.",
                    "Grant 'Display over other apps' (Overlay) permission when prompted.",
                    "Tap the bubble anytime to open voice or text assistance over any app.",
                ),
            ),
            HelpTopic(
                id = "quick_voice_tile",
                title = "Quick Voice Tile",
                keywords = listOf("quick settings", "tile", "quick voice", "shade", "shortcut"),
                summary = "Launch PhoneAgent voice mode directly from the Android Quick Settings shade.",
                steps = listOf(
                    "Swipe down twice from the top of your screen to open Quick Settings.",
                    "Tap the Edit (pencil) icon and drag the 'PhoneAgent Voice' tile into your active tiles.",
                    "Tap the tile anytime to start a hands-free voice session.",
                ),
            ),
            HelpTopic(
                id = "grant_all_permissions",
                title = "Grant All Permissions",
                keywords = listOf("permissions", "grant all", "microphone", "contacts", "location", "write settings"),
                summary = "Review and grant runtime and special permissions so all tools work smoothly.",
                steps = listOf(
                    "Open PhoneAgent Settings -> Permissions.",
                    "Tap 'Grant All Permissions' to walk through Microphone, Contacts, Location, Phone, and Notifications.",
                    "Use the Special Permissions section for Overlay, Write System Settings, and Do Not Disturb Policy Access.",
                ),
            ),
            HelpTopic(
                id = "vocal_shortcuts",
                title = "Vocal Shortcuts",
                keywords = listOf("vocal", "shortcut", "phrase", "custom command", "trigger", "voice"),
                summary = "Map custom spoken phrases to prompts, routines, app launches, or tool calls.",
                steps = listOf(
                    "Say 'Add a vocal shortcut when I say heading out, run Morning Briefing' or use manage_vocal_shortcuts.",
                    "Supported action types are 'prompt', 'routine', 'launch_app', and 'tool'.",
                    "Test or list your saved phrases anytime with 'list vocal shortcuts' or 'test vocal shortcut'.",
                ),
            ),
            HelpTopic(
                id = "named_timers",
                title = "Named Timers",
                keywords = listOf("timer", "timers", "countdown", "pasta", "laundry", "pause", "resume"),
                summary = "Run multiple simultaneous named countdown timers with pause, resume, and add-time support.",
                steps = listOf(
                    "Say 'Start a 10 minute Pasta timer' and 'Start a 45 minute Laundry timer'.",
                    "Pause, resume, or extend a specific timer by label (or use 'all').",
                    "When a timer finishes, PhoneAgent posts a high-priority timer alert notification.",
                ),
            ),
            HelpTopic(
                id = "parked_car",
                title = "Parked Car",
                keywords = listOf("parked", "car", "parking", "location", "find my car"),
                summary = "Save your parked car GPS coordinates and navigate back to it later.",
                steps = listOf(
                    "Say 'Remember where I parked' (optionally add a note like 'Level 3B').",
                    "Ask 'Where did I park?' to view coordinates, address label, and launch Maps directions.",
                ),
            ),
            HelpTopic(
                id = "personal_call_context",
                title = "Personal Context & Call Context",
                keywords = listOf("personal context", "relationships", "mom", "home address", "call context", "caller"),
                summary = "Store your name, home/work addresses, and relationship aliases for natural commands.",
                steps = listOf(
                    "Tell PhoneAgent facts like 'My home address is...' or 'Call my Mom' after saving relationships.",
                    "PhoneAgent resolves aliases like 'Mom', 'Boss', or 'Home' using Personal Context and Call Context.",
                ),
            ),
            HelpTopic(
                id = "excluded_apps",
                title = "Excluded Apps",
                keywords = listOf("excluded", "exclude", "privacy", "block app", "ignore app"),
                summary = "Prevent PhoneAgent from reading notifications or screen context from sensitive apps.",
                steps = listOf(
                    "Open PhoneAgent Settings -> Excluded Apps.",
                    "Add package names (such as banking or password manager apps) to the exclusion list.",
                    "Excluded apps are skipped by notification reading and screen context tools.",
                ),
            ),
            HelpTopic(
                id = "notify_me_web_monitors",
                title = "Notify Me Webpage Monitors",
                keywords = listOf("notify me", "webpage", "monitor", "watch", "website", "price", "change"),
                summary = "Watch any webpage for content or keyword changes and receive alerts.",
                steps = listOf(
                    "Say 'Monitor https://example.com for Restock' to create a Notify Me webpage monitor.",
                    "PhoneAgent hashes page content and checks for keyword matches on schedule or when requested.",
                ),
            ),
            HelpTopic(
                id = "writing_tools",
                title = "Writing Tools",
                keywords = listOf("writing", "rewrite", "proofread", "summarize", "tone", "email"),
                summary = "Rewrite, proofread, change tone, or summarize text on demand.",
                steps = listOf(
                    "Ask PhoneAgent to proofread, make professional/concise/friendly, or summarize any pasted or on-screen text.",
                    "Combine with Accessibility screen reading to polish drafts directly in messaging or email apps.",
                ),
            ),
            HelpTopic(
                id = "reduce_interruptions",
                title = "Reduce Interruptions Focus",
                keywords = listOf("reduce interruptions", "focus", "dnd", "do not disturb", "quiet", "sleep"),
                summary = "Minimize non-urgent notifications and apply Focus profiles (Work, Sleep, Driving, Gaming).",
                steps = listOf(
                    "Enable 'Reduce Interruptions' in PhoneAgent Settings or say 'Turn on Work focus'.",
                    "Grant Do Not Disturb Policy Access in Permissions so PhoneAgent can switch interruption filters.",
                ),
            ),
            HelpTopic(
                id = "safe_screen_ui_clicking",
                title = "Safe Screen UI Clicking",
                keywords = listOf("safe click", "ui clicking", "tap", "security mode", "confirm", "risky"),
                summary = "Control when PhoneAgent asks for confirmation before tapping UI elements or running shell commands.",
                steps = listOf(
                    "Open PhoneAgent Settings -> Security Mode.",
                    "Choose 'Ask on risky' (default), 'Auto (agent decides)', or 'No prompts'.",
                    "Sensitive actions like purchases, deletions, or irreversible taps trigger confirmation in Ask on risky mode.",
                ),
            ),
            HelpTopic(
                id = "live_voice_offline_mode",
                title = "Live Voice Model & Offline Mode",
                keywords = listOf("live voice", "offline", "model", "gemini", "vad", "push to talk", "pause time"),
                summary = "Customize the Live Voice model, hands-free VAD vs Push-to-Talk, pause time, and offline tools.",
                steps = listOf(
                    "Open PhoneAgent Settings -> Voice & Models to select Live Model, Voice Name, and Siri Pause Time.",
                    "Offline tools such as timers, alarms, device help, vocal shortcuts, and local settings continue working without internet.",
                ),
            ),
        )
    }
}
