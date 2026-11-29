package com.example.aicontrol.llm

import com.example.aicontrol.action.ActionEnvelope

/** 模型一次响应（原始 + 解析结果 + 用量）。 */
data class ModelReply(
    val rawText: String,
    val toolCallArgs: String?,
    val action: ActionEnvelope,
    val promptTokens: Int,
    val completionTokens: Int,
    val latencyMs: Long,
    val parseSource: String
)

data class ChatUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0
)

/** 网关错误。 */
sealed class LlmError {
    data object NoNetwork : LlmError()
    data class Http(val code: Int, val body: String) : LlmError()
    data class Parse(val detail: String) : LlmError()
    data object RateLimited : LlmError()
    data object AuthFailed : LlmError()
    data class Unknown(val detail: String) : LlmError()
}

/** 费用估算（人民币元），见 docs/03 §8 的计价说明。 */
data class PriceRate(val inputPerMillion: Double, val outputPerMillion: Double) {
    fun costCny(usage: ChatUsage): Double =
        (usage.promptTokens * inputPerMillion + usage.completionTokens * outputPerMillion) / 1_000_000.0

    companion object {
        val DEEPSEEK_CHAT = PriceRate(2.0, 8.0)
        val DEEPSEEK_REASONER = PriceRate(2.0, 8.0)
    }
}
