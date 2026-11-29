package com.example.aicontrol.percept

import android.os.SystemClock
import com.example.aicontrol.a11y.A11yService
import com.example.aicontrol.a11y.ElementEntry
import com.example.aicontrol.a11y.NodeWalkResult
import com.example.aicontrol.capture.CaptureErrorCodes
import com.example.aicontrol.capture.CaptureHub
import com.example.aicontrol.capture.CaptureOutcome
import com.example.aicontrol.capture.ImageUtils
import com.example.aicontrol.core.Logger
import kotlinx.coroutines.runBlocking
import com.example.aicontrol.data.Settings

/** 一次观察的产出。 */
sealed class ObservationOutcome {
    data class Ok(val observation: Observation) : ObservationOutcome()
    /** 屏幕被判定为安全窗口 / 无截图授权，仍返回「纯节点树」观察。 */
    data class Degraded(val reason: String, val code: Int) : ObservationOutcome()
    /** 硬失败：无障碍服务未连接等。 */
    data class Failed(val code: Int, val message: String) : ObservationOutcome()
}

/** 错误码（与 docs/02 §15 一致）。 */
object ObsErrorCodes {
    const val A11Y_NOT_CONNECTED = 20
    const val EMPTY_TREE = 21
    const val CAPTURE_SECURE = 41
    const val CAPTURE_NOT_READY = 42
    const val CAPTURE_CONSENT_DENIED = 44
    const val CAPTURE_REVOKED = 45
    const val ENCODE_FAILED = 46
}

/**
 * 观察构建器：节点树（A11y） + 截图（CaptureHub） + OCR（可选）→ [Observation]。
 * 所有送模型的坐标一律图像空间，见 docs/02-核心实现.md §5.6 坐标空间铁律。
 */

private const val TAG = "obs"

