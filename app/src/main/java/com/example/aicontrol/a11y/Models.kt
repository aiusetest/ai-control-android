package com.example.aicontrol.a11y

import android.graphics.Rect

/**
 * 可交互元素条目。坐标统一为「设备空间当前帧」。
 * 只有 id、bounds、clickable 等结构性字段会送给模型（docs/03 §2.1）。
 */
data class ElementEntry(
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
    val password: Boolean
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val bounds: Rect get() = Rect(left, top, right, bottom)
}

/** 一次节点树遍历的结果。 */
data class NodeWalkResult(
    val elements: List<ElementEntry>,
    val pkg: String,
    val screenW: Int,
    val screenH: Int,
    val durationMs: Long,
    val nodes: Map<Int, android.view.accessibility.AccessibilityNodeInfo> = emptyMap()
) {
    val elementCount: Int get() = elements.size
}

/** 屏幕元数据（不含截图）。 */
data class ScreenMeta(
    val pkg: String,
    val screenW: Int,
    val screenH: Int,
    val rotation: Int = 0,
    val captureAvailable: Boolean = false,
    val captureKind: String = "none"
)
