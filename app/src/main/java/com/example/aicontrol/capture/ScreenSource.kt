package com.example.aicontrol.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.Image
import android.util.Base64
import com.example.aicontrol.core.Logger
import kotlin.math.max
import java.io.ByteArrayOutputStream

/** 一帧截图的结果。 */
sealed class CaptureOutcome {
    data class Success(
        val bitmap: Bitmap,
        val capturedAtMs: Long,
        val staleMs: Long
    ) : CaptureOutcome()

    data class Failed(val code: Int, val detail: String) : CaptureOutcome()
}

/** 截图源抽象：API30+ 用无障碍截图，API29 用 MediaProjection。 */
interface ScreenSource {
    val kind: String
    val ready: Boolean
    fun capture(): CaptureOutcome
    fun rebuild()
    fun release()
}

/** 错误码，与 docs/02 §15 对齐。 */
object CaptureErrorCodes {
    const val ERR_NOT_READY = 42
    const val ERR_NO_FRAME = 43
    const val ERR_CONSENT_DENIED = 44
    const val ERR_REVOKED = 45
    const val ERR_SECURE_WINDOW = 41
    const val ERR_RATE_LIMIT = 40
    const val ERR_BITMAP_NULL = 46
}

object ImageUtils {
    private const val TAG = "img"

    /** ImageReader 的 Image → Bitmap；处理 rowStride 补齐（否则图像斜切）。 */
    fun imageToBitmap(image: Image): Bitmap? {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val paddedWidth = image.width + rowPadding / pixelStride
        if (paddedWidth <= 0) return null
        val padded = runCatching {
            Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888).also {
                it.copyPixelsFromBuffer(plane.buffer)
            }
        }.getOrNull() ?: return null
        if (paddedWidth == image.width) return padded
        val cropped = runCatching { Bitmap.createBitmap(padded, 0, 0, image.width, image.height) }.getOrNull()
            ?: return padded
        runCatching { padded.recycle() }
        return cropped
    }

    fun toSoftware(src: Bitmap): Bitmap {
        if (src.config != Bitmap.Config.HARDWARE) return src
        return runCatching { src.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: src
    }

    fun downscale(src: Bitmap, maxSide: Int): Bitmap {
        val w = src.width
        val h = src.height
        val long = max(w, h)
        if (long <= maxSide || maxSide <= 0) return src
        val ratio = maxSide.toDouble() / long.toDouble()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        Logger.d(TAG, "downscale ${w}x$h -> ${nw}x${nh}")
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }

    fun encodeJpegBase64(bmp: Bitmap, quality: Int = 80): String? {
        val soft = toSoftware(bmp)
        val out = ByteArrayOutputStream()
        val ok = runCatching {
            soft.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 95), out)
        }.getOrDefault(false)
        if (!ok) return null
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun decodeBase64(b64: String): Bitmap? {
        val bytes = runCatching { Base64.decode(b64, Base64.NO_WRAP) }.getOrNull() ?: return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
}
