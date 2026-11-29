package com.example.aicontrol.percept

/**
 * 观察（Observation）的数据类型与纯计算逻辑，与 docs/03-AI交互协议.md §2 对齐。
 * 这里不出现任何 android.* 引用，方便本地 JVM 单测（见 ObservationMathTest）。
 */

/** 送给模型的图片（图像空间尺寸 + base64 JPEG）。 */
data class ObservationImage(
    val width: Int,
    val height: Int,
    val base64: String,
    val mime: String = "image/jpeg"
)

/** 元素条目（坐标已是图像空间）。 */
data class ObservationElement(
    val id: Int,
    val text: String?,
    val desc: String?,
    val cls: String?,
    val vid: String?,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val clickable: Boolean,
    val longClickable: Boolean,
    val scrollable: Boolean,
    val editable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val enabled: Boolean,
    val password: Boolean,
    val src: String = SRC_NODE
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    companion object {
        const val SRC_NODE = "node"
        const val SRC_OCR = "ocr"
        const val SRC_MERGED = "merged"
    }
}

/** OCR 文本行（坐标已是图像空间）。 */
data class ObservationOcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float
)

data class ScreenSize(val width: Int, val height: Int)

data class ObservationScreen(
    val pkg: String,
    val title: String?,
    val size: ScreenSize,
    val scale: Double,
    val secure: Boolean,
    val captureSource: String,
    val staleMs: Long,
    val keyboard: Boolean,
    val elements: List<ObservationElement>,
    val ocr: List<ObservationOcrLine>
)

/** 完整一次观察。 */
data class Observation(
    val version: Int = 1,
    val step: Int,
    val goal: String,
    val constraints: List<String>,
    val screen: ObservationScreen,
    val images: List<ObservationImage> = emptyList()
)

object ObservationMath {

    const val MAX_ELEMENTS = 80
    const val MAX_TEXT = 200
    const val PASSWORD_MASK = "••••"

    /** 密码文本一律遮罩（保留长度提示）。 */
    fun maskPassword(text: String?): String? {
        if (text.isNullOrEmpty()) return text
        return if (text.length <= 4) PASSWORD_MASK else PASSWORD_MASK + "…" + text.length
    }

    /**
     * 图像空间坐标缩放。模型只看到缩放后的图，bounds 必须乘 scale。
     * @param deviceW/deviceH 设备帧（节点树）尺寸
     * @param imageW/imageH 实际编码后的图片尺寸
     */
    fun scale(deviceW: Int, deviceH: Int, imageW: Int, imageH: Int): Double {
        if (deviceW <= 0 || deviceH <= 0 || imageW <= 0 || imageH <= 0) return 1.0
        val sx = imageW.toDouble() / deviceW.toDouble()
        val sy = imageH.toDouble() / deviceH.toDouble()
        // 取平均，避免单轴偏差造成坐标漂移；等比缩放场景两者相等
        return (sx + sy) / 2.0
    }

    /** 把设备坐标换算成图像坐标（roundToInt，负数不越界）。 */
    fun toImage(v: Int, scale: Double): Int {
        if (scale <= 0.0) return v
        return Math.round(v * scale).toInt().coerceAtLeast(0)
    }

    /** 把模型给出的图像坐标换算回设备坐标（ActionExecutor 的除法就在这里）。 */
    fun toDevice(v: Int, scale: Double): Int {
        if (scale <= 0.0) return v
        return Math.round(v / scale).toInt().coerceAtLeast(0)
    }

    fun truncate(text: String?, limit: Int = MAX_TEXT): String? {
        if (text == null) return null
        if (text.length <= limit) return text
        return text.substring(0, limit) + "…"
    }

    /**
     * 从候选元素里挑出最多 [max] 个送模型：可点击/可编辑/可勾选/可滚动优先，
     * 其余按原顺序补足；返回列表保持「先优先级内、后补足」，且整体稳定（id 升序）。
     */
    fun selectElements(all: List<ObservationElement>, max: Int = MAX_ELEMENTS): List<ObservationElement> {
        if (all.size <= max) return all
        val priority = all.filter { it.clickable || it.longClickable || it.editable || it.checkable || it.scrollable }
        val rest = all.filter { e -> !priority.contains(e) }
        val picked = ArrayList<ObservationElement>(max)
        val seen = HashSet<Int>(max + 8)
        for (e in priority) if (picked.size < max && seen.add(e.id)) picked.add(e)
        for (e in rest) if (picked.size < max && seen.add(e.id)) picked.add(e)
        return picked.sortedBy { it.id }
    }

    /** 两个矩形的交叠率（IoU），用于 OCR 与节点框融合。 */
    fun iou(aLeft: Int, aTop: Int, aRight: Int, aBottom: Int, bLeft: Int, bTop: Int, bRight: Int, bBottom: Int): Double {
        val iLeft = maxOf(aLeft, bLeft)
        val iTop = maxOf(aTop, bTop)
        val iRight = minOf(aRight, bRight)
        val iBottom = minOf(aBottom, bBottom)
        val inter = (iRight - iLeft).coerceAtLeast(0) * (iBottom - iTop).coerceAtLeast(0)
        if (inter == 0) return 0.0
        val areaA = (aRight - aLeft).coerceAtLeast(0) * (aBottom - aTop).coerceAtLeast(0)
        val areaB = (bRight - bLeft).coerceAtLeast(0) * (bBottom - bTop).coerceAtLeast(0)
        val union = areaA + areaB - inter
        if (union <= 0) return 0.0
        return inter.toDouble() / union.toDouble()
    }
}
