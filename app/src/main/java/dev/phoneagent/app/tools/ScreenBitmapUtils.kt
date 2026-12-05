package dev.phoneagent.app.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

object ScreenBitmapUtils {
    fun pngBytesToScaledJpeg(
        pngBytes: ByteArray,
        maxDim: Int = 1024,
        quality: Int = 72,
    ): ByteArray? {
        if (pngBytes.isEmpty()) return null
        val bitmap = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size) ?: return null
        return bitmapToScaledJpeg(bitmap, maxDim = maxDim, quality = quality)
    }

    fun bitmapToScaledJpeg(
        bitmap: Bitmap,
        maxDim: Int = 1024,
        quality: Int = 72,
        recycleInput: Boolean = true,
    ): ByteArray {
        val safeMaxDim = maxDim.coerceIn(320, 1920)
        val safeQuality = quality.coerceIn(40, 95)
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)

        val scaled = if (w > safeMaxDim || h > safeMaxDim) {
            val scale = safeMaxDim.toFloat() / maxOf(w, h).toFloat()
            val nw = (w * scale).roundToInt().coerceAtLeast(1)
            val nh = (h * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, nw, nh, true).also {
                if (recycleInput && it !== bitmap) bitmap.recycle()
            }
        } else {
            bitmap
        }

        return try {
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, safeQuality, baos)
            baos.toByteArray()
        } finally {
            if (recycleInput || scaled !== bitmap) {
                scaled.recycle()
            }
        }
    }
}
