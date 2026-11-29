package com.example.aicontrol.capture

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.aicontrol.core.Logger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * API 30+ 的截图源：AccessibilityService.takeScreenshot。
 * 唯一限制是调用频率 >= MIN_INTERVAL_MS，过快会返回
 * ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT，此时按速率限制处理。
 */
class A11yScreenshotSource(private val minIntervalMs: Long) : ScreenSource {

    override val kind: String = "a11y"

    @Volatile
    private var lastShotAt = 0L

    override val ready: Boolean
        get() = com.example.aicontrol.a11y.A11yService.isConnected

    @SuppressLint("NewApi")
    override fun capture(): CaptureOutcome {
        val svc = com.example.aicontrol.a11y.A11yService.service()
            ?: return CaptureOutcome.Failed(CaptureErrorCodes.ERR_NOT_READY, "a11y service not connected")
        val now = SystemClock.uptimeMillis()
        if (now - lastShotAt < minIntervalMs) {
            return CaptureOutcome.Failed(CaptureErrorCodes.ERR_RATE_LIMIT, "screenshot interval too short")
        }
        lastShotAt = now
        val latch = CountDownLatch(1)
        var out: CaptureOutcome? = null
        val cb = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                out = runCatching {
                    val hb: HardwareBuffer = result.hardwareBuffer ?: error("no hardware buffer")
                    val bmp = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                        ?: error("wrapHardwareBuffer null")
                    val soft = ImageUtils.toSoftware(bmp)
                    runCatching { bmp.recycle() }
                    runCatching { hb.close() }
                    CaptureOutcome.Success(soft, SystemClock.uptimeMillis(), 0L) as CaptureOutcome
                }.getOrElse {
                    Logger.w(TAG, "onSuccess convert failed: ${it.message}")
                    CaptureOutcome.Failed(CaptureErrorCodes.ERR_BITMAP_NULL, it.message ?: "convert failed")
                }
                latch.countDown()
            }

            override fun onFailure(errorCode: Int) {
                out = CaptureOutcome.Failed(errorCode, "takeScreenshot error $errorCode")
                latch.countDown()
            }
        }
        svc.takeScreenshot(android.view.Display.DEFAULT_DISPLAY, Handler(Looper.getMainLooper()), cb)
        if (!latch.await(SHOT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            return CaptureOutcome.Failed(CaptureErrorCodes.ERR_NO_FRAME, "takeScreenshot timeout")
        }
        return out ?: CaptureOutcome.Failed(CaptureErrorCodes.ERR_NO_FRAME, "empty callback")
    }

    override fun rebuild() {
        // 无障碍截图无需重建
    }

    override fun release() {
    }

    companion object {
        private const val TAG = "cap-a11y"
        private const val SHOT_TIMEOUT_MS = 2500L

        /** 单例：节流状态（lastShotAt）必须在多次 capture 之间保持。 */
        @Volatile
        private var cached: A11yScreenshotSource? = null

        fun single(minIntervalMs: Long = 350L): A11yScreenshotSource {
            var c = cached
            if (c == null) {
                synchronized(this) {
                    c = cached ?: A11yScreenshotSource(minIntervalMs).also { cached = it }
                }
            }
            return requireNotNull(c)
        }
    }
}
