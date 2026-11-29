package com.example.aicontrol

import com.example.aicontrol.agent.Budget
import com.example.aicontrol.agent.LoopGuard
import com.example.aicontrol.agent.StopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BudgetLoopGuardTest {

    @Test
    fun `budget stops on step limit`() {
        val b = Budget(maxSteps = 3, maxMinutes = 10, maxCostCny = 100.0)
        b.start(0L)
        b.onStep(10)
        b.onStep(20)
        assertNull(b.exceedReason(30))
        b.onStep(30)
        assertEquals(StopReason.STEP_LIMIT, b.exceedReason(40))
    }

    @Test
    fun `budget stops on time limit`() {
        val b = Budget(maxSteps = 100, maxMinutes = 1, maxCostCny = 100.0)
        b.start(0L)
        assertNull(b.exceedReason(30_000))
        assertEquals(StopReason.TIME_LIMIT, b.exceedReason(61_000))
    }

    @Test
    fun `budget stops on cost limit`() {
        val b = Budget(maxSteps = 100, maxMinutes = 10, maxCostCny = 0.05)
        b.start(0L)
        b.onCost(0.03)
        assertNull(b.exceedReason(10))
        b.onCost(0.03)
        assertEquals(StopReason.COST_LIMIT, b.exceedReason(10))
    }

    @Test
    fun `budget stop blocks further checks`() {
        val b = Budget(maxSteps = 100, maxMinutes = 100, maxCostCny = 100.0)
        b.start(0L)
        b.stop()
        assertEquals(StopReason.ERROR, b.exceedReason(10))
    }

    @Test
    fun `loop guard triggers after three identical steps`() {
        val g = LoopGuard(limit = 3)
        assertFalse(g.observe("tap:1,2", "fp-a", 0))
        assertFalse(g.observe("tap:1,2", "fp-a", 0))
        assertTrue(g.observe("tap:1,2", "fp-a", 0))
    }

    @Test
    fun `loop guard resets on different screen`() {
        val g = LoopGuard(limit = 3)
        g.observe("tap:1,2", "fp-a", 0)
        g.observe("tap:1,2", "fp-a", 0)
        assertFalse(g.observe("tap:1,2", "fp-b", 0))
        assertFalse(g.observe("tap:1,2", "fp-b", 0))
        assertTrue(g.observe("tap:1,2", "fp-b", 0))
    }

    @Test
    fun `loop guard counts repeated errors too`() {
        val g = LoopGuard(limit = 3)
        assertFalse(g.observe("tap:1,2", "fp-a", 40))
        assertFalse(g.observe("tap:1,2", "fp-a", 40))
        assertTrue(g.observe("tap:1,2", "fp-a", 40))
    }
}
