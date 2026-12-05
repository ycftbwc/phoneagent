package dev.phoneagent.app.tools

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.SearchManager
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.RingtoneManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.SettingsRepository
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.privilege.PrivilegeBackend
import dev.phoneagent.app.security.SecretRedactor
import dev.phoneagent.app.voice.SpeechReadAloudManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

data class AppPackageSummary(
    val packageName: String,
    val appLabel: String,
    val isSystemApp: Boolean,
)

data class AppActivityEntry(
    val packageName: String,
    val className: String,
    val shortName: String,
    val label: String,
    val exported: Boolean,
    val enabled: Boolean,
    val permission: String,
)

class AndroidSystemExtraTools(
    private val context: Context,
    private val baseTools: AssistantTools,
    private val commandExecutor: CommandExecutor,
    private val permissionBroker: PermissionBroker,
    private val httpClient: OkHttpClient,
    private val settingsRepository: SettingsRepository,
    private val readAloudManager: SpeechReadAloudManager,
    private val settingsProvider: () -> AgentSettings,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun replyToNotification(target: String, message: String): ToolExecutionResult {
        if (!dev.phoneagent.app.service.PhoneAgentNotificationListener.isConnected.value) {
            return baseTools.failureResult("Enable Notification Access in Settings to reply to notifications")
        }
        val (ok, note) = dev.phoneagent.app.service.PhoneAgentNotificationListener.replyToNotification(
            context = context,
            target = target,
            replyMessage = message,
        )
        return if (ok) {
            ToolExecutionResult(
                ok = true,
                output = buildJsonObject { put("status", note) },
                displaySummary = note,
                usedBackend = "NotificationListener",
            )
        } else {
            baseTools.failureResult(note)
        }
    }

    fun dismissNotification(target: String): ToolExecutionResult {
        if (!dev.phoneagent.app.service.PhoneAgentNotificationListener.isConnected.value) {
            return baseTools.failureResult("Enable Notification Access in Settings first")
        }
        val (ok, note) = dev.phoneagent.app.service.PhoneAgentNotificationListener.dismissNotification(target)
        return if (ok) {
            ToolExecutionResult(
                ok = true,
                output = buildJsonObject { put("status", note) },
                displaySummary = note,
                usedBackend = "NotificationListener",
            )
        } else {
            baseTools.failureResult(note)
        }
    }

    fun getNowPlaying(): ToolExecutionResult {
        if (!dev.phoneagent.app.service.PhoneAgentNotificationListener.isConnected.value) {
            return baseTools.failureResult("Enable Notification Access in Settings to inspect active media sessions")
        }
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            ?: return baseTools.failureResult("MediaSessionManager unavailable")
        val controllers = runCatching {
            msm.getActiveSessions(dev.phoneagent.app.service.PhoneAgentNotificationListener.componentName(context))
        }.getOrElse {
            return baseTools.failureResult("Unable to read media sessions: ${it.message}")
        }
        if (controllers.isEmpty()) {
            return ToolExecutionResult(
                ok = true,
                output = buildJsonObject { put("active", false) },
                displaySummary = "Nothing is playing right now",
                usedBackend = "MediaSession",
            )
        }
        val arr = buildJsonArray {
            controllers.take(5).forEach { c ->
                val meta = c.metadata
                val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
                val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
                val album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
                val stateLabel = when (c.playbackState?.state) {
                    PlaybackState.STATE_PLAYING -> "playing"
                    PlaybackState.STATE_PAUSED -> "paused"
                    PlaybackState.STATE_BUFFERING -> "buffering"
                    else -> "stopped"
                }
                add(
                    buildJsonObject {
                        put("packageName", c.packageName)
                        put("state", stateLabel)
                        if (title.isNotBlank()) put("title", SecretRedactor.redact(title))
                        if (artist.isNotBlank()) put("artist", SecretRedactor.redact(artist))
                        if (album.isNotBlank()) put("album", SecretRedactor.redact(album))
                    }
                )
            }
        }
        val top = arr.firstOrNull()?.toString().orEmpty()
        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("active", true)
                put("sessions", arr)
            },
            displaySummary = "Now playing info fetched (${controllers.size} session(s))",
            usedBackend = "MediaSession",
        )
    }

    suspend fun searchDevicePhotos(
        query: String? = null,
        album: String? = null,
        limit: Int = 15,
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val granted = permissionBroker.requestRuntimePermissions(
            permissions = perms,
            title = "Photos & gallery access",
            rationale = "Allow PhoneAgent to search photos and screenshots on your device.",
        )
        if (!granted) return@withContext baseTools.failureResult("Photos permission denied")

        val cap = limit.coerceIn(1, 30)
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.SIZE,
        )
        val q = query?.trim()?.lowercase().orEmpty()
        val alb = album?.trim()?.lowercase().orEmpty()
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val results = mutableListOf<kotlinx.serialization.json.JsonObject>()

        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Images.Media.DATE_TAKEN} DESC",
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            while (cursor.moveToNext() && results.size < cap) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol).orEmpty()
                val bucket = cursor.getString(bucketCol).orEmpty()
                val dateMs = cursor.getLong(dateCol)
                val dateStr = if (dateMs > 0) df.format(Date(dateMs)) else ""
                val matchesQ = q.isEmpty() ||
                    name.lowercase().contains(q) ||
                    bucket.lowercase().contains(q) ||
                    dateStr.contains(q)
                val matchesAlbum = alb.isEmpty() || bucket.lowercase().contains(alb)
                if (matchesQ && matchesAlbum) {
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    results += buildJsonObject {
                        put("id", id)
                        put("name", name)
                        put("album", bucket)
                        put("date", dateStr)
                        put("sizeBytes", cursor.getLong(sizeCol))
                        put("uri", uri.toString())
                    }
                }
            }
        }

        ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("count", results.size)
                put("photos", buildJsonArray { results.forEach { add(it) } })
            },
            displaySummary = "Found ${results.size} photo(s)",
            usedBackend = "MediaStore",
        )
    }

    suspend fun manageCalendarEvent(
        action: String,
        eventId: Long? = null,
        title: String? = null,
        newTitle: String? = null,
        newLocation: String? = null,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        val granted = permissionBroker.requestRuntimePermissions(
            permissions = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
            title = "Calendar access",
            rationale = "Allow PhoneAgent to update or delete calendar events.",
        )
        if (!granted) return@withContext baseTools.failureResult("Calendar permission denied")

        val resolvedId = eventId ?: findCalendarEventIdByTitle(title.orEmpty())
            ?: return@withContext baseTools.failureResult("Calendar event not found (provide eventId or matching title)")

        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, resolvedId)
        return@withContext when (action.trim().lowercase()) {
            "delete", "cancel", "remove" -> {
                val rows = context.contentResolver.delete(uri, null, null)
                if (rows > 0) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("deletedEventId", resolvedId) },
                        displaySummary = "Deleted calendar event #$resolvedId",
                        usedBackend = "CalendarProvider",
                    )
                } else {
                    baseTools.failureResult("Could not delete calendar event #$resolvedId")
                }
            }

            "update", "edit" -> {
                val values = ContentValues()
                newTitle?.takeIf { it.isNotBlank() }?.let { values.put(CalendarContract.Events.TITLE, it) }
                newLocation?.takeIf { it.isNotBlank() }?.let { values.put(CalendarContract.Events.EVENT_LOCATION, it) }
                startEpochMs?.let { values.put(CalendarContract.Events.DTSTART, it) }
                endEpochMs?.let { values.put(CalendarContract.Events.DTEND, it) }
                if (values.size() == 0) {
                    return@withContext baseTools.failureResult("Provide at least one field to update")
                }
                val rows = context.contentResolver.update(uri, values, null, null)
                if (rows > 0) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("updatedEventId", resolvedId) },
                        displaySummary = "Updated calendar event #$resolvedId",
                        usedBackend = "CalendarProvider",
                    )
                } else {
                    baseTools.failureResult("Could not update calendar event #$resolvedId")
                }
            }

            else -> baseTools.failureResult("Unsupported calendar management action: $action (use update or delete)")
        }
    }

    private fun findCalendarEventIdByTitle(titleQuery: String): Long? {
        val needle = titleQuery.trim()
        if (needle.isEmpty()) return null
        val projection = arrayOf(CalendarContract.Events._ID, CalendarContract.Events.TITLE)
        val now = System.currentTimeMillis() - 7L * 86400_000L
        context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            "${CalendarContract.Events.DTSTART} >= ? AND LOWER(${CalendarContract.Events.TITLE}) LIKE ?",
            arrayOf(now.toString(), "%${needle.lowercase(Locale.US)}%"),
            "${CalendarContract.Events.DTSTART} ASC",
        )?.use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        return null
    }

    @SuppressLint("MissingPermission")
    suspend fun phoneCallAction(action: String): ToolExecutionResult {
        val norm = action.trim().lowercase()
        val granted = permissionBroker.requestRuntimePermissions(
            permissions = listOf(Manifest.permission.ANSWER_PHONE_CALLS),
            title = "Answer/End calls",
            rationale = "Allow PhoneAgent to answer, silence, or end phone calls when you ask.",
        )
        val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
        if (granted && tm != null) {
            val handled = when (norm) {
                "answer", "accept" -> runCatching {
                    @Suppress("DEPRECATION")
                    tm.acceptRingingCall()
                    true
                }.getOrDefault(false)

                "end", "reject", "decline", "hangup" -> runCatching {
                    @Suppress("DEPRECATION")
                    tm.endCall()
                }.getOrDefault(false)

                "silence", "silence_ringer", "mute" -> runCatching {
                    tm.silenceRinger()
                    true
                }.getOrDefault(false)

                else -> return baseTools.failureResult("Unsupported call action: $action (use answer, end, silence)")
            }
            if (handled) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject { put("action", norm) },
                    displaySummary = "Call action '$norm' completed",
                    usedBackend = "TelecomManager",
                )
            }
        }

        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            val key = when (norm) {
                "answer", "accept" -> "input keyevent 5"
                "end", "reject", "decline", "hangup" -> "input keyevent 6"
                else -> "input keyevent 164"
            }
            val (used, res) = commandExecutor.exec(key, pref)
            if (res.exitCode == 0) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject { put("action", norm) },
                    displaySummary = "Call action '$norm' via ${used.name}",
                    usedBackend = used.name,
                )
            }
        }
        return baseTools.failureResult("Could not perform call action '$norm'")
    }

    suspend fun toggleSystemSetting(setting: String, enabled: Boolean): ToolExecutionResult {
        val norm = setting.trim().lowercase()
        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        val privileged = backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT
        val valInt = if (enabled) 1 else 0

        if (privileged) {
            val cmd = when (norm) {
                "nfc" -> if (enabled) "svc nfc enable" else "svc nfc disable"
                "auto_rotate", "autorotate", "rotation" ->
                    "settings put system accelerometer_rotation $valInt"
                "dark_mode", "dark", "night_mode" ->
                    "cmd uimode night ${if (enabled) "yes" else "no"}"
                "location", "gps" ->
                    "settings put secure location_mode ${if (enabled) 3 else 0}"
                "hotspot", "tether" -> null
                else -> return baseTools.failureResult("Unsupported setting: $setting")
            }
            if (cmd != null) {
                val (used, res) = commandExecutor.exec(cmd, pref)
                if (res.exitCode == 0) {
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("setting", norm)
                            put("enabled", enabled)
                        },
                        displaySummary = "$norm ${if (enabled) "enabled" else "disabled"} via ${used.name}",
                        usedBackend = used.name,
                    )
                }
            }
        }

        if (norm == "auto_rotate" || norm == "autorotate" || norm == "rotation") {
            if (Settings.System.canWrite(context)) {
                Settings.System.putInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, valInt)
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject { put("setting", norm); put("enabled", enabled) },
                    displaySummary = "Auto-rotate ${if (enabled) "enabled" else "disabled"}",
                    usedBackend = "Native",
                )
            }
        }

        val action = when (norm) {
            "nfc" -> Settings.ACTION_NFC_SETTINGS
            "auto_rotate", "autorotate", "rotation", "dark_mode", "dark", "night_mode" -> Settings.ACTION_DISPLAY_SETTINGS
            "location", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "hotspot", "tether" -> "android.settings.TETHER_SETTINGS"
            else -> Settings.ACTION_SETTINGS
        }
        return baseTools.startIntentSafely(
            intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            summary = "Opened $norm settings",
            output = buildJsonObject { put("openedSettings", norm) },
            privilegedShellCmd = "am start --user 0 -a $action",
        )
    }

    suspend fun openSettingsPanel(section: String): ToolExecutionResult {
        val norm = section.trim().lowercase()
        val action = when (norm) {
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "audio", "volume" -> Settings.ACTION_SOUND_SETTINGS
            "battery", "power" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "apps", "applications" -> Settings.ACTION_APPLICATION_SETTINGS
            "notifications" -> Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "security" -> Settings.ACTION_SECURITY_SETTINGS
            "privacy" -> Settings.ACTION_PRIVACY_SETTINGS
            "language", "locale" -> Settings.ACTION_LOCALE_SETTINGS
            "location", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "nfc" -> Settings.ACTION_NFC_SETTINGS
            "default_assistant", "assistant" -> Settings.ACTION_VOICE_INPUT_SETTINGS
            "about", "device" -> Settings.ACTION_DEVICE_INFO_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return baseTools.startIntentSafely(
            intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            summary = "Opened $norm settings",
            output = buildJsonObject { put("section", norm); put("action", action) },
            privilegedShellCmd = "am start --user 0 -a $action",
        )
    }

    suspend fun findMyPhone(ringSeconds: Int = 5): ToolExecutionResult = withContext(Dispatchers.IO) {
        val durationMs = (ringSeconds.coerceIn(2, 12)) * 1000L
        val ringUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringtone = RingtoneManager.getRingtone(context, ringUri)?.apply {
            audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        }
        val camMgr = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val backCam = runCatching { camMgr?.cameraIdList?.firstOrNull() }.getOrNull()

        runCatching { ringtone?.play() }
        val steps = (durationMs / 500L).toInt().coerceAtLeast(2)
        for (i in 0 until steps) {
            if (backCam != null) {
                runCatching { camMgr?.setTorchMode(backCam, i % 2 == 0) }
            }
            delay(500L)
        }
        if (backCam != null) runCatching { camMgr?.setTorchMode(backCam, false) }
        runCatching { ringtone?.stop() }

        ToolExecutionResult(
            ok = true,
            output = buildJsonObject { put("rangSeconds", ringSeconds.coerceIn(2, 12)) },
            displaySummary = "Rang phone & blinked torch for ${ringSeconds.coerceIn(2, 12)}s",
            usedBackend = "Native",
        )
    }

    suspend fun launchSongSearch(): ToolExecutionResult {
        val intents = listOf(
            Intent("com.google.android.googlequicksearchbox.MUSIC_SEARCH"),
            Intent("com.shazam.android.intent.actions.START_TAGGING"),
            Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION),
        )
        for (candidate in intents) {
            candidate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (candidate.resolveActivity(context.packageManager) != null) {
                return baseTools.startIntentSafely(
                    intent = candidate,
                    summary = "Launched Song Search",
                    output = buildJsonObject { put("action", candidate.action.orEmpty()) },
                )
            }
        }
        return baseTools.failureResult(
            "No dedicated Song Search app found. In Chat or Voice, attach/record a short audio clip and ask me to identify the song!"
        )
    }

    suspend fun getDeviceDiagnostics(appPackageOrName: String? = null): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val stat = StatFs(Environment.getDataDirectory().path)
            val freeGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
            val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)

            val stepCount = if (permissionBroker.hasPermission(Manifest.permission.ACTIVITY_RECOGNITION) ||
                Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
            ) {
                readStepSensorOnce()
            } else {
                null
            }

            val pkgInfoJson = appPackageOrName?.trim()?.takeIf { it.isNotEmpty() }?.let { query ->
                runCatching {
                    val info = context.packageManager.getPackageInfo(query, PackageManager.GET_PERMISSIONS)
                    buildJsonObject {
                        put("packageName", info.packageName)
                        put("versionName", info.versionName.orEmpty())
                        put("requestedPermissionsCount", info.requestedPermissions?.size ?: 0)
                    }
                }.getOrNull()
            }

            ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")
                    put("androidVersion", "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                    put("freeRamMb", memInfo.availMem / (1024L * 1024L))
                    put("totalRamMb", memInfo.totalMem / (1024L * 1024L))
                    put("freeStorageGb", String.format(Locale.US, "%.2f", freeGb))
                    put("totalStorageGb", String.format(Locale.US, "%.2f", totalGb))
                    stepCount?.let { put("stepsSinceBoot", it.toLong()) }
                    pkgInfoJson?.let { put("appInfo", it) }
                },
                displaySummary = "Diagnostics: ${memInfo.availMem / (1024L * 1024L)}MB RAM free, ${String.format(Locale.US, "%.1f", freeGb)}GB free",
                usedBackend = "Native",
            )
        }

    private suspend fun readStepSensorOnce(): Float? = withTimeoutOrNull(1200L) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return@withTimeoutOrNull null
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return@withTimeoutOrNull null
        suspendCancellableCoroutine { cont ->
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent?) {
                    sm.unregisterListener(this)
                    if (cont.isActive) cont.resume(event?.values?.firstOrNull())
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
            sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_FASTEST)
            cont.invokeOnCancellation { sm.unregisterListener(listener) }
        }
    }

    suspend fun smartHomeControl(
        domain: String,
        service: String,
        entityId: String? = null,
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        val baseUrl = settingsProvider().homeAssistantUrl.trim().trimEnd('/')
        val token = settingsRepository.getHomeAssistantToken()?.trim().orEmpty()
        if (baseUrl.isNotEmpty() && token.isNotEmpty()) {
            val bodyJson = buildJsonObject {
                if (!entityId.isNullOrBlank()) put("entity_id", entityId.trim())
            }
            val url = "$baseUrl/api/services/${domain.trim()}/${service.trim()}"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            return@withContext runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        ToolExecutionResult(
                            ok = true,
                            output = buildJsonObject {
                                put("domain", domain)
                                put("service", service)
                                entityId?.let { put("entityId", it) }
                            },
                            displaySummary = "Home Assistant: $domain.$service ${entityId ?: ""}".trim(),
                            usedBackend = "HomeAssistant",
                        )
                    } else {
                        baseTools.failureResult("Home Assistant HTTP ${resp.code}")
                    }
                }
            }.getOrElse { baseTools.failureResult("Home Assistant failed: ${it.message}") }
        }

        // Fallback: open Google Home or Home Assistant Android app
        val targets = listOf("com.google.android.apps.chromecast.app", "io.homeassistant.companion.android")
        for (pkg in targets) {
            val launch = context.packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return@withContext baseTools.startIntentSafely(
                    intent = launch,
                    summary = "Opened smart home app ($pkg)",
                    output = buildJsonObject { put("package", pkg) },
                    privilegedShellCmd = "monkey -p $pkg -c android.intent.category.LAUNCHER 1",
                )
            }
        }
        baseTools.failureResult("Configure Home Assistant URL + token in Settings, or install Google Home / Home Assistant.")
    }

    suspend fun callCustomWebhook(methodName: String, jsonArgs: String): ToolExecutionResult =
        withContext(Dispatchers.IO) {
            val endpoint = settingsProvider().customMcpUrl.trim()
            if (endpoint.isEmpty()) {
                return@withContext baseTools.failureResult("Configure a Custom MCP / Webhook URL in Settings first.")
            }
            val uriErr = WebToolsHelper.validatePublicHttpUrl(endpoint)
            // Allow http(s) custom endpoints explicitly configured by user except metadata IPs
            if (endpoint.contains("169.254.169.254") || (!endpoint.startsWith("http://") && !endpoint.startsWith("https://"))) {
                return@withContext baseTools.failureResult(uriErr ?: "Invalid webhook URL")
            }
            val token = settingsRepository.getCustomMcpToken()?.trim().orEmpty()
            val payload = buildJsonObject {
                put("method", methodName)
                put("argumentsRaw", jsonArgs)
            }
            val builder = Request.Builder()
                .url(endpoint)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            if (token.isNotEmpty()) builder.header("Authorization", "Bearer $token")
            runCatching {
                httpClient.newCall(builder.build()).execute().use { resp ->
                    val text = SecretRedactor.redact(resp.body?.string().orEmpty().take(4000))
                    ToolExecutionResult(
                        ok = resp.isSuccessful,
                        output = buildJsonObject {
                            put("statusCode", resp.code)
                            put("response", text)
                        },
                        displaySummary = "Custom MCP ($methodName): HTTP ${resp.code}",
                        usedBackend = "CustomWebhook",
                    )
                }
            }.getOrElse { baseTools.failureResult("Custom webhook error: ${it.message}") }
        }

    fun speakAloud(text: String, rate: Float = 1.0f): ToolExecutionResult {
        readAloudManager.speak("tool_${System.currentTimeMillis()}", text, rate)
        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject { put("speaking", true); put("chars", text.length) },
            displaySummary = "Reading aloud (${text.length} chars)",
            usedBackend = "AndroidTTS",
        )
    }

    // --- Activity Launcher Inspection & Deep Launching ---

    fun queryInstalledPackages(query: String? = null, includeSystem: Boolean = true): List<AppPackageSummary> {
        val pm = context.packageManager
        val needle = query?.trim()?.lowercase().orEmpty()
        @Suppress("DEPRECATION")
        val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        } else {
            pm.getInstalledApplications(0)
        }
        return apps.mapNotNull { info ->
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (!includeSystem && isSystem) return@mapNotNull null
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
            if (needle.isNotEmpty() &&
                !label.lowercase().contains(needle) &&
                !info.packageName.lowercase().contains(needle)
            ) {
                return@mapNotNull null
            }
            AppPackageSummary(
                packageName = info.packageName,
                appLabel = label,
                isSystemApp = isSystem,
            )
        }.sortedWith(compareBy({ it.appLabel.lowercase() }, { it.packageName }))
    }

    fun queryPackageActivities(
        packageOrApp: String,
        filter: String? = null,
        includeUnexported: Boolean = true,
    ): Pair<String?, List<AppActivityEntry>> {
        val pm = context.packageManager
        val resolvedPkg = resolvePackageName(packageOrApp) ?: return null to emptyList()
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(resolvedPkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(resolvedPkg, flags)
            }
        }.getOrNull() ?: return resolvedPkg to emptyList()

        val needle = filter?.trim()?.lowercase().orEmpty()
        val entries = pkgInfo.activities.orEmpty().mapNotNull { act ->
            if (!includeUnexported && !act.exported) return@mapNotNull null
            val fullCls = act.name.orEmpty()
            val shortCls = fullCls.removePrefix(resolvedPkg)
            val label = runCatching { act.loadLabel(pm)?.toString().orEmpty() }.getOrDefault("")
                .ifBlank { shortCls.substringAfterLast('.') }
            if (needle.isNotEmpty() &&
                !fullCls.lowercase().contains(needle) &&
                !label.lowercase().contains(needle)
            ) {
                return@mapNotNull null
            }
            AppActivityEntry(
                packageName = resolvedPkg,
                className = fullCls,
                shortName = shortCls,
                label = label,
                exported = act.exported,
                enabled = act.isEnabled,
                permission = act.permission.orEmpty(),
            )
        }.sortedWith(compareByDescending<AppActivityEntry> { it.exported }.thenBy { it.label.lowercase() })

        return resolvedPkg to entries
    }

    fun listAppActivities(
        packageOrApp: String,
        filter: String? = null,
        includeUnexported: Boolean = true,
    ): ToolExecutionResult {
        val (pkg, list) = queryPackageActivities(packageOrApp, filter, includeUnexported)
        if (pkg == null) {
            return baseTools.failureResult("No installed app found matching '$packageOrApp'")
        }
        val capped = list.take(120)
        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("packageName", pkg)
                put("totalMatched", list.size)
                put("returnedCount", capped.size)
                put("activities", buildJsonArray {
                    capped.forEach { a ->
                        add(buildJsonObject {
                            put("label", a.label)
                            put("className", a.className)
                            put("shortName", a.shortName)
                            put("exported", a.exported)
                            put("enabled", a.enabled)
                            if (a.permission.isNotBlank()) put("permission", a.permission)
                        })
                    }
                })
            },
            displaySummary = "Listed ${capped.size}/${list.size} activities in $pkg",
            usedBackend = "PackageManager",
        )
    }

    suspend fun launchAppActivity(
        packageOrApp: String,
        activityName: String,
        extrasJson: String? = null,
        dataUri: String? = null,
        action: String? = null,
    ): ToolExecutionResult {
        val pkg = resolvePackageName(packageOrApp)
            ?: return baseTools.failureResult("Package not found: $packageOrApp")
        val fullClass = normalizeComponentClassName(pkg, activityName)
        if (fullClass.isEmpty()) {
            return baseTools.failureResult("Activity class name is required")
        }

        val parsedExtras = extrasJson?.trim()?.takeIf { it.startsWith("{") }?.let { raw ->
            runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
        }

        val (_, activities) = queryPackageActivities(pkg, includeUnexported = true)
        val matchedMeta = activities.firstOrNull {
            it.className.equals(fullClass, ignoreCase = true)
        }
        val resolvedClass = matchedMeta?.className ?: fullClass

        val intent = Intent().apply {
            component = ComponentName(pkg, resolvedClass)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!action.isNullOrBlank()) this.action = action.trim()
            if (!dataUri.isNullOrBlank()) this.data = runCatching { Uri.parse(dataUri.trim()) }.getOrNull()
            parsedExtras?.forEach { (k, v) ->
                val prim = runCatching { v.jsonPrimitive }.getOrNull() ?: return@forEach
                when {
                    prim.isString -> putExtra(k, prim.content)
                    prim.booleanOrNull != null -> putExtra(k, prim.booleanOrNull!!)
                    prim.intOrNull != null -> putExtra(k, prim.intOrNull!!)
                    prim.longOrNull != null -> putExtra(k, prim.longOrNull!!)
                    prim.doubleOrNull != null -> putExtra(k, prim.doubleOrNull!!)
                }
            }
        }

        val componentStr = "$pkg/$resolvedClass"
        val shellCmd = buildString {
            append("am start --user 0 -n ").append(baseTools.shellQuote(componentStr))
            if (!action.isNullOrBlank()) append(" -a ").append(baseTools.shellQuote(action.trim()))
            if (!dataUri.isNullOrBlank()) append(" -d ").append(baseTools.shellQuote(dataUri.trim()))
            parsedExtras?.forEach { (k, v) ->
                val prim = runCatching { v.jsonPrimitive }.getOrNull() ?: return@forEach
                val keyQ = baseTools.shellQuote(k)
                when {
                    prim.isString -> append(" --es ").append(keyQ).append(' ').append(baseTools.shellQuote(prim.content))
                    prim.booleanOrNull != null -> append(" --ez ").append(keyQ).append(' ').append(prim.booleanOrNull!!)
                    prim.intOrNull != null -> append(" --ei ").append(keyQ).append(' ').append(prim.intOrNull!!)
                    prim.longOrNull != null -> append(" --el ").append(keyQ).append(' ').append(prim.longOrNull!!)
                }
            }
            append(" -f 0x10000000")
        }

        val isUnexportedOrPermProtected = matchedMeta != null && (!matchedMeta.exported || matchedMeta.permission.isNotBlank())
        if (isUnexportedOrPermProtected) {
            val pref = settingsProvider().privilegePreference
            val (used, res) = commandExecutor.exec(shellCmd, pref)
            if (res.exitCode == 0) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("packageName", pkg)
                        put("activity", resolvedClass)
                        put("unexported", true)
                    },
                    displaySummary = "Launched hidden activity ${resolvedClass.substringAfterLast('.')} via ${used.name}",
                    usedBackend = used.name,
                )
            }
            return baseTools.failureResult(
                "Activity '$resolvedClass' is hidden/unexported and needs Shizuku or Root (${res.stderr.ifBlank { "not privileged" }})"
            )
        }

        return baseTools.startIntentSafely(
            intent = intent,
            summary = "Launched ${resolvedClass.substringAfterLast('.')} ($pkg)",
            output = buildJsonObject {
                put("packageName", pkg)
                put("activity", resolvedClass)
            },
            privilegedShellCmd = shellCmd,
        )
    }

    fun pinActivityShortcut(entry: AppActivityEntry): Boolean {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
        val launchIntent = Intent().apply {
            action = Intent.ACTION_VIEW
            component = ComponentName(entry.packageName, entry.className)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val appIcon = runCatching {
            val res = context.packageManager.getResourcesForApplication(entry.packageName)
            val appInfo = context.packageManager.getApplicationInfo(entry.packageName, 0)
            if (appInfo.icon != 0) IconCompat.createWithResource(res, entry.packageName, appInfo.icon)
            else null
        }.getOrNull() ?: IconCompat.createWithResource(context, android.R.drawable.ic_menu_send)

        val shortcut = ShortcutInfoCompat.Builder(context, "act_${entry.packageName}_${entry.className.hashCode()}")
            .setShortLabel(entry.label.ifBlank { entry.shortName.substringAfterLast('.') }.take(25))
            .setLongLabel("${entry.label} (${entry.packageName})")
            .setIcon(appIcon)
            .setIntent(launchIntent)
            .build()
        return ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
    }

    private fun resolvePackageName(packageOrApp: String): String? {
        val needle = packageOrApp.trim()
        if (needle.isEmpty()) return null
        val pm = context.packageManager
        val exact = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(needle, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(needle, 0)
            }
            needle
        }.getOrNull()
        if (exact != null) return exact

        val apps = queryInstalledPackages(needle, includeSystem = true)
        return apps.firstOrNull { it.packageName.equals(needle, ignoreCase = true) || it.appLabel.equals(needle, ignoreCase = true) }?.packageName
            ?: apps.firstOrNull()?.packageName
    }

    companion object {
        fun normalizeComponentClassName(packageName: String, activityName: String): String {
            val cleanPkg = packageName.trim()
            val cleanAct = activityName.trim()
            if (cleanAct.isEmpty()) return ""
            val afterSlash = cleanAct.substringAfter('/', cleanAct).trim()
            return if (afterSlash.startsWith(".")) "$cleanPkg$afterSlash" else afterSlash
        }

        fun readImageThumbnailFromUri(context: Context, uriString: String, maxDim: Int = 1024): ByteArray? {
            val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
            return context.contentResolver.openInputStream(uri)?.use { stream ->
                val raw = BitmapFactory.decodeStream(stream) ?: return@use null
                ScreenBitmapUtils.bitmapToScaledJpeg(raw, maxDim = maxDim, quality = 78, recycleInput = true)
            }
        }
    }
}
