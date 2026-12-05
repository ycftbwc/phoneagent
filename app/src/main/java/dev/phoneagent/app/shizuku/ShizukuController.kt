package dev.phoneagent.app.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import dev.phoneagent.app.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean

data class ShizukuStatus(
    val available: Boolean,
    val running: Boolean,
    val permissionGranted: Boolean,
    val serviceBound: Boolean,
    val uid: Int?,
    val identity: String?,
    val version: Int?,
)

class ShizukuController(context: Context) {

    private val appContext = context.applicationContext
    private val initialized = AtomicBoolean(false)
    private val bindRequested = AtomicBoolean(false)

    @Volatile
    private var service: IPhoneAgentService? = null

    @Volatile
    private var cachedUid: Int? = null

    @Volatile
    private var cachedIdentity: String? = null

    @Volatile
    private var pendingBindDeferred: CompletableDeferred<IPhoneAgentService?>? = null

    private val _status = MutableStateFlow(
        ShizukuStatus(
            available = false,
            running = false,
            permissionGranted = false,
            serviceBound = false,
            uid = null,
            identity = null,
            version = null,
        )
    )
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(appContext.packageName, PrivilegedUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("privileged_service")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
            .tag("phoneagent_privileged")
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            bindRequested.set(false)
            val svc = if (binder != null && binder.pingBinder()) {
                IPhoneAgentService.Stub.asInterface(binder)
            } else {
                null
            }
            service = svc
            if (svc != null) {
                try {
                    cachedUid = svc.uid
                    cachedIdentity = svc.privilegeIdentity
                } catch (_: Throwable) {
                    cachedUid = null
                    cachedIdentity = null
                }
            } else {
                cachedUid = null
                cachedIdentity = null
            }
            pendingBindDeferred?.complete(svc)
            pendingBindDeferred = null
            refreshStatus()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bindRequested.set(false)
            service = null
            cachedUid = null
            cachedIdentity = null
            pendingBindDeferred?.complete(null)
            pendingBindDeferred = null
            refreshStatus()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshStatus()
        bindServiceIfPermitted()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        bindRequested.set(false)
        service = null
        cachedUid = null
        cachedIdentity = null
        pendingBindDeferred?.complete(null)
        pendingBindDeferred = null
        refreshStatus()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE_SHIZUKU) {
                refreshStatus()
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    bindServiceIfPermitted()
                }
            }
        }

    fun initialize() {
        if (!initialized.compareAndSet(false, true)) {
            refreshStatus()
            return
        }
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        refreshStatus()
        bindServiceIfPermitted()
    }

    fun refreshStatus() {
        val running = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }

        val available = running || isShizukuManagerInstalled()

        val version = if (running) {
            try {
                Shizuku.getVersion()
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }

        val permissionGranted = if (running) {
            try {
                !Shizuku.isPreV11() &&
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }

        val boundService = service
        val serviceBound = running && boundService != null && try {
            boundService.asBinder().isBinderAlive
        } catch (_: Throwable) {
            false
        }

        if (!serviceBound) {
            if (!running) {
                service = null
            }
            cachedUid = null
            cachedIdentity = null
        }

        _status.value = ShizukuStatus(
            available = available,
            running = running,
            permissionGranted = permissionGranted,
            serviceBound = serviceBound,
            uid = if (serviceBound) cachedUid else null,
            identity = if (serviceBound) cachedIdentity else null,
            version = version,
        )
    }

    fun requestPermission() {
        try {
            if (!Shizuku.pingBinder()) return
            if (Shizuku.isPreV11()) return
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
            } else {
                bindServiceIfPermitted()
            }
        } catch (_: Throwable) {
            refreshStatus()
        }
    }

    fun bindServiceIfPermitted() {
        try {
            if (!Shizuku.pingBinder()) return
            if (Shizuku.isPreV11()) return
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return

            val current = service
            if (current != null && current.asBinder().isBinderAlive) {
                return
            }
            if (!bindRequested.compareAndSet(false, true)) {
                return
            }
            if (pendingBindDeferred == null || pendingBindDeferred?.isCompleted == true) {
                pendingBindDeferred = CompletableDeferred()
            }
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (_: Throwable) {
            bindRequested.set(false)
            pendingBindDeferred?.complete(null)
            pendingBindDeferred = null
        }
    }

    fun unbind() {
        bindRequested.set(false)
        try {
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
        } catch (_: Throwable) {
        } finally {
            service = null
            cachedUid = null
            cachedIdentity = null
            pendingBindDeferred?.complete(null)
            pendingBindDeferred = null
            refreshStatus()
        }
    }

    suspend fun exec(command: String, timeoutMs: Long = 15_000L): ExecResult =
        withContext(Dispatchers.IO) {
            val running = try {
                Shizuku.pingBinder()
            } catch (_: Throwable) {
                false
            }
            if (!running) {
                refreshStatus()
                return@withContext ExecResult(
                    exitCode = 1,
                    stdout = "",
                    stderr = "Shizuku service is not running",
                    durationMs = 0L,
                )
            }

            val granted = try {
                !Shizuku.isPreV11() &&
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
            if (!granted) {
                refreshStatus()
                return@withContext ExecResult(
                    exitCode = 1,
                    stdout = "",
                    stderr = "Shizuku permission is not granted",
                    durationMs = 0L,
                )
            }

            var svc = service?.takeIf {
                try {
                    it.asBinder().isBinderAlive
                } catch (_: Throwable) {
                    false
                }
            }

            if (svc == null) {
                bindServiceIfPermitted()
                val deferred = pendingBindDeferred
                if (deferred != null) {
                    svc = withTimeoutOrNull(BIND_WAIT_TIMEOUT_MS) {
                        deferred.await()
                    }
                }
            }

            if (svc == null) {
                refreshStatus()
                return@withContext ExecResult(
                    exitCode = 1,
                    stdout = "",
                    stderr = "Failed to bind Shizuku PrivilegedUserService",
                    durationMs = 0L,
                )
            }

            return@withContext try {
                svc.execCommand(command, timeoutMs)
            } catch (t: Throwable) {
                service = null
                refreshStatus()
                ExecResult(
                    exitCode = 1,
                    stdout = "",
                    stderr = t.message ?: t.javaClass.simpleName,
                    durationMs = 0L,
                )
            }
        }

    suspend fun captureScreenJpeg(maxDim: Int = 1024, quality: Int = 72): ByteArray? =
        withContext(Dispatchers.IO) {
            val svc = ensureBoundService() ?: return@withContext null
            try {
                svc.captureScreenJpeg(maxDim, quality)
            } catch (_: Throwable) {
                service = null
                refreshStatus()
                null
            }
        }

    private suspend fun ensureBoundService(): IPhoneAgentService? {
        val running = try { Shizuku.pingBinder() } catch (_: Throwable) { false }
        if (!running) return null
        val granted = try {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) { false }
        if (!granted) return null
        var svc = service?.takeIf {
            try { it.asBinder().isBinderAlive } catch (_: Throwable) { false }
        }
        if (svc == null) {
            bindServiceIfPermitted()
            val deferred = pendingBindDeferred
            if (deferred != null) {
                svc = withTimeoutOrNull(BIND_WAIT_TIMEOUT_MS) { deferred.await() }
            }
        }
        return svc
    }

    private fun isShizukuManagerInstalled(): Boolean {
        return try {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        private const val REQUEST_CODE_SHIZUKU = 4101
        private const val BIND_WAIT_TIMEOUT_MS = 3_000L
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }
}
