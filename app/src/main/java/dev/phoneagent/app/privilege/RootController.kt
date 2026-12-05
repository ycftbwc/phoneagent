package dev.phoneagent.app.privilege

import android.content.Context
import dev.phoneagent.app.shizuku.ExecResult
import dev.phoneagent.app.tools.ScreenBitmapUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

data class RootStatus(
    val available: Boolean,
    val suPath: String?,
    val flavor: String?,
    val verified: Boolean,
)

class RootController(private val context: Context? = null) {

    private val appContext = context?.applicationContext

    private val _status = MutableStateFlow(
        RootStatus(
            available = false,
            suPath = null,
            flavor = null,
            verified = false,
        )
    )
    val status: StateFlow<RootStatus> = _status.asStateFlow()

    suspend fun probeRoot(runIdCheck: Boolean = false): RootStatus =
        withContext(Dispatchers.IO) {
            val suPath = findSuBinary()
            val flavor = if (suPath != null) detectFlavor(suPath) else null
            var verified = _status.value.verified && suPath != null && suPath == _status.value.suPath

            if (runIdCheck && suPath != null) {
                val idResult = execInternal(suPath, "id", ROOT_PROBE_TIMEOUT_MS)
                verified = idResult.exitCode == 0 && idResult.stdout.contains("uid=0")
            } else if (suPath == null) {
                verified = false
            }

            val next = RootStatus(
                available = suPath != null,
                suPath = suPath,
                flavor = flavor,
                verified = verified,
            )
            _status.value = next
            next
        }

    suspend fun exec(command: String, timeoutMs: Long = 15_000L): ExecResult =
        withContext(Dispatchers.IO) {
            val suPath = _status.value.suPath ?: findSuBinary()
            if (suPath == null) {
                return@withContext ExecResult(
                    exitCode = 127,
                    stdout = "",
                    stderr = "su binary not found",
                    durationMs = 0L,
                )
            }
            execInternal(suPath, command, timeoutMs)
        }

    private fun execInternal(suPath: String, command: String, timeoutMs: Long): ExecResult {
        val clampedTimeoutMs = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        val startNanos = System.nanoTime()
        var process: Process? = null

        return try {
            process = ProcessBuilder(suPath, "-c", command)
                .redirectErrorStream(false)
                .start()

            val stdoutCapture = StreamCapture(process.inputStream)
            val stderrCapture = StreamCapture(process.errorStream)

            val stdoutThread = Thread(stdoutCapture, "pa-root-stdout").apply {
                isDaemon = true
                start()
            }
            val stderrThread = Thread(stderrCapture, "pa-root-stderr").apply {
                isDaemon = true
                start()
            }

            val finished = process.waitFor(clampedTimeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                stdoutThread.join(JOIN_TIMEOUT_ON_KILL_MS)
                stderrThread.join(JOIN_TIMEOUT_ON_KILL_MS)
                val durationMs = (System.nanoTime() - startNanos) / 1_000_000L
                val rawErr = stderrCapture.text()
                val timeoutNote = "Command timed out after ${clampedTimeoutMs}ms"
                val combinedErr = if (rawErr.isBlank()) timeoutNote else "$rawErr\n$timeoutNote"
                ExecResult(
                    exitCode = EXIT_TIMEOUT,
                    stdout = stdoutCapture.text(),
                    stderr = combinedErr,
                    durationMs = durationMs,
                    truncated = stdoutCapture.truncated || stderrCapture.truncated,
                )
            } else {
                stdoutThread.join(JOIN_TIMEOUT_MS)
                stderrThread.join(JOIN_TIMEOUT_MS)
                val durationMs = (System.nanoTime() - startNanos) / 1_000_000L
                ExecResult(
                    exitCode = process.exitValue(),
                    stdout = stdoutCapture.text(),
                    stderr = stderrCapture.text(),
                    durationMs = durationMs,
                    truncated = stdoutCapture.truncated || stderrCapture.truncated,
                )
            }
        } catch (t: Throwable) {
            process?.destroyForcibly()
            val durationMs = (System.nanoTime() - startNanos) / 1_000_000L
            ExecResult(
                exitCode = 1,
                stdout = "",
                stderr = t.message ?: t.javaClass.simpleName,
                durationMs = durationMs,
                truncated = false,
            )
        }
    }

