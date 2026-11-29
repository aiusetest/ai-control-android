package com.example.aicontrol.percept

import com.example.aicontrol.agent.StepRecord
import com.example.aicontrol.core.JsonLite

/**
 * 把 [Observation] 转成送给模型的 JSON 文本 + OpenAI 兼容多模态 user content。
 * 纯函数、无 android 依赖，便于本地单测（docs/03 §4 裁剪规则）。
 */
object ObservationText {

    /** 历史步骤压缩成 [{step, action, ok}]，最多 [MAX_HISTORY] 条。 */
    fun compactHistory(steps: List<StepRecord>): List<Map<String, Any?>> =
        steps.takeLast(MAX_HISTORY).map {
            mapOf(
                "step" to it.index,
                "action" to it.key,
                "ok" to it.actionOutcomeOk
            )
        }

    /** Observation 的 wire JSON（不含图片，图片走 content 数组）。 */
    fun textPayload(obs: Observation, steps: List<StepRecord>): String {
        val screen = obs.screen
        val wire: Map<String, Any?> = linkedMapOf(
            "v" to 1,
            "step" to obs.step,
            "goal" to obs.goal,
            "constraints" to obs.constraints,
            "screen" to linkedMapOf(
                "pkg" to screen.pkg,
                "title" to screen.title,
                "size" to linkedMapOf("w" to screen.size.width, "h" to screen.size.height),
                "scale" to screen.scale,
                "secure" to screen.secure,
                "capture_source" to screen.captureSource,
                "stale_ms" to screen.staleMs,
                "keyboard" to screen.keyboard,
                "elements" to screen.elements.map { e ->
                    linkedMapOf(
                        "id" to e.id,
                        // password 控件文本一律遮罩（docs/02 §5.1）
                        "text" to if (e.password) ObservationMath.maskPassword(e.text) else e.text,
                        "desc" to e.desc,
                        "cls" to e.cls,
                        "vid" to e.vid,
                        "bounds" to listOf(e.left, e.top, e.right, e.bottom),
                        "clickable" to e.clickable,
                        "long_clickable" to e.longClickable,
                        "scrollable" to e.scrollable,
                        "editable" to e.editable,
                        "checkable" to e.checkable,
                        "checked" to e.checked,
                        "enabled" to e.enabled,
                        "password" to e.password,
                        "src" to e.src
                    )
                },
                "ocr" to screen.ocr.map { l ->
                    linkedMapOf(
                        "text" to l.text,
                        "bounds" to listOf(l.left, l.top, l.right, l.bottom),
                        "conf" to l.confidence
                    )
                }
            ),
            "history" to compactHistory(steps)
        )
        return JsonLite.stringify(wire)
    }

    /** OpenAI 兼容多模态 user content：文字在前，图片在后。 */
    fun userContent(payload: String, images: List<ObservationImage>): List<Map<String, Any?>> {
        val content = ArrayList<Map<String, Any?>>(images.size + 1)
        content.add(mapOf("type" to "text", "text" to payload))
        for (img in images.takeLast(2)) {
            content.add(
                mapOf(
                    "type" to "image_url",
                    "image_url" to mapOf("url" to "data:${img.mime};base64,${img.base64}")
                )
            )
        }
        return content
    }

    const val MAX_HISTORY = 6
}