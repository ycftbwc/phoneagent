package dev.phoneagent.app.shizuku

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Process
import androidx.annotation.Keep
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.system.exitProcess

@Keep
class PrivilegedUserService : IPhoneAgentService.Stub() {

    override fun execCommand(command: String, timeoutMs: Long): ExecResult {
        val clampedTimeoutMs = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        val startNanos = System.nanoTime()
        var process: java.lang.Process? = null

        return try {
            process = ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(false)
                .start()

            val stdoutResult = StreamCapture(process.inputStream)
            val stderrResult = StreamCapture(process.errorStream)

            val stdoutThread = Thread(stdoutResult, "pa-shizuku-stdout").apply {
                isDaemon = true
                start()
            }
            val stderrThread = Thread(stderrResult, "pa-shizuku-stderr").apply {
                isDaemon = true
                start()
            }

            val finished = process.waitFor(clampedTimeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                stdoutThread.join(JOIN_TIMEOUT_ON_KILL_MS)
                stderrThread.join(JOIN_TIMEOUT_ON_KILL_MS)
                val durationMs = (System.nanoTime() - startNanos) / 1_000_000L
                val rawErr = stderrResult.text()
                val timeoutNote = "Command timed out after ${clampedTimeoutMs}ms"
                val combinedErr = if (rawErr.isBlank()) timeoutNote else "$rawErr\n$timeoutNote"
                ExecResult(
                    exitCode = EXIT_TIMEOUT,
                    stdout = stdoutResult.text(),
                    stderr = combinedErr,
                    durationMs = durationMs,
                    truncated = stdoutResult.truncated || stderrResult.truncated,
                )
            } else {
                stdoutThread.join(JOIN_TIMEOUT_MS)
                stderrThread.join(JOIN_TIMEOUT_MS)
                val durationMs = (System.nanoTime() - startNanos) / 1_000_000L
                ExecResult(
                    exitCode = process.exitValue(),
                    stdout = stdoutResult.text(),
                    stderr = stderrResult.text(),
                    durationMs = durationMs,
                    truncated = stdoutResult.truncated || stderrResult.truncated,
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

    override fun getUid(): Int = Process.myUid()

    override fun getPrivilegeIdentity(): String {
        return when (val currentUid = Process.myUid()) {
            0 -> "root (uid=0)"
            2000 -> "shell (uid=2000)"
            else -> "uid=$currentUid"
        }
    }

    override fun captureScreenJpeg(maxDim: Int, quality: Int): ByteArray? {
        var process: java.lang.Process? = null
        return try {
            process = ProcessBuilder("/system/bin/screencap", "-p").start()
            val rawPng = readBoundedBytes(process.inputStream, MAX_SCREENSHOT_BYTES)
            process.waitFor(5_000L, TimeUnit.MILLISECONDS)
            if (rawPng.isEmpty()) return null
            val decoded = BitmapFactory.decodeByteArray(rawPng, 0, rawPng.size) ?: return null
            encodeBitmapToScaledJpeg(decoded, maxDim.coerceIn(320, 1920), quality.coerceIn(40, 95))
        } catch (_: Throwable) {
            process?.destroyForcibly()
            null
        }
    }

    private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        stream.use { input ->
            while (out.size() < maxBytes) {
                val read = input.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                if (read <= 0) break
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun encodeBitmapToScaledJpeg(bitmap: Bitmap, maxDim: Int, quality: Int): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val scaled = if (w > maxDim || h > maxDim) {
            val scale = maxDim.toFloat() / maxOf(w, h).toFloat()
            val nw = (w * scale).roundToInt().coerceAtLeast(1)
            val nh = (h * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, nw, nh, true).also {
                if (it !== bitmap) bitmap.recycle()
            }
        } else {
            bitmap
        }
        return try {
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            baos.toByteArray()
        } finally {
            scaled.recycle()
        }
    }

    override fun destroy() {
        exitProcess(0)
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
        private const val MAX_OUTPUT_BYTES = 64 * 1024
        private const val MAX_SCREENSHOT_BYTES = 16 * 1024 * 1024
        private const val MIN_TIMEOUT_MS = 500L
        private const val MAX_TIMEOUT_MS = 120_000L
        private const val JOIN_TIMEOUT_MS = 2_000L
        private const val JOIN_TIMEOUT_ON_KILL_MS = 500L
        private const val EXIT_TIMEOUT = 124
    }
}
