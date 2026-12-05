package dev.phoneagent.app.service

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.phoneagent.app.security.SecretRedactor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

data class NotificationSnapshot(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postTimeMs: Long,
    val canReply: Boolean = false,
)

private data class ReplyActionHandle(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val postTimeMs: Long,
    val pendingIntent: PendingIntent,
    val remoteInputs: Array<RemoteInput>,
)

class PhoneAgentNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instanceRef = WeakReference(this)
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
        instanceRef = null
        replyHandles.clear()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        _isConnected.value = false
        instanceRef = null
        replyHandles.clear()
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
        replyHandles.remove(key)
    }

    private fun recordNotification(sbn: StatusBarNotification) {
        val key = sbn.key.orEmpty()
        val packageName = sbn.packageName.orEmpty()
        val appLabel = resolveAppLabel(packageName)
        val notification = sbn.notification
        val extras = notification?.extras

        val title = SecretRedactor.redact(extractExtraText(extras, Notification.EXTRA_TITLE))
        val bigText = extractExtraText(extras, Notification.EXTRA_BIG_TEXT)
        val normalText = extractExtraText(extras, Notification.EXTRA_TEXT)
        val text = SecretRedactor.redact(if (bigText.isNotEmpty()) bigText else normalText)

        val replyAction = notification?.actions?.firstOrNull { act ->
            act.actionIntent != null && !act.remoteInputs.isNullOrEmpty()
        }
        if (key.isNotEmpty() && replyAction?.actionIntent != null && replyAction.remoteInputs != null) {
            replyHandles[key] = ReplyActionHandle(
                key = key,
                packageName = packageName,
                appLabel = appLabel,
                title = title,
                postTimeMs = sbn.postTime,
                pendingIntent = replyAction.actionIntent,
                remoteInputs = replyAction.remoteInputs,
            )
            if (replyHandles.size > MAX_BUFFER_SIZE) {
                val oldestKey = replyHandles.values.minByOrNull { it.postTimeMs }?.key
                if (oldestKey != null) replyHandles.remove(oldestKey)
            }
        }

        val snapshot = NotificationSnapshot(
            key = key,
            packageName = packageName,
            appLabel = appLabel,
            title = title,
            text = text,
            postTimeMs = sbn.postTime,
            canReply = replyAction != null,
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
        private val replyHandles = ConcurrentHashMap<String, ReplyActionHandle>()

        @Volatile
        private var instanceRef: WeakReference<PhoneAgentNotificationListener>? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        fun componentName(context: Context): ComponentName =
            ComponentName(context, PhoneAgentNotificationListener::class.java)

        fun getRecentNotifications(limit: Int = 15): List<NotificationSnapshot> {
            if (limit <= 0) return emptyList()
            synchronized(lock) {
                return buffer.asReversed().take(limit)
            }
        }

        fun replyToNotification(
            context: Context,
            target: String,
            replyMessage: String,
        ): Pair<Boolean, String> {
            val needle = target.trim().lowercase()
            val candidates = replyHandles.values.sortedByDescending { it.postTimeMs }
            val matched = if (needle.isBlank()) {
                candidates.firstOrNull()
            } else {
                candidates.firstOrNull {
                    it.key.lowercase() == needle ||
                        it.title.lowercase().contains(needle) ||
                        it.appLabel.lowercase().contains(needle) ||
                        it.packageName.lowercase().contains(needle)
                }
            } ?: return false to "No replyable notification matched '$target'"

            val localIntent = Intent()
            val resultsBundle = Bundle()
            matched.remoteInputs.forEach { ri ->
                resultsBundle.putCharSequence(ri.resultKey, replyMessage)
            }
            RemoteInput.addResultsToIntent(matched.remoteInputs, localIntent, resultsBundle)
            return runCatching {
                matched.pendingIntent.send(context, 0, localIntent)
                true to "Replied to ${matched.appLabel} (${matched.title})"
            }.getOrElse { err ->
                false to "Notification reply failed: ${err.message}"
            }
        }

        fun dismissNotification(target: String): Pair<Boolean, String> {
            val svc = instanceRef?.get()
                ?: return false to "Notification listener is not connected"
            val needle = target.trim().lowercase()
            val snaps = getRecentNotifications(50)
            if (needle == "all" || needle == "*") {
                return runCatching {
                    svc.cancelAllNotifications()
                    true to "Cleared all notifications"
                }.getOrElse { false to (it.message ?: "Failed to clear notifications") }
            }
            val matched = snaps.firstOrNull {
                it.key.lowercase() == needle ||
                    it.title.lowercase().contains(needle) ||
                    it.appLabel.lowercase().contains(needle) ||
                    it.packageName.lowercase().contains(needle)
            } ?: return false to "No matching notification for '$target'"

            return runCatching {
                svc.cancelNotification(matched.key)
                true to "Dismissed notification from ${matched.appLabel} (${matched.title})"
            }.getOrElse { false to (it.message ?: "Failed to dismiss notification") }
        }
    }
}
