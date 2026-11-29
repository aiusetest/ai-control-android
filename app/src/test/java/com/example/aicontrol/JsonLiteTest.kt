package com.example.aicontrol

import com.example.aicontrol.core.JsonLite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonLiteTest {

    @Test
    fun `parse simple object`() {
        val obj = JsonLite.parseObject("""{"a":1,"b":"x","c":true,"d":null}""")
        assertEquals(1L, obj["a"])
        assertEquals("x", obj["b"])
        assertEquals(true, obj["c"])
        assertEquals(null, obj["d"])
    }

    @Test
    fun `parse nested and array`() {
        val obj = JsonLite.parseObject("""{"list":[1,2,{"k":"v"}],"m":{"n":2}}""")
        val list = obj["list"] as List<*>
        assertEquals(3, list.size)
        assertEquals("v", (list[2] as Map<*, *>)["k"])
        assertEquals(2L, (obj["m"] as Map<*, *>)["n"])
    }

    @Test
    fun `parse numbers with fraction and exponent`() {
        val obj = JsonLite.parseObject("""{"a":1.5,"b":2e3,"c":-4}""")
        assertEquals(1.5, obj["a"])
        assertEquals(2000.0, obj["b"])
        assertEquals(-4L, obj["c"])
    }

    @Test
    fun `escapes and unicode`() {
        // JSON 中 "\\" 解析回一个反斜杠，\u4e2d 仍是普通字符
        val src = "{\"s\":\"line1\\nline2\\t\\\"quoted\\\" 中文 \\\\u4e2d\"}"
        val obj = JsonLite.parseObject(src)
        assertEquals("line1\nline2\t\"quoted\" 中文 \\u4e2d", obj["s"])
    }

    @Test
    fun `unicode escape becomes character`() {
        val src = "{\"s\":\"中文 \\u4e2d\"}"
        val obj = JsonLite.parseObject(src)
        assertEquals("中文 中", obj["s"])
    }

    @Test
    fun `surrogate pair emoji`() {
        val src = "{\"s\":\"\\ud83d\\ude00\"}"
        val obj = JsonLite.parseObject(src)
        assertEquals("\ud83d\ude00", obj["s"])
    }

    @Test
    fun `stringify roundtrip`() {
        val map = mapOf(
            "type" to "tap_node",
            "node_id" to 12,
            "target" to "ok",
            "nested" to mapOf("k" to listOf(1, "two", false)),
            "n" to null
        )
        val json = JsonLite.stringify(map)
        val back = JsonLite.parseObject(json)
        assertEquals("tap_node", back["type"])
        assertEquals(12L, back["node_id"])
        val nested = back["nested"] as Map<*, *>
        val nestedList = nested["k"] as List<*>
        assertEquals(false, nestedList[2])
        val s = json
        assertTrue(s.contains("\"target\":\"ok\""))
        assertFalse(s.contains("=none"))
    }

    @Test
    fun `repair strips fences and trailing commas`() {
        val raw = "```json\n{\"type\":\"finish\",\"reason\":\"done\",}\n```"
        val obj = JsonLite.parseBestEffort(raw)
        assertNotNull(obj)
        assertEquals("finish", obj!!["type"])
    }

    @Test
    fun `repair converts single quotes`() {
        val obj = JsonLite.parseBestEffort("{'type':'tap','x':1,'y':2}")
        assertNotNull(obj)
        assertEquals("tap", obj!!["type"])
        assertEquals(1L, obj["x"])
    }

    @Test
    fun `repair keeps only outermost object`() {
        val obj = JsonLite.parseBestEffort("前缀 {\"type\":\"wait\",\"ms\":500} 后缀")
        assertNotNull(obj)
        assertEquals("wait", obj!!["type"])
    }

    @Test(expected = JsonLite.JsonParseException::class)
    fun `parse throws on broken json`() {
        JsonLite.parse("""{"a":}""")
    }

    @Test
    fun `parse rejects trailing garbage`() {
        val ex = runCatching { JsonLite.parse("{\"a\":1} xx") }.exceptionOrNull()
        assertTrue(ex is JsonLite.JsonParseException)
    }
}
