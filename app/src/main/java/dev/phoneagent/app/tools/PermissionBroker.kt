package dev.phoneagent.app.tools

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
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
}

data class PermissionPromptRequest(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val rationale: String,
    val runtimePermissions: List<String> = emptyList(),
    val specialPermission: SpecialPermissionKind? = null,
)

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
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        if (!result) {
            _pendingPrompts.value = _pendingPrompts.value.filterNot { it.id == request.id }
            waiters.remove(request.id)
        }
        return result
    }
}
