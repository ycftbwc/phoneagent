package dev.phoneagent.app.tools

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import dev.phoneagent.app.privilege.PrivilegeSnapshot
import dev.phoneagent.app.service.PhoneAgentAccessibilityService
import dev.phoneagent.app.service.PhoneAgentNotificationListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class DeviceContextSnapshot(
    val localDateTime: String,
    val timezone: String,
    val deviceModel: String,
    val androidVersion: String,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val batteryTempC: Float,
    val networkTransport: String,
    val mediaVolume: Int,
    val mediaMaxVolume: Int,
    val ringVolume: Int,
    val ringMaxVolume: Int,
    val ringerMode: String,
    val dndState: String,
    val screenBrightness: Int,
    val autoBrightness: Boolean,
    val freeRamMb: Long,
    val totalRamMb: Long,
    val freeStorageGb: Double,
    val privilegeSummary: String,
    val accessibilityConnected: Boolean,
    val notificationListenerConnected: Boolean,
    val foregroundPackage: String?,
) {
    fun toPromptSummary(): String = buildString {
        appendLine("Device Snapshot:")
        appendLine("- Time: $localDateTime ($timezone)")
        appendLine("- Device: $deviceModel | Android $androidVersion")
        appendLine("- Privilege: $privilegeSummary | A11y=${if (accessibilityConnected) "on" else "off"} | NotifListener=${if (notificationListenerConnected) "on" else "off"}")
        appendLine("- Battery: $batteryPercent% (${if (isCharging) "charging" else "discharging"}, ${"%.1f".format(Locale.US, batteryTempC)}C)")
        appendLine("- Network: $networkTransport")
        appendLine("- Audio: media=$mediaVolume/$mediaMaxVolume, ring=$ringVolume/$ringMaxVolume, ringer=$ringerMode, DND=$dndState")
        appendLine("- Display: brightness=$screenBrightness/255, autoBrightness=$autoBrightness")
        appendLine("- Memory: ${freeRamMb}MB free / ${totalRamMb}MB total | Storage free: ${"%.1f".format(Locale.US, freeStorageGb)}GB")
        if (!foregroundPackage.isNullOrBlank()) {
            appendLine("- Foreground app: $foregroundPackage")
        }
    }
}

class DeviceContextCollector(private val context: Context) {

    fun collect(privilege: PrivilegeSnapshot): DeviceContextSnapshot {
        val now = Date()
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val tz = TimeZone.getDefault().id

        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0

        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val ringerMode = when (audio.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "silent"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            else -> "normal"
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val dndState = when (nm.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> "off"
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority"
            NotificationManager.INTERRUPTION_FILTER_NONE -> "total_silence"
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms_only"
            else -> "unknown"
        }

        val brightness = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrDefault(-1)
        val autoBrightness = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) ==
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        }.getOrDefault(false)

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val stat = StatFs(Environment.getDataDirectory().path)
        val freeStorageGb = stat.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

        val fgPkg = PhoneAgentAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()

        return DeviceContextSnapshot(
            localDateTime = df.format(now),
            timezone = tz,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidVersion = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            batteryPercent = batteryPct,
            isCharging = isCharging,
            batteryTempC = tempTenths / 10f,
            networkTransport = currentNetworkLabel(),
            mediaVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC),
            mediaMaxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            ringVolume = audio.getStreamVolume(AudioManager.STREAM_RING),
            ringMaxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_RING),
            ringerMode = ringerMode,
            dndState = dndState,
            screenBrightness = brightness,
            autoBrightness = autoBrightness,
            freeRamMb = memInfo.availMem / (1024L * 1024L),
            totalRamMb = memInfo.totalMem / (1024L * 1024L),
            freeStorageGb = freeStorageGb,
            privilegeSummary = "${privilege.activeBackend.name} (${privilege.identityLabel})",
            accessibilityConnected = PhoneAgentAccessibilityService.isServiceConnected(),
            notificationListenerConnected = PhoneAgentNotificationListener.isConnected.value,
            foregroundPackage = fgPkg,
        )
    }

    private fun currentNetworkLabel(): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return "offline"
        val caps = cm.getNetworkCapabilities(network) ?: return "offline"
        val parts = mutableListOf<String>()
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) parts += "Wi-Fi"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) parts += "Cellular"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) parts += "Ethernet"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) parts += "VPN"
        return if (parts.isEmpty()) "connected" else parts.joinToString("+")
    }
}
