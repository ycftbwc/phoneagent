package dev.phoneagent.app.privilege

import android.content.Context
import dev.phoneagent.app.data.PrivilegePreference
import dev.phoneagent.app.shizuku.ExecResult
import dev.phoneagent.app.shizuku.ShizukuController
import dev.phoneagent.app.shizuku.ShizukuStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PrivilegeBackend {
    SHIZUKU,
    ROOT,
    NONE,
}

data class PrivilegeSnapshot(
    val activeBackend: PrivilegeBackend,
    val shizuku: ShizukuStatus,
    val root: RootStatus,
    val identityLabel: String,
)

class CommandExecutor(
    context: Context,
    private val shizukuController: ShizukuController,
    private val rootController: RootController,
) {
    @Suppress("unused")
    private val appContext = context.applicationContext

    private val _status = MutableStateFlow(
        PrivilegeSnapshot(
            activeBackend = PrivilegeBackend.NONE,
            shizuku = shizukuController.status.value,
            root = rootController.status.value,
            identityLabel = "Native Android (unprivileged)",
        )
    )
    val status: StateFlow<PrivilegeSnapshot> = _status.asStateFlow()

    fun resolveBackend(preference: PrivilegePreference): PrivilegeBackend {
        val shizuku = shizukuController.status.value
        val root = rootController.status.value
        val shizukuReady = shizuku.running && shizuku.permissionGranted
        val rootReady = root.available

        return when (preference) {
            PrivilegePreference.AUTO_SHIZUKU_FIRST -> when {
                shizukuReady -> PrivilegeBackend.SHIZUKU
                rootReady -> PrivilegeBackend.ROOT
                else -> PrivilegeBackend.NONE
            }

            PrivilegePreference.AUTO_ROOT_FIRST -> when {
                rootReady -> PrivilegeBackend.ROOT
                shizukuReady -> PrivilegeBackend.SHIZUKU
                else -> PrivilegeBackend.NONE
            }

            PrivilegePreference.SHIZUKU_ONLY ->
                if (shizukuReady) PrivilegeBackend.SHIZUKU else PrivilegeBackend.NONE

            PrivilegePreference.ROOT_ONLY ->
                if (rootReady) PrivilegeBackend.ROOT else PrivilegeBackend.NONE

            PrivilegePreference.NATIVE_ONLY ->
                PrivilegeBackend.NONE
        }
    }

    suspend fun refresh(preference: PrivilegePreference, probeRoot: Boolean = false) {
        shizukuController.refreshStatus()
        val shizukuAfterRefresh = shizukuController.status.value
        if (shizukuAfterRefresh.running &&
            shizukuAfterRefresh.permissionGranted &&
            !shizukuAfterRefresh.serviceBound
        ) {
            shizukuController.bindServiceIfPermitted()
        }

        val root = rootController.probeRoot(runIdCheck = probeRoot)
        val shizuku = shizukuController.status.value
        val backend = resolveBackend(preference)

        _status.value = PrivilegeSnapshot(
            activeBackend = backend,
            shizuku = shizuku,
            root = root,
            identityLabel = buildIdentityLabel(backend, shizuku, root),
        )
    }

    suspend fun exec(
        command: String,
        preference: PrivilegePreference,
        timeoutMs: Long = 15_000L,
    ): Pair<PrivilegeBackend, ExecResult> {
        shizukuController.refreshStatus()
        val backend = resolveBackend(preference)
        val result = when (backend) {
            PrivilegeBackend.SHIZUKU -> shizukuController.exec(command, timeoutMs)
            PrivilegeBackend.ROOT -> rootController.exec(command, timeoutMs)
            PrivilegeBackend.NONE -> ExecResult(
                exitCode = 126,
                stdout = "",
                stderr = "No privileged backend available for preference ${preference.name}",
                durationMs = 0L,
            )
        }
        return backend to result
    }

    suspend fun captureScreenJpeg(
        preference: PrivilegePreference,
        maxDim: Int = 1024,
        quality: Int = 72,
    ): Pair<PrivilegeBackend, ByteArray?> {
        shizukuController.refreshStatus()
        val backend = resolveBackend(preference)
        val bytes = when (backend) {
            PrivilegeBackend.SHIZUKU -> shizukuController.captureScreenJpeg(maxDim, quality)
            PrivilegeBackend.ROOT -> rootController.captureScreenJpeg(maxDim, quality)
            PrivilegeBackend.NONE -> null
        }
        return backend to bytes
    }

    private fun buildIdentityLabel(
        backend: PrivilegeBackend,
        shizuku: ShizukuStatus,
        root: RootStatus,
    ): String {
        return when (backend) {
            PrivilegeBackend.SHIZUKU -> {
                shizuku.identity ?: "Shizuku (binding)"
            }

            PrivilegeBackend.ROOT -> {
                val flavor = root.flavor ?: "su"
                if (root.verified) "root ($flavor)" else "su ($flavor, unverified)"
            }

            PrivilegeBackend.NONE -> "Native Android (unprivileged)"
        }
    }
}
