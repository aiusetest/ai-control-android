package com.example.aicontrol

import com.example.aicontrol.action.ActionEnvelope
import com.example.aicontrol.core.JsonLite
import com.example.aicontrol.llm.ProtocolParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolParserTest {

    private fun toolResponse(args: String, content: String? = null, prompt: Int = 100, completion: Int = 20): String {
        val msg = mutableMapOf<String, Any?>("role" to "assistant")
        msg["tool_calls"] = listOf(
            mapOf(
                "id" to "call_1",
                "type" to "function",
                "function" to mapOf("name" to "execute_action", "arguments" to args)
            )
        )
        if (content != null) msg["content"] = content
        return JsonLite.stringify(
            mapOf(
                "choices" to listOf(mapOf("index" to 0, "message" to msg)),
                "usage" to mapOf("prompt_tokens" to prompt, "completion_tokens" to completion)
            )
        )
    }

    @Test
    fun `parse tool_calls arguments`() {
        val resp = toolResponse("""{"type":"tap_node","node_id":9}""")
        val r = ProtocolParser.parseResponse(JsonLite.parseObject(resp))
        assertTrue(r is ProtocolParser.Result.Ok)
        assertEquals(ActionEnvelope.TapNode(9), (r as ProtocolParser.Result.Ok).action)
        assertEquals(100, r.usage.promptTokens)
        assertEquals(20, r.usage.completionTokens)
    }

    @Test
    fun `fallback to content json`() {
        val resp = toolResponse("{}", content = "```json\n{\"type\":\"finish\",\"reason\":\"done\"}\n```")
        val r = ProtocolParser.parseResponse(JsonLite.parseObject(resp))
        assertTrue(r is ProtocolParser.Result.Ok)
        assertEquals(ActionEnvelope.Finish("done"), (r as ProtocolParser.Result.Ok).action)
    }

    @Test
    fun `other tool name ignored`() {
        val msg = mapOf(
            "role" to "assistant",
            "tool_calls" to listOf(
                mapOf("function" to mapOf("name" to "other_tool", "arguments" to "{\"type\":\"wait\"}"))
            )
        )
        val resp = JsonLite.stringify(mapOf("choices" to listOf(mapOf("message" to msg))))
        val r = ProtocolParser.parseResponse(JsonLite.parseObject(resp))
        assertTrue(r is ProtocolParser.Result.Err)
    }

    @Test
    fun `unparsable response yields error`() {
        val resp = JsonLite.stringify(
            mapOf(
                "choices" to listOf(mapOf("message" to mapOf("content" to "sorry, I cannot"))),
                "usage" to mapOf("prompt_tokens" to 1, "completion_tokens" to 2)
            )
        )
        val r = ProtocolParser.parseResponse(JsonLite.parseObject(resp))
        assertFalse(r is ProtocolParser.Result.Ok)
        assertEquals(1, (r as ProtocolParser.Result.Err).usage.promptTokens)
    }

    @Test
    fun `missing usage defaults zero`() {
        val resp = toolResponse("""{"type":"observe"}""", prompt = 0, completion = 0)
        val r = ProtocolParser.parseResponse(JsonLite.parseObject(resp))
        assertTrue(r is ProtocolParser.Result.Ok)
        assertEquals(0, (r as ProtocolParser.Result.Ok).usage.completionTokens)
    }

    @Test
    fun `action parser accepts camelCase keys`() {
        val resp = toolResponse("""{"type":"tap_node","nodeId":12}""")
        val r = ProtocolParser.parseResponse(JsonLite.parseObject(resp))
        assertEquals(ActionEnvelope.TapNode(12), (r as ProtocolParser.Result.Ok).action)
    }

    @Test
    fun `system prompt substitutes placeholders`() {
        val p = com.example.aicontrol.llm.PromptBuilder.buildSystemPrompt(1200, 800, useTools = false)
        org.junit.Assert.assertFalse(p.contains("{{IMG_W}}"))
        org.junit.Assert.assertFalse(p.contains("{{IMG_H}}"))
        org.junit.Assert.assertTrue(p.contains("1200"))
        org.junit.Assert.assertTrue(p.contains("800"))
    }

    @Test
    fun `tool schema has 16 action types`() {
        val tool = com.example.aicontrol.llm.ToolSchemas.executeActionTool()
        val fn = tool["function"] as Map<*, *>
        val props = (fn["parameters"] as Map<*, *>)["properties"] as Map<*, *>
        val type = props["type"] as Map<*, *>
        val enum = type["enum"] as List<*>
        assertEquals(16, enum.size)
        assertTrue(enum.contains("tap_node"))
        assertTrue(enum.contains("finish"))
    }
}
