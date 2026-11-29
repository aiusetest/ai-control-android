package com.example.aicontrol.capture

import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import com.example.aicontrol.core.Logger
import java.util.concurrent.atomic.AtomicReference

/**
 * API 29 的截图源：MediaProjection + VirtualDisplay + ImageReader。
 * 关键点见 docs/02 §5.3：
 * 1) rowStride 按 paddedWidth 建图再裁剪，否则图像斜切；
 * 2) 每帧必须 copy()，ImageReader 会复用/回收 buffer；
 * 3) maxImages=2，onImageAvailable 里 acquireLatestImage 并及时 close；
 * 4) 屏幕尺寸/旋转变化必须 rebuild()。
 */
class MediaProjectionSource(
    private val projection: MediaProjection,
    private val displayManager: DisplayManager,
    private val windowManager: WindowManager
) : ScreenSource {

    override val kind: String = "media_projection"

    private val thread = HandlerThread("mp-capture").apply { start() }
    private val handler = Handler(thread.looper)

    @Volatile
    private var width = 0

    @Volatile
    private var height = 0

    private val latest = AtomicReference<Pair<Bitmap, Long>?>(null)
    private var reader: ImageReader? = null
    private var vd: android.hardware.display.VirtualDisplay? = null

    @Volatile
    private var lastRebuildAt = 0L

    override val ready: Boolean
        get() = latest.get() != null

    init {
        build()
        // 旋转/分辨率变化必须重建虚拟屏：MediaProjection 不会自动跟随。
        runCatching { displayManager.registerDisplayListener(displayListener, handler) }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == android.view.Display.DEFAULT_DISPLAY) {
                Logger.i(TAG, "display changed -> rebuild")
                rebuild()
            }
        }
    }

    private fun build() {
        releaseInternal()
        val metrics = DisplayMetrics()
        val rotation = runCatching {
            windowManager.defaultDisplay?.getRealMetrics(metrics)
            windowManager.defaultDisplay?.rotation ?: 0
        }.getOrDefault(0)
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        if (w <= 0 || h <= 0) {
            Logger.w(TAG, "bad display metrics ${w}x$h rotation=$rotation")
            return
        }
        width = w
        height = h
        reader = ImageReader.newInstance(w, h, android.graphics.PixelFormat.RGBA_8888, MAX_IMAGES).also { r ->
            r.setOnImageAvailableListener({ readerArg ->
                val image = runCatching { readerArg.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                runCatching {
                    val bmp = ImageUtils.imageToBitmap(image)
                    if (bmp != null) latest.set(bmp to SystemClock.uptimeMillis())
                }.onFailure { Logger.w(TAG, "frame convert failed: ${it.message}") }
                runCatching { image.close() }
            }, handler)
        }
        vd = runCatching {
            projection.createVirtualDisplay(
                "ai-control-capture", w, h, metrics.densityDpi,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader?.surface, null, handler
            )
        }.getOrNull()
        lastRebuildAt = SystemClock.uptimeMillis()
        Logger.i(TAG, "build ${w}x$h dpi=${metrics.densityDpi} vd=${vd != null}")
    }

    override fun capture(): CaptureOutcome {
        if (!ready) return CaptureOutcome.Failed(CaptureErrorCodes.ERR_NO_FRAME, "no frame yet, waiting for projection")
        val pair = latest.get() ?: return CaptureOutcome.Failed(CaptureErrorCodes.ERR_NO_FRAME, "no frame")
        val (bmp, at) = pair
        val stale = SystemClock.uptimeMillis() - at
        if (stale > STALE_LIMIT_MS) {
            if (SystemClock.uptimeMillis() - lastRebuildAt > REBUILD_COOLDOWN_MS) {
                Logger.w(TAG, "frame stale ${stale}ms -> rebuild")
                build()
            }
            return CaptureOutcome.Failed(CaptureErrorCodes.ERR_NO_FRAME, "frame stale ${stale}ms")
        }
        val copy = runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
            ?: return CaptureOutcome.Failed(CaptureErrorCodes.ERR_BITMAP_NULL, "copy failed")
        return CaptureOutcome.Success(copy, at, stale)
    }

    override fun rebuild() {
        handler.post { build() }
    }

    override fun release() {
        runCatching { displayManager.unregisterDisplayListener(displayListener) }
        handler.post { releaseInternal() }
        thread.quitSafely()
    }

    private fun releaseInternal() {
        runCatching { vd?.release() }
        vd = null
        runCatching { reader?.close() }
        reader = null
    }

    companion object {
        private const val TAG = "cap-mp"
        private const val MAX_IMAGES = 2
        private const val STALE_LIMIT_MS = 1500L
        private const val REBUILD_COOLDOWN_MS = 3000L
    }
}
