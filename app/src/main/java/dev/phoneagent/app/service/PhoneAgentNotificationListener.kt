package dev.phoneagent.app.service

import android.app.Notification
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.phoneagent.app.security.SecretRedactor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NotificationSnapshot(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postTimeMs: Long,
)

class PhoneAgentNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        _isConnected.value = true
        try {
            activeNotifications?.forEach { sbn ->
                recordNotification(sbn)
            }
        } catch (_: Throwable) {
            // Ignore if active notifications cannot be queried during connect.
        }
    }

    override fun onListenerDisconnected() {
        _isConnected.value = false
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        _isConnected.value = false
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        recordNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        synchronized(lock) {
            buffer.removeAll { it.key == key }
        }
    }

    private fun recordNotification(sbn: StatusBarNotification) {
        val key = sbn.key.orEmpty()
        val packageName = sbn.packageName.orEmpty()
        val appLabel = resolveAppLabel(packageName)
        val extras = sbn.notification?.extras

        val title = SecretRedactor.redact(extractExtraText(extras, Notification.EXTRA_TITLE))
        val bigText = extractExtraText(extras, Notification.EXTRA_BIG_TEXT)
        val normalText = extractExtraText(extras, Notification.EXTRA_TEXT)
        val text = SecretRedactor.redact(if (bigText.isNotEmpty()) bigText else normalText)

        val snapshot = NotificationSnapshot(
            key = key,
            packageName = packageName,
            appLabel = appLabel,
            title = title,
            text = text,
            postTimeMs = sbn.postTime,
        )

        synchronized(lock) {
            if (key.isNotEmpty()) {
                buffer.removeAll { it.key == key }
            }
            if (buffer.size >= MAX_BUFFER_SIZE) {
                buffer.removeFirst()
            }
            buffer.addLast(snapshot)
        }
    }

    private fun extractExtraText(extras: Bundle?, key: String): String {
        if (extras == null) return ""
        return try {
            extras.getCharSequence(key)?.toString()?.trim().orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    private fun resolveAppLabel(packageName: String): String {
        if (packageName.isEmpty()) return ""
        return try {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        } catch (_: Throwable) {
            packageName
        }
    }

    companion object {
        private const val MAX_BUFFER_SIZE = 50
        private val lock = Any()
        private val buffer = ArrayDeque<NotificationSnapshot>(MAX_BUFFER_SIZE)

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        fun getRecentNotifications(limit: Int = 15): List<NotificationSnapshot> {
            if (limit <= 0) return emptyList()
            synchronized(lock) {
                return buffer.asReversed().take(limit)
            }
        }
    }
}
