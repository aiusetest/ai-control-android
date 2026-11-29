package com.example.aicontrol.agent

/**
 * 任务指令的归一化规则（纯逻辑，可 JVM 单测）。
 *
 * 空指令不改写用户输入之外的行为：回落到通用描述，让模型自己判断当前界面的主要任务。
 */
object GoalPolicy {

    const val FALLBACK: String = "完成当前界面上的主要任务"

    /** 去首尾空白；全空白或空串时返回 [FALLBACK]。 */
    fun normalize(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        return if (trimmed.isEmpty()) FALLBACK else trimmed
    }

    /** 是否属于回落值（用于 UI 提示「未填写指令」）。 */
    fun isFallback(raw: String?): Boolean = normalize(raw) == FALLBACK
}