    suspend fun captureScreenJpeg(maxDim: Int = 1024, quality: Int = 72): ByteArray? =
        withContext(Dispatchers.IO) {
            val suPath = _status.value.suPath ?: findSuBinary() ?: return@withContext null
            var process: Process? = null
            try {
                process = ProcessBuilder(suPath, "-c", "/system/bin/screencap -p")
                    .redirectErrorStream(false)
                    .start()
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                val maxBytes = 16 * 1024 * 1024
                process.inputStream.use { stream ->
                    while (out.size() < maxBytes) {
                        val read = stream.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                        if (read <= 0) break
                        out.write(buf, 0, read)
                    }
                }
                process.waitFor(5_000L, TimeUnit.MILLISECONDS)
                ScreenBitmapUtils.pngBytesToScaledJpeg(out.toByteArray(), maxDim, quality)
            } catch (_: Throwable) {
                process?.destroyForcibly()
                null
            }
        }

    private fun findSuBinary(): String? {
        for (path in COMMON_SU_PATHS) {
            if (isExecutableSu(path)) return path
        }
        val pathEnv = try {
            System.getenv("PATH")
        } catch (_: Throwable) {
            null
        }
        if (!pathEnv.isNullOrBlank()) {
            for (dir in pathEnv.split(':')) {
                if (dir.isBlank()) continue
                val candidate = File(dir, "su").absolutePath
                if (isExecutableSu(candidate)) return candidate
            }
        }
        return null
    }

    private fun isExecutableSu(path: String): Boolean {
        return try {
            val file = File(path)
            file.exists() && !file.isDirectory
        } catch (_: Throwable) {
            false
        }
    }

    private fun detectFlavor(suPath: String): String {
        return try {
            when {
                suPath.startsWith("/data/adb/ap") ||
                    pathExists("/data/adb/ap") ||
                    pathExists("/data/adb/apatch") ||
                    isPackageInstalled("me.bmax.apatch") -> "APatch"

                isPackageInstalled("com.rifsxd.ksunext") ||
                    pathExists("/data/adb/ksu/.next") -> "KernelSU Next"

                suPath.startsWith("/data/adb/ksu") ||
                    pathExists("/data/adb/ksu") ||
                    pathExists("/data/adb/ksud") ||
                    isPackageInstalled("me.weishu.kernelsu") -> "KernelSU"

                pathExists("/data/adb/magisk") ||
                    pathExists("/sbin/.magisk") ||
                    isPackageInstalled("com.topjohnwu.magisk") -> "Magisk"

                else -> "su"
            }
        } catch (_: Throwable) {
            "su"
        }
    }

    private fun pathExists(path: String): Boolean {
        return try {
            File(path).exists()
        } catch (_: Throwable) {
            false
        }
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        val pm = appContext?.packageManager ?: return false
        return try {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private class StreamCapture(private val input: InputStream) : Runnable {
        private val buffer = ByteArrayOutputStream()

        @Volatile
        var truncated: Boolean = false
            private set

        override fun run() {
            val chunk = ByteArray(4096)
            try {
                input.use { stream ->
                    while (true) {
                        val read = stream.read(chunk)
                        if (read <= 0) break
                        val remaining = MAX_OUTPUT_BYTES - buffer.size()
                        if (remaining > 0) {
                            val toWrite = minOf(read, remaining)
                            buffer.write(chunk, 0, toWrite)
                            if (read > remaining) {
                                truncated = true
                            }
                        } else {
                            truncated = true
                        }
                    }
                }
            } catch (_: Throwable) {
                // Stream closed on process termination
            }
        }

        fun text(): String = buffer.toString(Charsets.UTF_8.name())
    }

    companion object {
        private val COMMON_SU_PATHS = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
        )

        private const val MAX_OUTPUT_BYTES = 64 * 1024
        private const val MIN_TIMEOUT_MS = 500L
        private const val MAX_TIMEOUT_MS = 120_000L
        private const val ROOT_PROBE_TIMEOUT_MS = 5_000L
        private const val JOIN_TIMEOUT_MS = 2_000L
        private const val JOIN_TIMEOUT_ON_KILL_MS = 500L
        private const val EXIT_TIMEOUT = 124
    }
}
