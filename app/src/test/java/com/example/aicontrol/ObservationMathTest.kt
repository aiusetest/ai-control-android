package com.example.aicontrol

import com.example.aicontrol.action.ActionEnvelope
import com.example.aicontrol.action.ActionParser
import com.example.aicontrol.agent.Budget
import com.example.aicontrol.agent.StepRecord
import com.example.aicontrol.agent.StopReason
import com.example.aicontrol.percept.Observation
import com.example.aicontrol.percept.ObservationElement
import com.example.aicontrol.percept.ObservationImage
import com.example.aicontrol.percept.ObservationMath
import com.example.aicontrol.percept.ObservationOcrLine
import com.example.aicontrol.percept.ObservationScreen
import com.example.aicontrol.percept.ObservationText
import com.example.aicontrol.percept.ScreenSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObservationMathTest {

    @Test
    fun scaleIsAverageOfAxes() {
        val s = ObservationMath.scale(1080, 2400, 1200, 1600)
        assertEquals((1.1111111111111112 + 0.6666666666666666) / 2, s, 1e-9)
    }

    @Test
    fun coordinateRoundTripIsLinear() {
        val scale = ObservationMath.scale(1080, 2400, 1200, 1600)
        val deviceX = 540
        val imageX = ObservationMath.toImage(deviceX, scale)
        assertEquals(540, ObservationMath.toDevice(imageX, scale))
    }

    @Test
    fun maskPasswordHidesInput() {
        assertEquals(ObservationMath.PASSWORD_MASK + "…6", ObservationMath.maskPassword("123456"))
        assertEquals(ObservationMath.PASSWORD_MASK, ObservationMath.maskPassword("1234"))
        assertEquals(ObservationMath.PASSWORD_MASK + "…14", ObservationMath.maskPassword("12345678901234"))
    }

    @Test
    fun truncateKeepsFirstChars() {
        val long = "a".repeat(300)
        // 截断到 200 + 省略号，总长度 201
        assertEquals(201, ObservationMath.truncate(long)?.length)
        assertEquals("short", ObservationMath.truncate("short"))
    }

    @Test
    fun selectElementsPrefersInteractive() {
        // 150 个纯文本 + 5 个可点击，最终最多 80 条且优先保留可点击
        val all = ArrayList<ObservationElement>(200)
        for (i in 0 until 150) {
            all.add(element(i, text = "label$i", clickable = false))
        }
        for (i in 150 until 155) {
            all.add(element(i, text = "btn$i", clickable = true))
        }
        val picked = ObservationMath.selectElements(all, 80)
        assertEquals(80, picked.size)
        assertTrue(picked.any { it.clickable })
        // 稳定排序：先按优先级后按 id
        val ids = picked.map { it.id }
        assertEquals(ids.sorted(), ids)
    }

    @Test
    fun iouZeroForDisjointAndFullForEqual() {
        assertEquals(1.0, ObservationMath.iou(0, 0, 10, 10, 0, 0, 10, 10), 1e-9)
        assertEquals(0.0, ObservationMath.iou(0, 0, 10, 10, 100, 100, 110, 110), 1e-9)
        // 半重叠：inter=5*10=50, areaA=100, areaB=100, union=150 → 1/3
        assertEquals(1.0 / 3.0, ObservationMath.iou(0, 0, 10, 10, 5, 0, 15, 10), 1e-9)
    }

    private fun element(
        id: Int,
        text: String? = null,
        clickable: Boolean = false,
        editable: Boolean = false,
        scrollable: Boolean = false
    ) = ObservationElement(
        id = id,
        text = text,
        desc = null,
        cls = "android.widget.TextView",
        vid = null,
        left = id,
        top = id,
        right = id + 10,
        bottom = id + 4,
        clickable = clickable,
        longClickable = false,
        scrollable = scrollable,
        editable = editable,
        checkable = false,
        checked = false,
        enabled = true,
        password = false
    )
}

class ObservationTextTest {