class ObservationBuilder(
    private val hub: CaptureHub,
    private val ocr: () -> OcrRecognizer?,
    private val settings: () -> Settings
) {

    fun build(
        step: Int,
        goal: String,
        constraints: List<String>,
        historyImages: List<ObservationImage> = emptyList()
    ): ObservationOutcome {
        val startedAt = SystemClock.elapsedRealtime()
        val walk = runCatching { A11yService.walkTree() }.getOrNull()
            ?: return ObservationOutcome.Failed(ObsErrorCodes.A11Y_NOT_CONNECTED, "无障碍服务未连接，无法读取节点树")
        if (walk.elementCount == 0 && walk.pkg.isNullOrBlank()) {
            return ObservationOutcome.Failed(ObsErrorCodes.EMPTY_TREE, "节点树为空（界面可能正在切换）")
        }

        val capture = hub.capture()
        when (capture) {
            is CaptureOutcome.Success -> Unit
            is CaptureOutcome.Failed -> {
                when (capture.code) {
                    CaptureErrorCodes.ERR_SECURE_WINDOW,
                    CaptureErrorCodes.ERR_NOT_READY,
                    CaptureErrorCodes.ERR_CONSENT_DENIED -> {
                        Logger.w(TAG, "截图不可用 code=${capture.code}，降级为纯节点树观察")
                        return ObservationOutcome.Ok(textOnlyObservation(step, goal, constraints, walk))
                    }
                    else -> {
                        Logger.w(TAG, "截图失败 code=${capture.code}")
                        return ObservationOutcome.Degraded(capture.detail, capture.code)
                    }
                }
            }
        }

        val raw = (capture as CaptureOutcome.Success).bitmap
        val s = settings()
        val scaled = ImageUtils.downscale(raw, s.imageMaxSide)
        // 尺寸必须在任何 recycle 之前取好：recycle 后读 width/height 依赖实现细节。
        val imgW = scaled.width
        val imgH = scaled.height
        if (scaled !== raw) runCatching { raw.recycle() }

        val scale = ObservationMath.scale(walk.screenW, walk.screenH, imgW, imgH)
        hub.scale = scale
        hub.deviceWidth = walk.screenW
        hub.deviceHeight = walk.screenH
        hub.imageWidth = imgW
        hub.imageHeight = imgH

        val elements = mapElements(walk.elements, scale)
        val ocrLines = if (s.clientSideOcr) {
            val recognizer = ocr()
            if (recognizer == null) emptyList() else runBlocking { mapOcr(recognizer.recognize(scaled), scale) }
        } else emptyList()
        val merged = mergeOcrIntoElements(elements, ocrLines)

        val b64 = ImageUtils.encodeJpegBase64(scaled, 80)
        // 编码完统一回收：scaled 可能等于 raw，两种情况都要释放。
        runCatching { scaled.recycle() }
        val images = ArrayList<ObservationImage>()
        if (b64 != null) {
            images.add(ObservationImage(imgW, imgH, b64))
        } else {
            Logger.w(TAG, "JPEG 编码失败，仅送节点树")
        }
        images.addAll(historyImages)

        val observation = Observation(
            step = step,
            goal = goal,
            constraints = constraints,
            screen = ObservationScreen(
                pkg = walk.pkg,
                title = A11yService.windowTitle(),
                size = ScreenSize(imgW, imgH),
                scale = scale,
                secure = false,
                captureSource = hub.kind,
                staleMs = (capture as CaptureOutcome.Success).staleMs,
                keyboard = A11yService.isImeOpen(),
                elements = merged,
                ocr = ocrLines
            ),
            images = images
        )
        Logger.d(
            TAG,
            "观察完成 step=$step 元素=${merged.size} OCR=${ocrLines.size} scale=${"%.4f".format(scale)} " +
                "耗时=${SystemClock.elapsedRealtime() - startedAt}ms"
        )
        return ObservationOutcome.Ok(observation)
    }

    private fun mapElements(entries: List<ElementEntry>, scale: Double): List<ObservationElement> {
        val out = ArrayList<ObservationElement>(entries.size)
        for (e in entries) {
            val text = if (e.password) ObservationMath.maskPassword(e.text) else ObservationMath.truncate(e.text)
            out.add(
                ObservationElement(
                    id = e.id,
                    text = text,
                    desc = if (e.password) null else ObservationMath.truncate(e.desc),
                    cls = e.cls?.substringAfterLast('.'),
                    vid = e.vid,
                    left = ObservationMath.toImage(e.left, scale),
                    top = ObservationMath.toImage(e.top, scale),
                    right = ObservationMath.toImage(e.right, scale),
                    bottom = ObservationMath.toImage(e.bottom, scale),
                    clickable = e.clickable,
                    longClickable = e.longClickable,
                    scrollable = e.scrollable,
                    editable = e.editable,
                    checkable = e.checkable,
                    checked = e.checked,
                    enabled = e.enabled,
                    password = e.password
                )
            )
        }
        return ObservationMath.selectElements(out)
    }

    private fun mapOcr(lines: List<OcrRecognizer.RawOcrLine>?, scale: Double): List<ObservationOcrLine> {
        if (lines.isNullOrEmpty()) return emptyList()
        return lines.map {
            ObservationOcrLine(
                text = ObservationMath.truncate(it.text) ?: "",
                left = ObservationMath.toImage(it.left, scale),
                top = ObservationMath.toImage(it.top, scale),
                right = ObservationMath.toImage(it.right, scale),
                bottom = ObservationMath.toImage(it.bottom, scale),
                confidence = 0f
            )
        }
    }

    /** OCR 与节点框 IoU>0.6 视为同一处，标记 src=merged（不新增元素，避免模型重复点击）。 */
    private fun mergeOcrIntoElements(
        elements: List<ObservationElement>,
        ocr: List<ObservationOcrLine>
    ): List<ObservationElement> {
        if (ocr.isEmpty()) return elements
        return elements.map { e ->
            val hit = ocr.any {
                ObservationMath.iou(e.left, e.top, e.right, e.bottom, it.left, it.top, it.right, it.bottom) > 0.6
            }
            if (hit) e.copy(src = ObservationElement.SRC_MERGED) else e
        }
    }

    private fun textOnlyObservation(
        step: Int,
        goal: String,
        constraints: List<String>,
        walk: NodeWalkResult
    ): Observation = Observation(
        step = step,
        goal = goal,
        constraints = constraints,
        screen = ObservationScreen(
            pkg = walk.pkg,
            title = A11yService.windowTitle(),
            size = ScreenSize(walk.screenW, walk.screenH),
            scale = 1.0,
            secure = hub.secureWindow,
            captureSource = hub.kind,
            staleMs = -1L,
            keyboard = A11yService.isImeOpen(),
            elements = mapElements(walk.elements, 1.0),
            ocr = emptyList()
        ),
        images = emptyList()
    )
}
