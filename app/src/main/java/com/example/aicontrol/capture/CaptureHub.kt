package com.example.aicontrol.capture

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import com.example.aicontrol.core.Logger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 截图枢纽：统一「拿一帧」入口，屏蔽 API 版本差异。
 * - API30+ → [A11yScreenshotSource]（无障碍截图，免授权）
 * - API29  → [CaptureCoordinator.mpSource]（MediaProjection，需一次性系统录屏授权）
 * 另负责：黑屏（FLAG_SECURE）检测、帧新鲜度（staleMs）与自动重建。
 */
class CaptureHub(
    private val minIntervalMs: Long = 350L,
    private val maxStaleMs: Long = 1500L
) {
    private val sourceRef = AtomicBoolean(false)
    private val lastCaptureAt = AtomicLong(0L)
    private val lastRebuildAt = AtomicLong(0L)

    @Volatile
    var secureWindow: Boolean = false
        private set

    /** 当前图像空间/设备空间 比例，等于 图片宽 / 设备宽。 */
    @Volatile
    var scale: Double = 1.0

    @Volatile
    var deviceWidth: Int = 0

    @Volatile
    var deviceHeight: Int = 0

    @Volatile
    var imageWidth: Int = 0

    @Volatile
    var imageHeight: Int = 0

    val kind: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "a11y" else "media_projection"

    private fun source(): ScreenSource? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return A11yScreenshotSource.single(minIntervalMs)
        }
        val mp = CaptureCoordinator.mpSource
        if (mp != null) return mp
        return null
    }

    fun hasSource(): Boolean {
        val s = source()
        return s != null && s.ready
    }

    /** 取一帧；带节流与黑屏降级。 */
    fun capture(): CaptureOutcome {
        val src = source()
        if (src == null) {
            return CaptureOutcome.Failed(
                if (CaptureCoordinator.needsConsent) CaptureErrorCodes.ERR_NOT_READY
                else CaptureErrorCodes.ERR_NOT_READY,
                if (CaptureCoordinator.needsConsent) "等待系统录屏授权" else "截图源未就绪"
            )
        }
        val now = SystemClock.elapsedRealtime()
        val since = now - lastCaptureAt.get()
        if (lastCaptureAt.get() != 0L && since < minIntervalMs) {
            return CaptureOutcome.Failed(CaptureErrorCodes.ERR_RATE_LIMIT, "距上一帧 ${since}ms < ${minIntervalMs}ms")
        }
        val outcome = src.capture()
        if (outcome is CaptureOutcome.Success) {
            lastCaptureAt.set(now)
            val bmp = outcome.bitmap
            val soft = ImageUtils.toSoftware(bmp)
            if (soft !== bmp) {
                runCatching { bmp.recycle() }
            }
            secureWindow = SecureDetector.isSecure(soft)
            if (secureWindow) {
                return CaptureOutcome.Failed(CaptureErrorCodes.ERR_SECURE_WINDOW, "疑似 FLAG_SECURE 黑屏")
            }
            safeRebuildIfStale(outcome.staleMs, now)
            return CaptureOutcome.Success(soft, outcome.capturedAtMs, outcome.staleMs)
        }
        if (outcome is CaptureOutcome.Failed && outcome.code == CaptureErrorCodes.ERR_NOT_READY &&
            CaptureCoordinator.needsConsent
        ) {
            return CaptureOutcome.Failed(CaptureErrorCodes.ERR_NOT_READY, "等待系统录屏授权")
        }
        return outcome
    }

    /** 帧太旧（MediaProjection 匿名帧/息屏后）尝试重建虚拟屏。 */
    private fun safeRebuildIfStale(staleMs: Long, nowMs: Long) {
        if (staleMs <= maxStaleMs) return
        if (nowMs - lastRebuildAt.get() < REBUILD_THROTTLE_MS) return
        Logger.w("cap-hub", "帧陈旧 ${staleMs}ms，重建截图源")
        lastRebuildAt.set(nowMs)
        runCatching { source()?.rebuild() }
    }

    /** API29 授权撤销后调用：丢弃当前源，回到等待授权。 */
    fun onCaptureRevoked() {
        CaptureCoordinator.clearMp()
        lastCaptureAt.set(0L)
        Logger.w("cap-hub", "截图授权被撤销")
    }

    fun release() {
        runCatching { source()?.release() }
    }

    /** FLAG_SECURE 黑屏探测：中心 9 点采样，均值与方差同时极低判定为黑屏。 */
    object SecureDetector {
        private const val THRESHOLD_MEAN = 12.0
        private const val THRESHOLD_VARIANCE = 25.0

        fun isSecure(bitmap: Bitmap): Boolean {
            val w = bitmap.width
            val h = bitmap.height
            if (w < 16 || h < 16) return false
            val sw = 3
            val sh = 3
            val pixels = IntArray(sw * sh)
            val x = (w - sw) / 2
            val y = (h - sh) / 2
            return try {
                bitmap.getPixels(pixels, 0, sw, x, y, sw, sh)
                var sum = 0.0
                var sumSq = 0.0
                for (p in pixels) {
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    val lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
                    sum += lum
                    sumSq += lum * lum
                }
                val n = pixels.size.toDouble()
                val mean = sum / n
                val variance = sumSq / n - mean * mean
                mean < THRESHOLD_MEAN && variance < THRESHOLD_VARIANCE
            } catch (e: IllegalArgumentException) {
                Logger.w("secure", "采样失败: ${e.message}")
                false
            }
        }
    }

    companion object {
        private const val REBUILD_THROTTLE_MS = 3000L
    }
}