    private fun sample(): Observation {
        val el = ObservationElement(
            1, "继续", null, "android.widget.Button", "btn1",
            10, 20, 30, 40,
            clickable = true, longClickable = false, scrollable = false, editable = false,
            checkable = false, checked = false, enabled = true, password = false,
            src = ObservationElement.SRC_NODE
        )
        val elPw = el.copy(id = 2, text = "123456", password = true, left = 50, right = 70)
        val ocr = ObservationOcrLine("扫码", 100, 200, 118, 208, 0.9f)
        val screen = ObservationScreen(
            pkg = "com.example.demo",
            title = "Demo",
            size = ScreenSize(1080, 2400),
            scale = 0.8888888888888888,
            secure = false,
            captureSource = "a11y",
            staleMs = 40,
            keyboard = false,
            elements = listOf(el, elPw),
            ocr = listOf(ocr)
        )
        return Observation(
            version = 1, step = 3, goal = "测试", constraints = listOf("快"),
            screen = screen,
            images = listOf(ObservationImage(970, 2133, "AAAA"))
        )
    }

    @Test
    fun passwordIsMaskedInWireJson() {
        val json = ObservationText.textPayload(sample(), emptyList())
        assertFalse(json.contains("123456"))
        assertTrue(json.contains("••••"))
    }

    @Test
    fun wireJsonHasAllTopLevelKeys() {
        val json = ObservationText.textPayload(sample(), emptyList())
        assertTrue(json.contains("\"v\":1"))
        assertTrue(json.contains("\"step\":3"))
        assertTrue(json.contains("\"goal\":\"测试\""))
        assertTrue(json.contains("\"capture_source\":\"a11y\""))
        assertTrue(json.contains("\"stale_ms\":40"))
        assertTrue(json.contains("\"bounds\":[10,20,30,40]"))
    }

    @Test
    fun historyCompactsToAtMostSix() {
        val steps = (1..10).map {
            StepRecord(it, ActionEnvelope.TapNode(it), true, "fp$it", 10L)
        }
        val compact = ObservationText.compactHistory(steps)
        assertEquals(6, compact.size)
        assertEquals(5, compact.first()["step"])
        assertEquals(10, compact.last()["step"])
        assertTrue(compact.first()["action"].toString().startsWith("tap_node"))
    }

    @Test
    fun userContentPutsTextFirstAndImagesLast() {
        val obs = sample()
        val content = ObservationText.userContent("{}", obs.images)
        assertEquals(2, content.size)
        assertEquals("text", content[0]["type"])
        assertEquals("image_url", content[1]["type"])
        val url = (content[1]["image_url"] as Map<*, *>)["url"] as String
        assertTrue(url.startsWith("data:image/jpeg;base64,"))
    }

    @Test
    fun userContentCapsImagesAtTwo() {
        val content = ObservationText.userContent("{}", listOf(
            ObservationImage(10, 10, "A"), ObservationImage(10, 10, "B"), ObservationImage(10, 10, "C")
        ))
        // 1 段文字 + 最多 2 张图（取最后两张）
        assertEquals(3, content.size)
        assertEquals("image_url", content[1]["type"])
        assertEquals("image_url", content[2]["type"])
        val urls = content.drop(1).map { ((it["image_url"] as Map<*, *>)["url"] as String) }
        assertTrue(urls.none { it.contains("base64,A") })
        assertTrue(urls.any { it.contains("base64,B") })
        assertTrue(urls.any { it.contains("base64,C") })
    }
}

class BudgetResetTest {

    @Test
    fun resetAppliesNewLimits() {
        val b = Budget()
        b.reset(maxSteps = 2, maxMinutes = 5, maxCostCny = 2.0)
        b.start(0L)
        assertEquals(null, b.exceedReason(0L))
        b.onStep(0L)
        b.onStep(0L)
        assertEquals(StopReason.STEP_LIMIT, b.exceedReason(0L))
    }

    @Test
    fun outOfRangeCostNumberBounds() {
        val b = Budget()
        b.start(0L)
        b.onCost(100.0)
        assertEquals(StopReason.COST_LIMIT, b.exceedReason(0L))
    }

    @Test
    fun actionKeyForUnknownKeepsType() {
        assertEquals("tap_node:5", ActionParser.actionKey(ActionEnvelope.TapNode(5)))
    }
}
