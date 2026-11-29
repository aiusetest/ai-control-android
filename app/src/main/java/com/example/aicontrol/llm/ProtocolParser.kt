package com.example.aicontrol.llm

import com.example.aicontrol.action.ActionEnvelope
import com.example.aicontrol.action.ActionParser
import com.example.aicontrol.action.ParseResult
import com.example.aicontrol.core.JsonLite

/**
 * 模型响应解析：tool_calls → content JSON → 容错修复 → 回喂一次。
 * 详见 docs/03 §4。
 */
object ProtocolParser {

    /** 直接从已完成响应 Map 解析动作。 */
    fun parseResponse(respMap: Map<String, Any?>): Result {
        val usage = parseUsage(respMap)
        val msg = firstMessage(respMap)
        val toolArgs = msg?.let { extractToolArguments(it) }
        val content = msg?.let { extractContent(it) } ?: respMap.toString()

        if (!toolArgs.isNullOrBlank()) {
            val parsed = parseActionJson(toolArgs)
            if (parsed != null) return Result.Ok(parsed.a, usage, toolArgs, parsed.source)
        }
        if (!content.isNullOrBlank()) {
            val parsed = parseActionJson(content)
            if (parsed != null) return Result.Ok(parsed.a, usage, content, parsed.source)
        }
        return Result.Err("no parsable action (toolArgs=${toolArgs?.take(80)}, content=${content?.take(120)})", usage)
    }

    private fun parseActionJson(json: String): ParsedAction? {
        val obj = JsonLite.parseBestEffort(json) ?: return null
        when (val r = ActionParser.parse(obj)) {
            is ParseResult.Ok -> return ParsedAction(r.envelope, source = "tool_args")
            is ParseResult.Err -> return null
        }
    }

    private fun extractToolArguments(msg: Map<String, Any?>): String? {
        val calls = msg["tool_calls"] as? List<*> ?: return null
        val first = calls.firstOrNull() as? Map<*, *> ?: return null
        val fn = first["function"] as? Map<*, *> ?: return null
        val name = fn["name"]?.toString()
        val args = fn["arguments"] ?: return null
        if (name != null && name != "execute_action") return null
        return when (args) {
            is String -> args
            is Map<*, *> -> JsonLite.stringify(args)
            else -> null
        }
    }

    private fun extractContent(msg: Map<String, Any?>): String? {
        val c = msg["content"]
        return when (c) {
            is String -> c
            is List<*> -> c.joinToString("") { part ->
                (part as? Map<*, *>)?.get("text")?.toString() ?: ""
            }
            else -> null
        }
    }

    private fun firstMessage(respMap: Map<String, Any?>): Map<String, Any?>? {
        val choices = respMap["choices"] as? List<*> ?: return null
        val first = choices.firstOrNull() as? Map<*, *> ?: return null
        @Suppress("UNCHECKED_CAST")
        return first["message"] as? Map<String, Any?>
    }

    private fun parseUsage(respMap: Map<String, Any?>): ChatUsage {
        val u = respMap["usage"] as? Map<*, *> ?: return ChatUsage()
        val p = (u["prompt_tokens"] as? Number)?.toInt() ?: 0
        val c = (u["completion_tokens"] as? Number)?.toInt() ?: 0
        return ChatUsage(p, c)
    }

    data class ParsedAction(val a: ActionEnvelope, val source: String)

    sealed class Result {
        data class Ok(
            val action: ActionEnvelope,
            val usage: ChatUsage,
            val raw: String,
            val source: String
        ) : Result()

        data class Err(val detail: String, val usage: ChatUsage = ChatUsage()) : Result()
    }
}
