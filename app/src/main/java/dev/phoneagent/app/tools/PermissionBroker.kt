package dev.phoneagent.app.tools

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.phoneagent.app.MainActivity
import dev.phoneagent.app.PhoneAgentApplication
import dev.phoneagent.app.service.PhoneAgentAccessibilityService
import dev.phoneagent.app.service.PhoneAgentNotificationListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class SpecialPermissionKind {
    WRITE_SETTINGS,
    NOTIFICATION_POLICY,
    ACCESSIBILITY,
    NOTIFICATION_LISTENER,
    SHIZUKU,
    OVERLAY,
}

data class PermissionPromptRequest(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val rationale: String,
    val runtimePermissions: List<String> = emptyList(),
    val specialPermission: SpecialPermissionKind? = null,
)

data class PermissionStatusSummary(
    val runtimeGranted: Int,
    val runtimeTotal: Int,
    val canWriteSettings: Boolean,
    val canNotificationPolicy: Boolean,
    val canDrawOverlays: Boolean,
    val notificationListenerEnabled: Boolean,
    val accessibilityEnabled: Boolean,
) {
    val totalGranted: Int
        get() = runtimeGranted +
            listOf(
                canWriteSettings,
                canNotificationPolicy,
                canDrawOverlays,
                notificationListenerEnabled,
                accessibilityEnabled,
            ).count { it }

    val totalCount: Int
        get() = runtimeTotal + 5
}

class PermissionBroker(private val context: Context) {
    private val _pendingPrompts = MutableStateFlow<List<PermissionPromptRequest>>(emptyList())
    val pendingPrompts: StateFlow<List<PermissionPromptRequest>> = _pendingPrompts.asStateFlow()

    private val waiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    fun hasPermission(permission: String): Boolean {
        if (permission == android.Manifest.permission.POST_NOTIFICATIONS &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        ) {
            return true
        }
        return ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun canWriteSettings(): Boolean = Settings.System.canWrite(context)

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun canAccessNotificationPolicy(): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        return nm?.isNotificationPolicyAccessGranted == true
    }

    fun allRuntimePermissions(): List<String> = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.READ_MEDIA_IMAGES)
            add(Manifest.permission.READ_MEDIA_VIDEO)
            add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        add(Manifest.permission.READ_CONTACTS)
        add(Manifest.permission.READ_CALENDAR)
        add(Manifest.permission.WRITE_CALENDAR)
        add(Manifest.permission.CALL_PHONE)
        add(Manifest.permission.ANSWER_PHONE_CALLS)
        add(Manifest.permission.READ_CALL_LOG)
        add(Manifest.permission.SEND_SMS)
        add(Manifest.permission.READ_SMS)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            add(Manifest.permission.ACTIVITY_RECOGNITION)
        }
    }

    fun missingRuntimePermissions(): List<String> =
        allRuntimePermissions().filter { !hasPermission(it) }

    fun inspectStatusSummary(): PermissionStatusSummary {
        val allRuntime = allRuntimePermissions()
        val grantedCount = allRuntime.count { hasPermission(it) }
        return PermissionStatusSummary(
            runtimeGranted = grantedCount,
            runtimeTotal = allRuntime.size,
            canWriteSettings = canWriteSettings(),
            canNotificationPolicy = canAccessNotificationPolicy(),
            canDrawOverlays = canDrawOverlays(),
            notificationListenerEnabled = PhoneAgentNotificationListener.isConnected.value,
            accessibilityEnabled = PhoneAgentAccessibilityService.isServiceConnected(),
        )
    }

    suspend fun requestRuntimePermissions(
        permissions: List<String>,
        title: String,
        rationale: String,
        timeoutMs: Long = 90_000L,
    ): Boolean {
        val missing = permissions.filter { !hasPermission(it) }
        if (missing.isEmpty()) return true

        val request = PermissionPromptRequest(
            title = title,
            rationale = rationale,
            runtimePermissions = missing,
        )
        return enqueueAndAwait(request, timeoutMs)
    }

    suspend fun requestSpecialPermission(
        kind: SpecialPermissionKind,
        title: String,
        rationale: String,
        timeoutMs: Long = 90_000L,
    ): Boolean {
        val request = PermissionPromptRequest(
            title = title,
            rationale = rationale,
            specialPermission = kind,
        )
        return enqueueAndAwait(request, timeoutMs)
    }

    fun resolve(requestId: String, granted: Boolean) {
        _pendingPrompts.value = _pendingPrompts.value.filterNot { it.id == requestId }
        waiters.remove(requestId)?.complete(granted)
    }

    private suspend fun enqueueAndAwait(
        request: PermissionPromptRequest,
        timeoutMs: Long,
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        waiters[request.id] = deferred
        _pendingPrompts.value = _pendingPrompts.value + request
        val inForeground = (context.applicationContext as? PhoneAgentApplication)?.isAppInForeground ?: true
        if (!inForeground) {
            postPermissionNotification(request)
        }
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        if (!result) {
            _pendingPrompts.value = _pendingPrompts.value.filterNot { it.id == request.id }
            waiters.remove(request.id)
        }
        return result
    }

    private fun postPermissionNotification(request: PermissionPromptRequest) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(PERM_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        PERM_CHANNEL_ID,
                        "PhoneAgent Action Prompts",
                        NotificationManager.IMPORTANCE_HIGH,
                    )
                )
            }
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pi = PendingIntent.getActivity(
                context,
                request.id.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(context, PERM_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("PhoneAgent needs permission: ${request.title}")
                .setContentText(request.rationale)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(request.id.hashCode(), notif)
        }
    }

    private companion object {
        const val PERM_CHANNEL_ID = "phoneagent_prompts"
    }
}
