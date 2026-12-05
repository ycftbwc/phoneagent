package dev.phoneagent.app.tools

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.privilege.PrivilegeBackend
import dev.phoneagent.app.service.PhoneAgentAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

data class ScreenCaptureResult(
    val ok: Boolean,
    val jpegBytes: ByteArray? = null,
    val source: String = "None",
    val error: String? = null,
)

class ScreenCaptureManager(
    private val context: Context,
    private val commandExecutor: CommandExecutor,
    private val settingsProvider: () -> AgentSettings,
) {
    private val projectionManager =
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

    @Volatile
    private var mediaProjection: MediaProjection? = null

    @Volatile
    private var virtualDisplay: VirtualDisplay? = null

    @Volatile
    private var imageReader: ImageReader? = null

    private val projectionActive = AtomicBoolean(false)

    val isMediaProjectionActive: Boolean
        get() = projectionActive.get() && mediaProjection != null

    fun createScreenCaptureIntent(): Intent = projectionManager.createScreenCaptureIntent()

    fun hasZeroPromptCapture(): Boolean {
        val backend = commandExecutor.resolveBackend(settingsProvider().privilegePreference)
        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && PhoneAgentAccessibilityService.isServiceConnected()) {
            return true
        }
        return isMediaProjectionActive
    }

    fun attachMediaProjection(resultCode: Int, data: Intent): Boolean {
        releaseMediaProjection()
        return try {
            val proj = projectionManager.getMediaProjection(resultCode, data) ?: return false
            val metrics = context.resources.displayMetrics
            val maxSide = 960
            val scale = minOf(1f, maxSide.toFloat() / maxOf(metrics.widthPixels, metrics.heightPixels).toFloat())
            val width = (metrics.widthPixels * scale).toInt().coerceAtLeast(360)
            val height = (metrics.heightPixels * scale).toInt().coerceAtLeast(360)
            val density = metrics.densityDpi

            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            proj.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        releaseMediaProjection()
                    }
                },
                Handler(Looper.getMainLooper())
            )
            val vd = proj.createVirtualDisplay(
                "PhoneAgentScreen",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                null,
            )
            mediaProjection = proj
            imageReader = reader
            virtualDisplay = vd
            projectionActive.set(true)
            true
        } catch (_: Throwable) {
            releaseMediaProjection()
            false
        }
    }

    fun releaseMediaProjection() {
        projectionActive.set(false)
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { mediaProjection?.stop() }
        virtualDisplay = null
        imageReader = null
        mediaProjection = null
    }

    suspend fun captureOnce(maxDim: Int = 1024, quality: Int = 70): ScreenCaptureResult {
        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            val (used, bytes) = commandExecutor.captureScreenJpeg(pref, maxDim, quality)
            if (bytes != null && bytes.isNotEmpty()) {
                return ScreenCaptureResult(ok = true, jpegBytes = bytes, source = used.name)
            }
        }

        val a11y = PhoneAgentAccessibilityService.instance
        if (a11y != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bytes = a11y.captureScreenshotJpeg(maxDim, quality)
            if (bytes != null && bytes.isNotEmpty()) {
                return ScreenCaptureResult(ok = true, jpegBytes = bytes, source = "Accessibility")
            }
        }

        val projBytes = captureFromMediaProjection(maxDim, quality)
        if (projBytes != null && projBytes.isNotEmpty()) {
            return ScreenCaptureResult(ok = true, jpegBytes = projBytes, source = "MediaProjection")
        }

        return ScreenCaptureResult(
            ok = false,
            error = "No screen capture source active. Enable Shizuku/Root, Accessibility Service, or tap Share Screen in Voice mode.",
        )
    }

    private suspend fun captureFromMediaProjection(maxDim: Int, quality: Int): ByteArray? =
        withContext(Dispatchers.Default) {
            val reader = imageReader ?: return@withContext null
            val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@withContext null
            try {
                val planes = image.planes
                if (planes.isEmpty()) return@withContext null
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val rowPadding = rowStride - pixelStride * image.width
                val bitmapWidth = image.width + rowPadding / pixelStride
                val rawBitmap = Bitmap.createBitmap(bitmapWidth, image.height, Bitmap.Config.ARGB_8888)
                rawBitmap.copyPixelsFromBuffer(buffer)
                val cropped = if (bitmapWidth != image.width) {
                    Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height).also {
                        rawBitmap.recycle()
                    }
                } else {
                    rawBitmap
                }
                ScreenBitmapUtils.bitmapToScaledJpeg(cropped, maxDim, quality)
            } catch (_: Throwable) {
                null
            } finally {
                image.close()
            }
        }
}
