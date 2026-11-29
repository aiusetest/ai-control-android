package com.example.aicontrol

import com.example.aicontrol.action.ActionEnvelope
import com.example.aicontrol.action.ActionParser
import com.example.aicontrol.action.ParseResult
import com.example.aicontrol.core.JsonLite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionParserTest {

    private fun parse(json: String): ParseResult {
        val obj = JsonLite.parseObject(json)
        return ActionParser.parse(obj)
    }

    private fun ok(json: String): ActionEnvelope {
        val r = parse(json)
        assertTrue("expected Ok for $json but was $r", r is ParseResult.Ok)
        return (r as ParseResult.Ok).envelope
    }

    @Test
    fun `tap_node with node_id`() {
        val a = ok("""{"type":"tap_node","node_id":7,"target":"登录"}""")
        assertEquals(ActionEnvelope.TapNode(7), a)
    }

    @Test
    fun `tap coordinates`() {
        val a = ok("""{"type":"tap","x":10,"y":20}""")
        assertEquals(ActionEnvelope.Tap(10, 20), a)
    }

    @Test
    fun `long_press node with duration`() {
        val a = ok("""{"type":"long_press","node_id":3,"duration_ms":900}""")
        assertEquals(ActionEnvelope.LongPressNode(3, 900L), a)
    }

    @Test
    fun `long_press coordinates`() {
        val a = ok("""{"type":"long_press","x":1,"y":2,"duration_ms":700}""")
        assertEquals(ActionEnvelope.LongPress(1, 2, 700L), a)
    }

    @Test
    fun `swipe with points array`() {
        val a = ok("""{"type":"swipe","points":[[0,0],[100,200]],"duration_ms":350}""")
        assertEquals(ActionEnvelope.Swipe(listOf(0 to 0, 100 to 200), 350L), a)
    }

    @Test
    fun `swipe from_to form`() {
        val a = ok("""{"type":"swipe","from":{"x":1,"y":2},"to":{"x":3,"y":4}}""")
        assertEquals(ActionEnvelope.Swipe(listOf(1 to 2, 3 to 4), 300L), a)
    }

    @Test
    fun `scroll defaults down`() {
        val a = ok("""{"type":"scroll"}""")
        assertEquals(ActionEnvelope.Scroll("down", null), a)
    }

    @Test
    fun `set_text with node`() {
        val a = ok("""{"type":"set_text","node_id":5,"text":"Hello"}""")
        assertEquals(ActionEnvelope.SetText(5, "Hello"), a)
    }

    @Test
    fun `set_text whole text`() {
        val a = ok("""{"type":"set_text","text":"a,b\"c\""}""")
        assertEquals(ActionEnvelope.SetText(null, "a,b\"c\""), a)
    }

    @Test
    fun `press_key and global action`() {
        assertEquals(ActionEnvelope.PressKey("back"), ok("""{"type":"press_key","key":"back"}"""))
        assertEquals(ActionEnvelope.Global("home"), ok("""{"type":"global_action","action":"home"}"""))
    }

    @Test
    fun `launch and open url`() {
        assertEquals(ActionEnvelope.LaunchApp("com.x"), ok("""{"type":"launch_app","package":"com.x"}"""))
        assertEquals(ActionEnvelope.OpenUrl("https://a.b"), ok("""{"type":"open_url","url":"https://a.b"}"""))
    }

    @Test
    fun `wait clamped`() {
        val a = ok("""{"type":"wait","ms":99999}""")
        assertEquals(ActionEnvelope.Wait(5000L), a)
    }

    @Test
    fun `finish and ask user`() {
        assertEquals(ActionEnvelope.Finish("done"), ok("""{"type":"finish","reason":"done"}"""))
        assertEquals(ActionEnvelope.AskUser("确认?"), ok("""{"type":"ask_user","question":"确认?"}"""))
    }

    @Test
    fun `missing coordinates fail`() {
        val r = parse("""{"type":"tap","x":5}""")
        assertTrue("expected Err but was $r", r is ParseResult.Err)
    }

    @Test
    fun `node_id must be positive`() {
        val r = parse("""{"type":"tap_node","node_id":0}""")
        assertTrue(r is ParseResult.Err)
    }

    @Test
    fun `missing type fails`() {
        val r = parse("""{"x":1,"y":2}""")
        assertTrue(r is ParseResult.Err)
    }

    @Test
    fun `unknown type is not a failure but unknown envelope`() {
        val r = parse("""{"type":"fly"}""")
        assertTrue(r is ParseResult.Ok)
        assertTrue((r as ParseResult.Ok).envelope is ActionEnvelope.Unknown)
    }

    @Test
    fun `action key distinguishes parameters`() {
        val k1 = ActionParser.actionKey(ActionEnvelope.TapNode(1))
        val k2 = ActionParser.actionKey(ActionEnvelope.TapNode(2))
        assertTrue(k1 != k2)
        assertEquals("tap_node:9", ActionParser.actionKey(ActionEnvelope.TapNode(9)))
    }
}
