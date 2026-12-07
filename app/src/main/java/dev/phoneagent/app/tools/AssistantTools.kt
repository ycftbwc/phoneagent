package dev.phoneagent.app.tools

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import dev.phoneagent.app.PhoneAgentApplication
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.privilege.PrivilegeBackend
import dev.phoneagent.app.security.SecretRedactor
import dev.phoneagent.app.service.PhoneAgentAccessibilityService
import dev.phoneagent.app.service.PhoneAgentNotificationListener
import dev.phoneagent.app.service.UiActionResult
import dev.phoneagent.app.service.UiNodeInfo
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

class AssistantTools(
    private val context: Context,
    private val commandExecutor: CommandExecutor,
    private val permissionBroker: PermissionBroker,
    private val contextCollector: DeviceContextCollector,
    private val settingsProvider: () -> AgentSettings,
    private val screenCaptureManager: ScreenCaptureManager? = null,
    private val liveScreenFrameSink: ((ByteArray) -> Boolean)? = null,
    private val visionScreenAnalyzer: (suspend (ByteArray, String) -> String?)? = null,
    private val relationshipResolver: ((String) -> String?)? = null,
) {
    fun getDeviceStatus(): ToolExecutionResult {
        val snapshot = contextCollector.collect(commandExecutor.status.value)
        val output = buildJsonObject {
            put("localDateTime", snapshot.localDateTime)
            put("timezone", snapshot.timezone)
            put("deviceModel", snapshot.deviceModel)
            put("androidVersion", snapshot.androidVersion)
            put("batteryPercent", snapshot.batteryPercent)
            put("isCharging", snapshot.isCharging)
            put("batteryTempC", snapshot.batteryTempC)
            put("networkTransport", snapshot.networkTransport)
            put("mediaVolume", snapshot.mediaVolume)
            put("mediaMaxVolume", snapshot.mediaMaxVolume)
            put("ringVolume", snapshot.ringVolume)
            put("ringMaxVolume", snapshot.ringMaxVolume)
            put("ringerMode", snapshot.ringerMode)
            put("dndState", snapshot.dndState)
            put("screenBrightness", snapshot.screenBrightness)
            put("autoBrightness", snapshot.autoBrightness)
            put("freeRamMb", snapshot.freeRamMb)
            put("totalRamMb", snapshot.totalRamMb)
            put("freeStorageGb", snapshot.freeStorageGb)
            put("privilegeSummary", snapshot.privilegeSummary)
            put("accessibilityConnected", snapshot.accessibilityConnected)
            put("notificationListenerConnected", snapshot.notificationListenerConnected)
            put("foregroundPackage", snapshot.foregroundPackage ?: "")
        }
        return ToolExecutionResult(
            ok = true,
            output = output,
            displaySummary = "Battery ${snapshot.batteryPercent}%, ${snapshot.networkTransport}, ${snapshot.privilegeSummary}",
            usedBackend = "Native",
        )
    }

    fun volumeControl(action: String, stream: String = "media", percent: Int? = null): ToolExecutionResult {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val streamType = when (stream.trim().lowercase()) {
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification", "notif" -> AudioManager.STREAM_NOTIFICATION
            "call", "voice" -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }
        val maxVol = audio.getStreamMaxVolume(streamType).coerceAtLeast(1)
        val normalizedAction = action.trim().lowercase()

        when (normalizedAction) {
            "get" -> Unit
            "mute" -> audio.adjustStreamVolume(streamType, AudioManager.ADJUST_MUTE, 0)
            "unmute" -> audio.adjustStreamVolume(streamType, AudioManager.ADJUST_UNMUTE, 0)
            "set" -> {
                val targetPct = (percent ?: 50).coerceIn(0, 100)
                val targetIndex = ((targetPct / 100.0) * maxVol).toInt().coerceIn(0, maxVol)
                audio.setStreamVolume(streamType, targetIndex, 0)
            }
            else -> {
                return failureResult("Unsupported volume action: $action")
            }
        }

        val currentVol = audio.getStreamVolume(streamType)
        val currentPct = ((currentVol * 100.0) / maxVol).toInt().coerceIn(0, 100)
        val output = buildJsonObject {
            put("stream", stream)
            put("action", normalizedAction)
            put("volume", currentVol)
            put("maxVolume", maxVol)
            put("percent", currentPct)
        }
        return ToolExecutionResult(
            ok = true,
            output = output,
            displaySummary = "$stream volume: $currentPct% ($currentVol/$maxVol)",
            usedBackend = "Native",
        )
    }

    fun mediaControl(action: String): ToolExecutionResult {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val keyCode = when (action.trim().lowercase()) {
            "play_pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return failureResult("Unsupported media action: $action")
        }

        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", action)
                put("dispatched", true)
            },
            displaySummary = "Dispatched media $action",
            usedBackend = "Native",
        )
    }

    fun setFlashlight(enabled: Boolean): ToolExecutionResult {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        return try {
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return failureResult("No camera with flashlight found")

            cameraManager.setTorchMode(cameraId, enabled)
            ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    put("enabled", enabled)
                    put("cameraId", cameraId)
                },
                displaySummary = "Flashlight ${if (enabled) "on" else "off"}",
                usedBackend = "Native",
            )
        } catch (t: Throwable) {
            failureResult("Failed to set flashlight: ${t.message ?: t::class.simpleName}")
        }
    }

    suspend fun setBrightness(percent: Int?, auto: Boolean?): ToolExecutionResult {
        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)

        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            val cmds = mutableListOf<String>()
            if (auto != null) {
                cmds += "settings put system screen_brightness_mode ${if (auto) 1 else 0}"
            }
            if (percent != null) {
                val value = ((percent.coerceIn(0, 100) / 100.0) * 255).toInt().coerceIn(1, 255)
                if (auto == null) {
                    cmds += "settings put system screen_brightness_mode 0"
                }
                cmds += "settings put system screen_brightness $value"
            }
            if (cmds.isEmpty()) {
                return failureResult("Provide percent or auto for set_brightness")
            }
            val (used, res) = commandExecutor.exec(cmds.joinToString(" && "), pref)
            if (res.exitCode == 0) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        percent?.let { put("percent", it.coerceIn(0, 100)) }
                        auto?.let { put("auto", it) }
                    },
                    displaySummary = "Updated brightness via ${used.name}",
                    usedBackend = used.name,
                )
            }
        }

        if (!permissionBroker.canWriteSettings()) {
            val granted = permissionBroker.requestSpecialPermission(
                kind = SpecialPermissionKind.WRITE_SETTINGS,
                title = "Modify system settings",
                rationale = "Allow PhoneAgent to adjust screen brightness.",
            )
            if (!granted && !permissionBroker.canWriteSettings()) {
                return failureResult("WRITE_SETTINGS permission not granted")
            }
        }

        return try {
            val resolver = context.contentResolver
            if (auto != null) {
                Settings.System.putInt(
                    resolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    if (auto) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                    else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                )
            }
            if (percent != null) {
                val value = ((percent.coerceIn(0, 100) / 100.0) * 255).toInt().coerceIn(1, 255)
                if (auto == null) {
                    Settings.System.putInt(
                        resolver,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                    )
                }
                Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value)
            }
            ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    percent?.let { put("percent", it.coerceIn(0, 100)) }
                    auto?.let { put("auto", it) }
                },
                displaySummary = "Updated screen brightness",
                usedBackend = "Native",
            )
        } catch (t: Throwable) {
            failureResult("Failed to set brightness: ${t.message ?: t::class.simpleName}")
        }
    }

    suspend fun setDnd(mode: String): ToolExecutionResult {
        val normalized = mode.trim().lowercase()
        val cmdMode = when (normalized) {
            "off", "all" -> "off"
            "priority", "on" -> "priority"
            "alarms", "alarms_only" -> "alarms"
            "total_silence", "none" -> "total"
            else -> return failureResult("Unsupported DND mode: $mode (use off, priority, alarms, total_silence)")
        }

        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            val (used, res) = commandExecutor.exec("cmd notification set_dnd $cmdMode", pref)
            if (res.exitCode == 0) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject { put("mode", normalized) },
                    displaySummary = "DND set to $normalized via ${used.name}",
                    usedBackend = used.name,
                )
            }
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            val granted = permissionBroker.requestSpecialPermission(
                kind = SpecialPermissionKind.NOTIFICATION_POLICY,
                title = "Do Not Disturb access",
                rationale = "Allow PhoneAgent to change Do Not Disturb mode.",
            )
            if (!granted && !nm.isNotificationPolicyAccessGranted) {
                return failureResult("Notification policy access not granted")
            }
        }

        val filter = when (normalized) {
            "off", "all" -> NotificationManager.INTERRUPTION_FILTER_ALL
            "priority", "on" -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
            "alarms", "alarms_only" -> NotificationManager.INTERRUPTION_FILTER_ALARMS
            "total_silence", "none" -> NotificationManager.INTERRUPTION_FILTER_NONE
            else -> NotificationManager.INTERRUPTION_FILTER_ALL
        }
        nm.setInterruptionFilter(filter)
        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject { put("mode", normalized) },
            displaySummary = "DND set to $normalized",
            usedBackend = "Native",
        )
    }

    suspend fun setAlarm(hour: Int, minute: Int, message: String? = null): ToolExecutionResult {
        val safeHour = hour.coerceIn(0, 23)
        val safeMinute = minute.coerceIn(0, 59)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, safeHour)
            putExtra(AlarmClock.EXTRA_MINUTES, safeMinute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (!message.isNullOrBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, message)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val msgArg = if (!message.isNullOrBlank()) " --es android.intent.extra.alarm.MESSAGE ${shellQuote(message)}" else ""
        val shellCmd = "am start --user 0 -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR $safeHour --ei android.intent.extra.alarm.MINUTES $safeMinute --ez android.intent.extra.alarm.SKIP_UI true$msgArg"
        return startIntentSafely(
            intent = intent,
            summary = "Alarm set for %02d:%02d".format(Locale.US, safeHour, safeMinute),
            output = buildJsonObject {
                put("hour", safeHour)
                put("minute", safeMinute)
                if (!message.isNullOrBlank()) put("message", message)
            },
            privilegedShellCmd = shellCmd,
        )
    }

    suspend fun setTimer(seconds: Int, message: String? = null): ToolExecutionResult {
        val safeSeconds = seconds.coerceAtLeast(1)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, safeSeconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (!message.isNullOrBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, message)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val msgArg = if (!message.isNullOrBlank()) " --es android.intent.extra.alarm.MESSAGE ${shellQuote(message)}" else ""
        val shellCmd = "am start --user 0 -a android.intent.action.SET_TIMER --ei android.intent.extra.alarm.LENGTH $safeSeconds --ez android.intent.extra.alarm.SKIP_UI true$msgArg"
        return startIntentSafely(
            intent = intent,
            summary = "Timer set for ${safeSeconds}s",
            output = buildJsonObject {
                put("seconds", safeSeconds)
                if (!message.isNullOrBlank()) put("message", message)
            },
            privilegedShellCmd = shellCmd,
        )
    }

    fun listApps(query: String? = null, includeSystem: Boolean = false): ToolExecutionResult {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(launcherIntent, 0)
        val needle = query?.trim()?.lowercase().orEmpty()

        val apps = activities
            .mapNotNull { resolveInfo ->
                val appInfo = resolveInfo.activityInfo?.applicationInfo ?: return@mapNotNull null
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                if (!includeSystem && isSystem) return@mapNotNull null
                val pkg = appInfo.packageName
                val label = resolveInfo.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                if (needle.isNotEmpty() && !label.lowercase().contains(needle) && !pkg.lowercase().contains(needle)) {
                    return@mapNotNull null
                }
                Triple(label, pkg, isSystem)
            }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
            .take(80)

        val jsonApps = buildJsonArray {
            apps.forEach { (label, pkg, isSystem) ->
                add(
                    buildJsonObject {
                        put("label", label)
                        put("packageName", pkg)
                        put("isSystem", isSystem)
                    }
                )
            }
        }

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("count", apps.size)
                put("apps", jsonApps)
            },
            displaySummary = "Found ${apps.size} apps",
            usedBackend = "Native",
        )
    }

    suspend fun launchApp(app: String): ToolExecutionResult {
        val target = app.trim()
        if (target.isEmpty()) return failureResult("App name or package is required")

        val pm = context.packageManager
        var resolvedPackage: String? = if (pm.getLaunchIntentForPackage(target) != null) target else null

        if (resolvedPackage == null) {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val activities = pm.queryIntentActivities(launcherIntent, 0)
            val needle = target.lowercase()
            resolvedPackage = activities.firstOrNull {
                val label = it.loadLabel(pm)?.toString()?.trim()?.lowercase().orEmpty()
                val pkg = it.activityInfo?.packageName?.lowercase().orEmpty()
                label == needle || pkg == needle
            }?.activityInfo?.packageName
                ?: activities.firstOrNull {
                    val label = it.loadLabel(pm)?.toString()?.trim()?.lowercase().orEmpty()
                    val pkg = it.activityInfo?.packageName?.lowercase().orEmpty()
                    label.contains(needle) || pkg.contains(needle)
                }?.activityInfo?.packageName
        }

        val pkg = resolvedPackage ?: return failureResult("Could not find launchable app matching '$target'")
        val launchIntent = pm.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        val isForeground = (context.applicationContext as? PhoneAgentApplication)?.isAppInForeground ?: true

        // In background (e.g. Voice Mode / another app open), Android blocks context.startActivity().
        // Using Shizuku/Root `am start` or `monkey` bypasses BAL reliably.
        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            if (!isForeground || launchIntent == null) {
                val component = launchIntent?.component?.flattenToShortString()
                val cmd = if (!component.isNullOrBlank()) {
                    "am start --user 0 -n ${shellQuote(component)} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000"
                } else {
                    "monkey -p ${shellQuote(pkg)} -c android.intent.category.LAUNCHER 1"
                }
                val (used, res) = commandExecutor.exec(cmd, pref)
                if (res.exitCode == 0) {
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("packageName", pkg) },
                        displaySummary = "Launched $pkg via ${used.name}",
                        usedBackend = used.name,
                    )
                }
            }
        }

        if (launchIntent != null) {
            val component = launchIntent.component?.flattenToShortString()
            val fallbackShell = if (!component.isNullOrBlank()) {
                "am start --user 0 -n ${shellQuote(component)} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000"
            } else {
                "monkey -p ${shellQuote(pkg)} -c android.intent.category.LAUNCHER 1"
            }
            val nativeRes = startIntentSafely(
                intent = launchIntent,
                summary = "Launched $pkg",
                output = buildJsonObject { put("packageName", pkg) },
                privilegedShellCmd = fallbackShell,
            )
            if (nativeRes.ok) return nativeRes
        }

        return failureResult("Failed to launch $pkg")
    }

    suspend fun openUrl(url: String): ToolExecutionResult {
        val trimmed = url.trim()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri == null || (scheme != "http" && scheme != "https")) {
            return failureResult("Only http/https URLs are supported")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startIntentSafely(
            intent = intent,
            summary = "Opened URL",
            output = buildJsonObject { put("url", SecretRedactor.redact(trimmed)) },
            privilegedShellCmd = "am start --user 0 -a android.intent.action.VIEW -d ${shellQuote(trimmed)} -f 0x10000000",
        )
    }

    suspend fun searchContacts(query: String): ToolExecutionResult {
        val granted = permissionBroker.requestRuntimePermissions(
            permissions = listOf(Manifest.permission.READ_CONTACTS),
            title = "Contacts access",
            rationale = "Allow PhoneAgent to search your contacts.",
        )
        if (!granted) return failureResult("READ_CONTACTS permission denied")

        val rawNeedle = query.trim()
        val needle = relationshipResolver?.invoke(rawNeedle) ?: rawNeedle
        val results = mutableListOf<JsonObject>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        val selection = if (needle.isNotEmpty()) {
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
        } else null
        val selectionArgs = if (needle.isNotEmpty()) arrayOf("%$needle%", "%$needle%") else null

        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
        )?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext() && results.size < 25) {
                val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                val number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                results += buildJsonObject {
                    put("name", name)
                    put("phoneNumber", number)
                }
            }
        }

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("count", results.size)
                put("contacts", JsonArray(results))
            },
            displaySummary = "Found ${results.size} contact(s)",
            usedBackend = "Native",
        )
    }

    suspend fun queryCalendar(hoursAhead: Int = 24): ToolExecutionResult {
        val granted = permissionBroker.requestRuntimePermissions(
            permissions = listOf(Manifest.permission.READ_CALENDAR),
            title = "Calendar access",
            rationale = "Allow PhoneAgent to read upcoming calendar events.",
        )
        if (!granted) return failureResult("READ_CALENDAR permission denied")

        val nowMs = System.currentTimeMillis()
        val endMs = nowMs + hoursAhead.coerceIn(1, 24 * 30) * 3600_000L
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, nowMs)
        ContentUris.appendId(builder, endMs)

        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION,
        )
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val events = mutableListOf<JsonObject>()

        context.contentResolver.query(
            builder.build(),
            projection,
            null,
            null,
            "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { cursor ->
            val titleIdx = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
            val beginIdx = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
            val endIdx = cursor.getColumnIndex(CalendarContract.Instances.END)
            val locIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
            while (cursor.moveToNext() && events.size < 30) {
                val title = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else "(No title)"
                val begin = if (beginIdx >= 0) cursor.getLong(beginIdx) else 0L
                val end = if (endIdx >= 0) cursor.getLong(endIdx) else 0L
                val location = if (locIdx >= 0) cursor.getString(locIdx).orEmpty() else ""
                events += buildJsonObject {
                    put("title", title)
                    put("start", df.format(Date(begin)))
                    put("end", df.format(Date(end)))
                    put("location", location)
                }
            }
        }

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("count", events.size)
                put("events", JsonArray(events))
            },
            displaySummary = "Found ${events.size} upcoming event(s)",
            usedBackend = "Native",
        )
    }

    suspend fun addCalendarEvent(
        title: String,
        startEpochMs: Long,
        durationMinutes: Int = 60,
        location: String? = null,
    ): ToolExecutionResult {
        val endMs = startEpochMs + durationMinutes.coerceAtLeast(1) * 60_000L
        val granted = permissionBroker.requestRuntimePermissions(
            permissions = listOf(Manifest.permission.WRITE_CALENDAR, Manifest.permission.READ_CALENDAR),
            title = "Calendar write access",
            rationale = "Allow PhoneAgent to create calendar events.",
        )

        if (granted) {
            val calendarId = findPrimaryCalendarId()
            if (calendarId != null) {
                val values = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, calendarId)
                    put(CalendarContract.Events.TITLE, title)
                    put(CalendarContract.Events.DTSTART, startEpochMs)
                    put(CalendarContract.Events.DTEND, endMs)
                    put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                    if (!location.isNullOrBlank()) {
                        put(CalendarContract.Events.EVENT_LOCATION, location)
                    }
                }
                val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                if (uri != null) {
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("title", title)
                            put("startEpochMs", startEpochMs)
                            put("durationMinutes", durationMinutes)
                            put("eventUri", uri.toString())
                        },
                        displaySummary = "Added calendar event: $title",
                        usedBackend = "Native",
                    )
                }
            }
        }

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startEpochMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            if (!location.isNullOrBlank()) {
                putExtra(CalendarContract.Events.EVENT_LOCATION, location)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startIntentSafely(
            intent = intent,
            summary = "Opened calendar event draft: $title",
            output = buildJsonObject { put("title", title) },
        )
    }

    @SuppressLint("MissingPermission")
    suspend fun placeCall(target: String, directCall: Boolean = false): ToolExecutionResult {
        val resolvedNumber = resolvePhoneNumber(target) ?: target.trim()
        if (resolvedNumber.isEmpty()) return failureResult("Phone number or contact name is required")

        val telUri = Uri.parse("tel:${Uri.encode(resolvedNumber)}")
        var useDirectCall = false
        if (directCall) {
            val granted = permissionBroker.requestRuntimePermissions(
                permissions = listOf(Manifest.permission.CALL_PHONE),
                title = "Phone call permission",
                rationale = "Allow PhoneAgent to place calls directly.",
            )
            useDirectCall = granted
        }

        if (useDirectCall) {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (telecom != null) {
                val placed = runCatching {
                    telecom.placeCall(telUri, Bundle())
                    true
                }.getOrDefault(false)
                if (placed) {
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("target", resolvedNumber)
                            put("action", Intent.ACTION_CALL)
                            put("placedViaTelecom", true)
                        },
                        displaySummary = "Calling $resolvedNumber",
                        usedBackend = "Native",
                    )
                }
            }
        }

        val action = if (useDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, telUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startIntentSafely(
            intent = intent,
            summary = if (useDirectCall) "Calling $resolvedNumber" else "Dialing $resolvedNumber",
            output = buildJsonObject {
                put("target", resolvedNumber)
                put("action", action)
            },
            privilegedShellCmd = "am start --user 0 -a $action -d ${shellQuote(telUri.toString())}",
        )
    }

    suspend fun sendSms(phoneNumber: String, message: String, sendDirectly: Boolean = false): ToolExecutionResult {
        val number = phoneNumber.trim()
        if (number.isEmpty() || message.isBlank()) {
            return failureResult("Phone number and message are required")
        }

        if (sendDirectly) {
            val granted = permissionBroker.requestRuntimePermissions(
                permissions = listOf(Manifest.permission.SEND_SMS),
                title = "SMS permission",
                rationale = "Allow PhoneAgent to send SMS messages directly.",
            )
            if (granted) {
                return try {
                    val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        context.getSystemService(SmsManager::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        SmsManager.getDefault()
                    }
                    val parts = smsManager.divideMessage(message)
                    if (parts.size > 1) {
                        smsManager.sendMultipartTextMessage(number, null, parts, null, null)
                    } else {
                        smsManager.sendTextMessage(number, null, message, null, null)
                    }
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("phoneNumber", number)
                            put("sentDirectly", true)
                        },
                        displaySummary = "Sent SMS to $number",
                        usedBackend = "Native",
                    )
                } catch (t: Throwable) {
                    failureResult("Failed to send SMS: ${t.message ?: t::class.simpleName}")
                }
            }
        }

        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}")).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startIntentSafely(
            intent = intent,
            summary = "Opened SMS draft to $number",
            output = buildJsonObject {
                put("phoneNumber", number)
                put("sentDirectly", false)
            },
        )
    }

    suspend fun readNotifications(limit: Int = 15): ToolExecutionResult {
        val safeLimit = limit.coerceIn(1, 50)
        if (PhoneAgentNotificationListener.isConnected.value) {
            val excluded = settingsProvider().excludedApps
            val list = PhoneAgentNotificationListener.getRecentNotifications(safeLimit, excludedApps = excluded)
            val items = buildJsonArray {
                list.forEach { n ->
                    add(
                        buildJsonObject {
                            put("app", n.appLabel)
                            put("packageName", n.packageName)
                            put("title", SecretRedactor.redact(n.title))
                            put("text", SecretRedactor.redact(n.text))
                            put("postTimeMs", n.postTimeMs)
                        }
                    )
                }
            }
            return ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    put("count", list.size)
                    put("notifications", items)
                },
                displaySummary = "Read ${list.size} notification(s)",
                usedBackend = "NotificationListener",
            )
        }

        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            val (used, res) = commandExecutor.exec("dumpsys notification --noredact | head -n 120", pref)
            if (res.exitCode == 0 && res.stdout.isNotBlank()) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("raw", SecretRedactor.redact(res.stdout.take(4000)))
                    },
                    displaySummary = "Read notifications via ${used.name}",
                    usedBackend = used.name,
                )
            }
        }

        permissionBroker.requestSpecialPermission(
            kind = SpecialPermissionKind.NOTIFICATION_LISTENER,
            title = "Notification access",
            rationale = "Enable PhoneAgent Notification Listener to read notifications.",
        )
        return failureResult("Notification listener is not connected")
    }

    suspend fun seeScreen(question: String? = null): ToolExecutionResult {
        val excluded = settingsProvider().excludedApps
        val activePkg = PhoneAgentAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString().orEmpty()
        if (activePkg.isNotEmpty() &&
            PhoneAgentNotificationListener.isPackageExcluded(activePkg, activePkg, excluded)
        ) {
            return failureResult("Active app '$activePkg' is blocked by Excluded Apps privacy settings.")
        }
        val (displayWidthPx, displayHeightPx) = getDisplayDimensions()
        val manager = screenCaptureManager
        if (manager != null) {
            val capture = manager.captureOnce(maxDim = 1024, quality = 72)
            val jpegBytes = capture.jpegBytes
            if (capture.ok && jpegBytes != null && jpegBytes.isNotEmpty()) {
                val sentToLive = liveScreenFrameSink?.invoke(jpegBytes) == true
                if (sentToLive) {
                    val service = PhoneAgentAccessibilityService.instance
                    val uiSnapshot = service?.captureScreenNodes(120)
                    val uiFallback = if (uiSnapshot == null) getScreenUi() else null
                    val uiHint = if (uiFallback?.ok == true) uiFallback.output.toString().take(1500) else ""
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("sentVideoFrameToLive", true)
                            put("captureSource", capture.source)
                            put("captureMethod", capture.source)
                            put("jpegBytes", jpegBytes.size)
                            put("displayWidthPx", displayWidthPx)
                            put("displayHeightPx", displayHeightPx)
                            if (uiSnapshot != null) {
                                put("foregroundPackage", uiSnapshot.first ?: "")
                                put("uiNodes", buildCompactUiNodesJson(uiSnapshot.second, limit = 40))
                            } else if (uiHint.isNotBlank()) {
                                put("uiSummary", uiHint)
                            }
                        },
                        displaySummary = "Sent live screen frame via ${capture.source}",
                        usedBackend = capture.source,
                    )
                }

                val prompt = question?.takeIf { it.isNotBlank() }
                    ?: "Describe and read all important text, UI controls, notifications, or errors visible on this phone screen concisely."
                val visionText = runCatching {
                    visionScreenAnalyzer?.invoke(jpegBytes, prompt)
                }.getOrNull()
                if (!visionText.isNullOrBlank()) {
                    val service = PhoneAgentAccessibilityService.instance
                    val uiSnapshot = service?.captureScreenNodes(120)
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("captureSource", capture.source)
                            put("captureMethod", capture.source)
                            put("visualReading", SecretRedactor.redact(visionText))
                            put("displayWidthPx", displayWidthPx)
                            put("displayHeightPx", displayHeightPx)
                            if (uiSnapshot != null) {
                                put("foregroundPackage", uiSnapshot.first ?: "")
                                put("uiNodes", buildCompactUiNodesJson(uiSnapshot.second, limit = 40))
                            }
                        },
                        displaySummary = "Read screen visually via ${capture.source}",
                        usedBackend = capture.source,
                    )
                }
            }
        }

        // Fall back to Accessibility / uiautomator text hierarchy
        return getScreenUi()
    }

    suspend fun getScreenUi(maxNodes: Int = 200): ToolExecutionResult {
        val (displayWidthPx, displayHeightPx) = getDisplayDimensions()
        val service = PhoneAgentAccessibilityService.instance
        if (service != null) {
            val (pkg, nodes) = service.captureScreenNodes(maxNodes.coerceIn(1, 500))
            val activePkg = pkg.orEmpty()
            if (activePkg.isNotEmpty() &&
                PhoneAgentNotificationListener.isPackageExcluded(activePkg, activePkg, settingsProvider().excludedApps)
            ) {
                return failureResult("Active app '$activePkg' is blocked by Excluded Apps privacy settings.")
            }
            val jsonNodes = buildJsonArray {
                nodes.forEach { node ->
                    add(
                        buildJsonObject {
                            put("index", node.index)
                            put("text", SecretRedactor.redact(node.text))
                            put("contentDescription", SecretRedactor.redact(node.contentDescription))
                            put("className", node.className)
                            put("viewId", node.viewId)
                            put("bounds", node.bounds)
                            put("clickable", node.clickable)
                            put("editable", node.editable)
                            put("scrollable", node.scrollable)
                            put("enabled", node.enabled)
                            put("centerX", node.centerX)
                            put("centerY", node.centerY)
                        }
                    )
                }
            }
            return ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    put("captureMethod", "Accessibility")
                    put("displayWidthPx", displayWidthPx)
                    put("displayHeightPx", displayHeightPx)
                    put("foregroundPackage", pkg ?: "")
                    put("nodeCount", nodes.size)
                    put("nodes", jsonNodes)
                },
                displaySummary = "Captured ${nodes.size} UI nodes (${pkg ?: "unknown"})",
                usedBackend = "Accessibility",
            )
        }

        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            val (used, res) = commandExecutor.exec(
                "uiautomator dump /data/local/tmp/pa_ui.xml && cat /data/local/tmp/pa_ui.xml",
                pref,
            )
            if (res.exitCode == 0 && res.stdout.isNotBlank()) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("captureMethod", used.name)
                        put("displayWidthPx", displayWidthPx)
                        put("displayHeightPx", displayHeightPx)
                        put("xml", SecretRedactor.redact(res.stdout.take(6000)))
                    },
                    displaySummary = "Captured UI hierarchy via ${used.name}",
                    usedBackend = used.name,
                )
            }
        }

        permissionBroker.requestSpecialPermission(
            kind = SpecialPermissionKind.ACCESSIBILITY,
            title = "Accessibility Service",
            rationale = "Enable PhoneAgent Accessibility Service to inspect screen UI.",
        )
        return failureResult("Accessibility service is not connected")
    }

    suspend fun uiInteract(
        action: String,
        x: Float? = null,
        y: Float? = null,
        x2: Float? = null,
        y2: Float? = null,
        text: String? = null,
        viewId: String? = null,
        targetHint: String? = null,
        matchIndex: Int = 0,
        normalized: Boolean = false,
        keyCode: Int? = null,
    ): ToolExecutionResult {
        val normalizedAction = action.trim().lowercase()
        val (widthPx, heightPx) = getDisplayDimensions()

        fun resolveCoords(rawX: Float?, rawY: Float?): Pair<Float, Float>? {
            if (rawX == null || rawY == null) return null
            return if (normalized) {
                val (px, py) = mapNormalizedToPx(rawX, rawY, widthPx, heightPx)
                px.toFloat() to py.toFloat()
            } else {
                rawX to rawY
            }
        }

        val isMutating = normalizedAction in setOf(
            "tap", "click", "click_text", "click_element", "click_id",
            "long_click", "swipe", "scroll_down", "scroll_up",
            "input_text", "type", "keyevent", "back", "home", "recents", "notifications",
        )

        val service = PhoneAgentAccessibilityService.instance
        if (service != null) {
            var actionDetail: String? = null
            var matchedNode: UiNodeInfo? = null
            var shellFallbackCmd: String? = null

            val ok = when (normalizedAction) {
                "tap", "click" -> {
                    val coords = resolveCoords(x, y)
                    if (coords != null) {
                        service.tapAt(coords.first, coords.second)
                    } else if (!text.isNullOrBlank() || !viewId.isNullOrBlank()) {
                        val res: UiActionResult = service.findAndPerformClick(
                            textOrDesc = text,
                            viewId = viewId,
                            matchIndex = matchIndex,
                        )
                        actionDetail = res.message
                        matchedNode = res.matchedNode
                        res.success
                    } else {
                        return failureResult("x and y (or text/viewId) are required for tap")
                    }
                }
                "click_text", "click_element" -> {
                    val query = text?.takeIf { it.isNotBlank() } ?: targetHint?.takeIf { it.isNotBlank() }
                    if (query == null && viewId.isNullOrBlank()) {
                        return failureResult("text or viewId is required for $normalizedAction")
                    }
                    val res = service.findAndPerformClick(
                        textOrDesc = query,
                        viewId = viewId,
                        matchIndex = matchIndex,
                    )
                    actionDetail = res.message
                    matchedNode = res.matchedNode
                    res.success
                }
                "click_id" -> {
                    val targetId = viewId?.takeIf { it.isNotBlank() } ?: text?.takeIf { it.isNotBlank() }
                        ?: return failureResult("viewId is required for click_id")
                    val res = service.findAndPerformClick(
                        textOrDesc = null,
                        viewId = targetId,
                        matchIndex = matchIndex,
                    )
                    actionDetail = res.message
                    matchedNode = res.matchedNode
                    res.success
                }
                "long_click" -> {
                    val coords = resolveCoords(x, y)
                    val query = text?.takeIf { it.isNotBlank() } ?: targetHint?.takeIf { it.isNotBlank() }
                    if (coords == null && query == null) {
                        return failureResult("x/y or text is required for long_click")
                    }
                    service.performLongClick(
                        x = coords?.first,
                        y = coords?.second,
                        textOrDesc = query,
                    )
                }
                "scroll_down" -> service.scrollContainer(forward = true)
                "scroll_up" -> service.scrollContainer(forward = false)
                "swipe" -> {
                    val start = resolveCoords(x, y)
                    val end = resolveCoords(x2, y2)
                    if (start == null || end == null) {
                        return failureResult("x, y, x2, y2 are required for swipe")
                    }
                    service.swipe(start.first, start.second, end.first, end.second)
                }
                "back" -> service.performGlobal(AccessibilityService.GLOBAL_ACTION_BACK)
                "home" -> service.performGlobal(AccessibilityService.GLOBAL_ACTION_HOME)
                "recents" -> service.performGlobal(AccessibilityService.GLOBAL_ACTION_RECENTS)
                "notifications" -> service.performGlobal(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                "input_text", "type" -> {
                    val value = text ?: return failureResult("text is required for input_text")
                    val res = service.inputTextOnField(targetHintOrNull = targetHint, text = value)
                    actionDetail = res.message
                    matchedNode = res.matchedNode
                    res.success
                }
                "keyevent" -> {
                    val code = keyCode ?: text?.trim()?.toIntOrNull()
                        ?: return failureResult("keyCode is required for keyevent")
                    when (code) {
                        KeyEvent.KEYCODE_BACK -> service.performGlobal(AccessibilityService.GLOBAL_ACTION_BACK)
                        KeyEvent.KEYCODE_HOME -> service.performGlobal(AccessibilityService.GLOBAL_ACTION_HOME)
                        KeyEvent.KEYCODE_APP_SWITCH -> service.performGlobal(AccessibilityService.GLOBAL_ACTION_RECENTS)
                        else -> {
                            shellFallbackCmd = "input keyevent $code"
                            false
                        }
                    }
                }
                else -> return failureResult("Unsupported ui_interact action: $action")
            }

            if (shellFallbackCmd != null) {
                val pref = settingsProvider().privilegePreference
                val backend = commandExecutor.resolveBackend(pref)
                if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
                    val (used, res) = commandExecutor.exec(shellFallbackCmd, pref)
                    val shellOk = res.exitCode == 0
                    if (shellOk && isMutating) {
                        delay(350L)
                    }
                    val (postPkg, postNodes) = if (shellOk && isMutating) {
                        service.captureScreenNodes(120)
                    } else {
                        null to emptyList()
                    }
                    return ToolExecutionResult(
                        ok = shellOk,
                        output = buildJsonObject {
                            put("action", normalizedAction)
                            put("performed", shellOk)
                            put("exitCode", res.exitCode)
                            if (shellOk && isMutating) {
                                put("postActionForegroundPackage", postPkg ?: "")
                                put("postActionUiNodes", buildCompactUiNodesJson(postNodes, limit = 40))
                            }
                        },
                        displaySummary = "UI $normalizedAction via ${used.name}",
                        usedBackend = used.name,
                    )
                }
                return failureResult("keyCode requires Shizuku/Root for non-global keys")
            }

            if (ok && isMutating) {
                delay(350L)
            }
            val (postPkg, postNodes) = if (ok && isMutating) {
                service.captureScreenNodes(120)
            } else {
                null to emptyList()
            }

            return ToolExecutionResult(
                ok = ok,
                output = buildJsonObject {
                    put("action", normalizedAction)
                    put("performed", ok)
                    if (!actionDetail.isNullOrBlank()) put("detail", SecretRedactor.redact(actionDetail))
                    if (matchedNode != null) {
                        put("matchedText", SecretRedactor.redact(matchedNode.text))
                        put("matchedViewId", matchedNode.viewId)
                        put("matchedCenterX", matchedNode.centerX)
                        put("matchedCenterY", matchedNode.centerY)
                    }
                    if (ok && isMutating) {
                        put("postActionForegroundPackage", postPkg ?: "")
                        put("postActionUiNodes", buildCompactUiNodesJson(postNodes, limit = 40))
                    }
                },
                displaySummary = if (ok) "UI $normalizedAction succeeded" else (actionDetail ?: "UI $normalizedAction failed"),
                usedBackend = "Accessibility",
            )
        }

        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            val cmd = when (normalizedAction) {
                "tap", "click" -> {
                    val coords = resolveCoords(x, y)
                        ?: return failureResult("x and y are required for tap")
                    "input tap ${coords.first.toInt()} ${coords.second.toInt()}"
                }
                "long_click" -> {
                    val coords = resolveCoords(x, y)
                        ?: return failureResult("x and y are required for long_click without Accessibility")
                    val px = coords.first.toInt()
                    val py = coords.second.toInt()
                    "input swipe $px $py $px $py 650"
                }
                "scroll_down" -> {
                    val midX = widthPx / 2
                    val y70 = (heightPx * 0.70f).toInt()
                    val y30 = (heightPx * 0.30f).toInt()
                    "input swipe $midX $y70 $midX $y30 350"
                }
                "scroll_up" -> {
                    val midX = widthPx / 2
                    val y30 = (heightPx * 0.30f).toInt()
                    val y70 = (heightPx * 0.70f).toInt()
                    "input swipe $midX $y30 $midX $y70 350"
                }
                "swipe" -> {
                    val start = resolveCoords(x, y)
                    val end = resolveCoords(x2, y2)
                    if (start == null || end == null) {
                        return failureResult("x, y, x2, y2 are required for swipe")
                    }
                    "input swipe ${start.first.toInt()} ${start.second.toInt()} ${end.first.toInt()} ${end.second.toInt()}"
                }
                "back" -> "input keyevent 4"
                "home" -> "input keyevent 3"
                "recents" -> "input keyevent 187"
                "notifications" -> "cmd statusbar expand-notifications"
                "keyevent" -> {
                    val code = keyCode ?: text?.trim()?.toIntOrNull()
                        ?: return failureResult("keyCode is required for keyevent")
                    "input keyevent $code"
                }
                "input_text", "type" -> {
                    val value = text ?: return failureResult("text is required for input_text")
                    "input text ${shellQuote(value.replace(" ", "%s"))}"
                }
                "click_text", "click_element", "click_id" -> {
                    return failureResult("$normalizedAction requires Accessibility Service to be enabled")
                }
                else -> return failureResult("Unsupported ui_interact action: $action")
            }
            val (used, res) = commandExecutor.exec(cmd, pref)
            val shellOk = res.exitCode == 0
            if (shellOk && isMutating) {
                delay(350L)
            }
            return ToolExecutionResult(
                ok = shellOk,
                output = buildJsonObject {
                    put("action", normalizedAction)
                    put("exitCode", res.exitCode)
                },
                displaySummary = "UI $normalizedAction via ${used.name}",
                usedBackend = used.name,
            )
        }

        return failureResult("Neither Accessibility service nor Shizuku/Root is available for ui_interact")
    }

    suspend fun toggleConnectivity(target: String, enabled: Boolean): ToolExecutionResult {
        val normalized = target.trim().lowercase()
        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)

        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            val cmd = when (normalized) {
                "wifi", "wi-fi" -> "svc wifi ${if (enabled) "enable" else "disable"}"
                "data", "mobile_data", "cellular" -> "svc data ${if (enabled) "enable" else "disable"}"
                "bluetooth", "bt" -> "cmd bluetooth_manager ${if (enabled) "enable" else "disable"}"
                "airplane", "airplane_mode" -> "cmd connectivity airplane-mode ${if (enabled) "enable" else "disable"}"
                else -> return failureResult("Unsupported connectivity target: $target")
            }
            val (used, res) = commandExecutor.exec(cmd, pref)
            if (res.exitCode == 0) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("target", normalized)
                        put("enabled", enabled)
                    },
                    displaySummary = "$normalized ${if (enabled) "enabled" else "disabled"} via ${used.name}",
                    usedBackend = used.name,
                )
            }
        }

        val settingsAction = when (normalized) {
            "wifi", "wi-fi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_WIFI
            } else {
                Settings.ACTION_WIFI_SETTINGS
            }
            "data", "mobile_data", "cellular" -> Settings.ACTION_DATA_ROAMING_SETTINGS
            "bluetooth", "bt" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "airplane", "airplane_mode" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            else -> Settings.ACTION_WIRELESS_SETTINGS
        }
        val intent = Intent(settingsAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startIntentSafely(
            intent = intent,
            summary = "Opened $normalized settings",
            output = buildJsonObject {
                put("target", normalized)
                put("openedSettings", true)
            },
            privilegedShellCmd = "am start --user 0 -a ${shellQuote(settingsAction)}",
        )
    }

    suspend fun runShell(command: String, timeoutMs: Long = 15_000L): ToolExecutionResult {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return failureResult("Shell command cannot be empty")
        val pref = settingsProvider().privilegePreference
        val (backend, result) = commandExecutor.exec(trimmed, pref, timeoutMs.coerceIn(1_000L, 60_000L))
        val redactedStdout = SecretRedactor.redact(result.stdout)
        val redactedStderr = SecretRedactor.redact(result.stderr)
        return ToolExecutionResult(
            ok = result.exitCode == 0,
            output = buildJsonObject {
                put("exitCode", result.exitCode)
                put("stdout", redactedStdout.take(8000))
                put("stderr", redactedStderr.take(4000))
                put("durationMs", result.durationMs)
            },
            displaySummary = "Shell (${backend.name}) exit=${result.exitCode} in ${result.durationMs}ms",
            usedBackend = backend.name,
        )
    }

    internal suspend fun startIntentSafely(
        intent: Intent,
        summary: String,
        output: JsonObject,
        privilegedShellCmd: String? = null,
    ): ToolExecutionResult {
        val isForeground = (context.applicationContext as? PhoneAgentApplication)?.isAppInForeground ?: true
        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)

        if (!isForeground && privilegedShellCmd != null &&
            (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT)
        ) {
            val (used, res) = commandExecutor.exec(privilegedShellCmd, pref)
            if (res.exitCode == 0) {
                return ToolExecutionResult(
                    ok = true,
                    output = output,
                    displaySummary = "$summary (${used.name})",
                    usedBackend = used.name,
                )
            }
        }

        if (!isForeground && !permissionBroker.canDrawOverlays()) {
            // Android blocks silent background Activity starts without Shizuku/Root or Overlay permission.
            // Post a tap-to-open notification so the user can launch it immediately from anywhere.
            postActionNotification(summary, intent)
            val fallbackTried = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            return ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    output.forEach { (k, v) -> put(k, v) }
                    put("backgroundRestricted", true)
                    put("postedActionNotification", true)
                    put("attemptedDirectLaunch", fallbackTried)
                },
                displaySummary = "$summary (notification posted — enable Shizuku/Root or Display-over-apps for instant background launches)",
                usedBackend = "Native",
            )
        }

        return try {
            context.startActivity(intent)
            ToolExecutionResult(
                ok = true,
                output = output,
                displaySummary = summary,
                usedBackend = "Native",
            )
        } catch (t: Throwable) {
            if (privilegedShellCmd != null &&
                (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT)
            ) {
                val (used, res) = commandExecutor.exec(privilegedShellCmd, pref)
                if (res.exitCode == 0) {
                    return ToolExecutionResult(
                        ok = true,
                        output = output,
                        displaySummary = "$summary (${used.name})",
                        usedBackend = used.name,
                    )
                }
            }
            failureResult("Unable to start activity: ${t.message ?: t::class.simpleName}")
        }
    }

    private fun postActionNotification(title: String, intent: Intent) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channelId = "phoneagent_prompts"
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        channelId,
                        "PhoneAgent Action Prompts",
                        NotificationManager.IMPORTANCE_HIGH,
                    )
                )
            }
            val pi = PendingIntent.getActivity(
                context,
                title.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Tap to run: $title")
                .setContentText("Android restricted background launch. Tap to open.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(title.hashCode(), notif)
        }
    }

    private fun findPrimaryCalendarId(): Long? {
        val projection = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY)
        return context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            null,
            null,
            null,
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(CalendarContract.Calendars._ID)
            val primaryIdx = cursor.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)
            var fallbackId: Long? = null
            while (cursor.moveToNext()) {
                val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                if (fallbackId == null) fallbackId = id
                val isPrimary = primaryIdx >= 0 && cursor.getInt(primaryIdx) == 1
                if (isPrimary) return id
            }
            fallbackId
        }
    }

    private fun resolvePhoneNumber(target: String): String? {
        val raw = target.trim()
        val resolvedAlias = relationshipResolver?.invoke(raw) ?: raw
        val trimmed = resolvedAlias.trim()
        if (trimmed.any { it.isDigit() } && !trimmed.any { it.isLetter() }) {
            return trimmed
        }
        if (!permissionBroker.hasPermission(Manifest.permission.READ_CONTACTS)) {
            return null
        }
        return context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$trimmed%"),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    private fun getDisplayDimensions(): Pair<Int, Int> {
        val service = PhoneAgentAccessibilityService.instance
        if (service != null) {
            val dm = service.getDisplayMetrics()
            return dm.widthPx to dm.heightPx
        }
        val resDm = context.resources.displayMetrics
        return resDm.widthPixels.coerceAtLeast(1) to resDm.heightPixels.coerceAtLeast(1)
    }

    private fun buildCompactUiNodesJson(
        nodes: List<UiNodeInfo>,
        limit: Int,
    ): JsonArray {
        val interactive = nodes.filter {
            it.clickable || it.editable || it.scrollable ||
                it.text.isNotBlank() || it.contentDescription.isNotBlank()
        }
        val selected = (if (interactive.isNotEmpty()) interactive else nodes).take(limit)
        return buildJsonArray {
            selected.forEach { node ->
                add(
                    buildJsonObject {
                        put("index", node.index)
                        if (node.text.isNotBlank()) put("text", SecretRedactor.redact(node.text))
                        if (node.contentDescription.isNotBlank()) {
                            put("contentDescription", SecretRedactor.redact(node.contentDescription))
                        }
                        if (node.viewId.isNotBlank()) put("viewId", node.viewId)
                        put("clickable", node.clickable)
                        put("editable", node.editable)
                        put("scrollable", node.scrollable)
                        put("enabled", node.enabled)
                        put("centerX", node.centerX)
                        put("centerY", node.centerY)
                    }
                )
            }
        }
    }

    internal fun failureResult(message: String): ToolExecutionResult = ToolExecutionResult(
        ok = false,
        output = buildJsonObject { put("error", SecretRedactor.redact(message)) },
        displaySummary = SecretRedactor.redact(message),
        usedBackend = "Native",
    )

    internal fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"

    companion object {
        fun mapNormalizedToPx(
            normX: Float,
            normY: Float,
            widthPx: Int,
            heightPx: Int,
        ): Pair<Int, Int> {
            val maxW = maxOf(0, widthPx - 1)
            val maxH = maxOf(0, heightPx - 1)
            val clampedX = normX.coerceIn(0f, 1000f)
            val clampedY = normY.coerceIn(0f, 1000f)
            val px = ((clampedX / 1000f) * maxW).roundToInt().coerceIn(0, maxW)
            val py = ((clampedY / 1000f) * maxH).roundToInt().coerceIn(0, maxH)
            return px to py
        }
    }
}
