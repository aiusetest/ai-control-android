package com.example.aicontrol

import com.example.aicontrol.agent.GoalPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalPolicyTest {

    @Test
    fun `blank goal falls back to default`() {
        assertEquals(GoalPolicy.FALLBACK, GoalPolicy.normalize(null))
        assertEquals(GoalPolicy.FALLBACK, GoalPolicy.normalize(""))
        assertEquals(GoalPolicy.FALLBACK, GoalPolicy.normalize("   "))
        assertEquals(GoalPolicy.FALLBACK, GoalPolicy.normalize("\n\t "))
    }

    @Test
    fun `goal is trimmed but inner text preserved`() {
        assertEquals("打开设置并开启深色模式", GoalPolicy.normalize("  打开设置并开启深色模式 \n"))
        assertEquals("第一行\n第二行", GoalPolicy.normalize(" 第一行\n第二行 "))
    }

    @Test
    fun `fallback detection`() {
        assertTrue(GoalPolicy.isFallback(null))
        assertTrue(GoalPolicy.isFallback(""))
        assertTrue(GoalPolicy.isFallback(GoalPolicy.FALLBACK))
        assertTrue(GoalPolicy.isFallback("  ${GoalPolicy.FALLBACK}  "))
        assertFalse(GoalPolicy.isFallback("打开设置"))
    }
}
