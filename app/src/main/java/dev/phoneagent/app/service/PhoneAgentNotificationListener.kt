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
import dev.phoneagent.app.PhoneAgentApplication
import dev.phoneagent.app.data.AutoAnnounceMode
import dev.phoneagent.app.security.SecretRedactor
import dev.phoneagent.app.voice.SpeechReadAloudManager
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
        val pkg = sbn.packageName.orEmpty()
        val container = (applicationContext as? PhoneAgentApplication)?.container
        val excluded = container?.currentSettings?.value?.excludedApps.orEmpty()
        if (isPackageExcluded(pkg, resolveAppLabel(pkg), excluded)) return
        val snapshot = recordNotification(sbn)
        maybeAutoAnnounce(sbn, snapshot)
    }

    private fun maybeAutoAnnounce(sbn: StatusBarNotification, snapshot: NotificationSnapshot) {
        val flags = sbn.notification?.flags ?: 0
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (sbn.packageName == packageName) return
        if (snapshot.title.isEmpty() && snapshot.text.isEmpty()) return

        val dedupeKey = "${sbn.key.orEmpty()}|${sbn.postTime}"
        val isNew = synchronized(dedupeLock) {
            if (recentDedupeSet.contains(dedupeKey)) {
                false
            } else {
                if (recentDedupeQueue.size >= MAX_DEDUPE_SIZE) {
                    val oldest = recentDedupeQueue.removeFirst()
                    recentDedupeSet.remove(oldest)
                }
                recentDedupeQueue.addLast(dedupeKey)
                recentDedupeSet.add(dedupeKey)
                true
            }
        }
        if (!isNew) return

        val container = (applicationContext as? PhoneAgentApplication)?.container ?: return
        val settings = container.currentSettings.value
        if (isPackageExcluded(snapshot.packageName, snapshot.appLabel, settings.excludedApps)) return
        val mode = settings.autoAnnounceNotifications
        val shouldAnnounce = when (mode) {
            AutoAnnounceMode.ALWAYS -> true
            AutoAnnounceMode.HEADPHONES_ONLY ->
                SpeechReadAloudManager.isHeadphonesOrBluetoothConnected(applicationContext)
            AutoAnnounceMode.OFF -> false
        }
        if (!shouldAnnounce) return
        if (settings.reduceInterruptionsMode) {
            val vipNames = container.memoryStore.getUserProfile().relationships.values.toSet()
            if (!isUrgentNotification(snapshot, vipNames)) return
        }

        val header = listOf(snapshot.appLabel, snapshot.title)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(": ")
        val announcement = when {
            header.isNotBlank() && snapshot.text.isNotBlank() -> "$header. ${snapshot.text}"
            header.isNotBlank() -> header
            else -> snapshot.text
        }
        if (announcement.isNotBlank()) {
            val rate = settings.speakRateMultiplier
            container.readAloudManager.enqueueAnnouncement(
                text = announcement,
                respectCallState = true,
                speechRate = rate,
            )
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        synchronized(lock) {
            buffer.removeAll { it.key == key }
        }
        replyHandles.remove(key)
    }

    private fun recordNotification(sbn: StatusBarNotification): NotificationSnapshot {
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

            if (historyBuffer.size >= MAX_HISTORY_SIZE) {
                historyBuffer.removeFirst()
            }
            historyBuffer.addLast(snapshot)
        }
        return snapshot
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
        private const val MAX_HISTORY_SIZE = 150
        private const val MAX_DEDUPE_SIZE = 200
        private val lock = Any()
        private val buffer = ArrayDeque<NotificationSnapshot>(MAX_BUFFER_SIZE)
        private val historyBuffer = ArrayDeque<NotificationSnapshot>(MAX_HISTORY_SIZE)
        private val replyHandles = ConcurrentHashMap<String, ReplyActionHandle>()
        private val dedupeLock = Any()
        private val recentDedupeQueue = ArrayDeque<String>(MAX_DEDUPE_SIZE)
        private val recentDedupeSet = HashSet<String>(MAX_DEDUPE_SIZE)

        @Volatile
        private var instanceRef: WeakReference<PhoneAgentNotificationListener>? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        fun componentName(context: Context): ComponentName =
            ComponentName(context, PhoneAgentNotificationListener::class.java)

        fun getRecentNotifications(limit: Int = 15, excludedApps: Set<String> = emptySet()): List<NotificationSnapshot> {
            if (limit <= 0) return emptyList()
            synchronized(lock) {
                return buffer.asReversed()
                    .filterNot { isPackageExcluded(it.packageName, it.appLabel, excludedApps) }
                    .take(limit)
            }
        }

        fun getNotificationHistory(limit: Int = 60, excludedApps: Set<String> = emptySet()): List<NotificationSnapshot> {
            if (limit <= 0) return emptyList()
            synchronized(lock) {
                val combined = (buffer + historyBuffer)
                    .distinctBy { "${it.key}|${it.postTimeMs}" }
                    .sortedByDescending { it.postTimeMs }
                    .filterNot { isPackageExcluded(it.packageName, it.appLabel, excludedApps) }
                return combined.take(limit)
            }
        }

        fun isPackageExcluded(packageName: String, appLabel: String, excludedApps: Set<String>): Boolean {
            if (excludedApps.isEmpty()) return false
            val pkg = packageName.trim().lowercase()
            val lbl = appLabel.trim().lowercase()
            return excludedApps.any { ex ->
                val clean = ex.trim().lowercase()
                clean.isNotEmpty() && (pkg == clean || lbl == clean || pkg.contains(clean))
            }
        }

        fun isUrgentNotification(snapshot: NotificationSnapshot, vipNames: Set<String> = emptySet()): Boolean {
            val hay = "${snapshot.title} ${snapshot.text}".lowercase()
            val urgentKeywords = listOf(
                "urgent", "emergency", "911", "112", "otp", "verification code",
                "two-factor", "security alert", "flight", "boarding", "gate ",
                "arrived", "delivered", "out for delivery", "picked up", "pickup",
                "missed call", "incoming call", "acil", "kod", "teslimat",
            )
            if (urgentKeywords.any { hay.contains(it) }) return true
            if (vipNames.any { vip -> vip.isNotBlank() && hay.contains(vip.trim().lowercase()) }) return true
            return snapshot.canReply && (hay.contains("?") || hay.contains("now") || hay.contains("please"))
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
