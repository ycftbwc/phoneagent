package dev.phoneagent.app.voice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import dev.phoneagent.app.tools.ScreenBitmapUtils
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

class VoiceCameraStreamer(private val context: Context) {
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var lastFrameSentMs = 0L

    @Volatile
    private var activeCamera: Camera? = null

    fun start(
        lifecycleOwner: LifecycleOwner,
        useFrontCamera: Boolean,
        torchEnabled: Boolean,
        onFrameJpeg: (ByteArray) -> Unit,
        onError: (String) -> Unit,
    ) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val provider = future.get()
                provider.unbindAll()

                val selector = if (useFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(analysisExecutor) { image ->
                    try {
                        val now = System.currentTimeMillis()
                        if (now - lastFrameSentMs >= 1100L) {
                            lastFrameSentMs = now
                            imageProxyToJpeg(image)?.let { bytes ->
                                onFrameJpeg(bytes)
                            }
                        }
                    } finally {
                        image.close()
                    }
                }

                val camera = provider.bindToLifecycle(lifecycleOwner, selector, analysis)
                activeCamera = camera
                if (!useFrontCamera && camera.cameraInfo.hasFlashUnit()) {
                    camera.cameraControl.enableTorch(torchEnabled)
                }
            }.onFailure { err ->
                onError(err.message ?: "Camera start failed")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun setTorch(enabled: Boolean) {
        runCatching {
            val cam = activeCamera ?: return
            if (cam.cameraInfo.hasFlashUnit()) {
                cam.cameraControl.enableTorch(enabled)
            }
        }
    }

    fun stop() {
        runCatching {
            activeCamera?.cameraControl?.enableTorch(false)
            activeCamera = null
            ProcessCameraProvider.getInstance(context).get().unbindAll()
        }
    }

    fun shutdown() {
        stop()
        runCatching { analysisExecutor.shutdown() }
    }

    private fun imageProxyToJpeg(image: ImageProxy): ByteArray? {
        val rawJpeg = when (image.format) {
            ImageFormat.JPEG -> {
                val buf = image.planes[0].buffer
                ByteArray(buf.remaining()).also { buf.get(it) }
            }

            ImageFormat.YUV_420_888 -> yuvToJpeg(image)
            else -> return null
        } ?: return null

        val bmp = BitmapFactory.decodeByteArray(rawJpeg, 0, rawJpeg.size) ?: return null
        val rotation = image.imageInfo.rotationDegrees
        val rotated = if (rotation != 0) {
            val m = Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also {
                if (it !== bmp) bmp.recycle()
            }
        } else {
            bmp
        }
        return ScreenBitmapUtils.bitmapToScaledJpeg(rotated, maxDim = 768, quality = 70, recycleInput = true)
    }

    private fun yuvToJpeg(image: ImageProxy): ByteArray? {
        val yBuffer = image.planes[0].buffer
        val uBuffer = image.planes[1].buffer
        val vBuffer = image.planes[2].buffer
        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()
        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuffer.get(nv21, 0, ySize)
        vBuffer.get(nv21, ySize, vSize)
        uBuffer.get(nv21, ySize + vSize, uSize)
        val yuv = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuv.compressToJpeg(Rect(0, 0, image.width, image.height), 80, out)
        return out.toByteArray()
    }
}
