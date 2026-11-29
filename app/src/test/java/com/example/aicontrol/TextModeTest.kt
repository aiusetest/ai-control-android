package com.example.aicontrol

import com.example.aicontrol.ui.theme.TextMode
import com.example.aicontrol.ui.theme.formatColorHex
import com.example.aicontrol.ui.theme.parseColorHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextModeTest {

    @Test
    fun `parse known modes`() {
        assertEquals(TextMode.LIGHT, TextMode.parse("light"))
        assertEquals(TextMode.DARK, TextMode.parse("dark"))
        assertEquals(TextMode.CUSTOM, TextMode.parse("custom"))
        assertEquals(TextMode.SYSTEM, TextMode.parse("system"))
    }

    @Test
    fun `parse is case and space insensitive and falls back`() {
        assertEquals(TextMode.DARK, TextMode.parse("  DARK "))
        assertEquals(TextMode.CUSTOM, TextMode.parse("Custom"))
        assertEquals(TextMode.SYSTEM, TextMode.parse(null))
        assertEquals(TextMode.SYSTEM, TextMode.parse(""))
        assertEquals(TextMode.SYSTEM, TextMode.parse("rainbow"))
    }

    @Test
    fun `parse color hex accepts 6 and 8 digits`() {
        assertEquals(0xFF1A1C1EL, parseColorHex("#1A1C1E"))
        assertEquals(0xFF1A1C1EL, parseColorHex("1A1C1E"))
        assertEquals(0xFF1A1C1EL, parseColorHex(" #1a1c1e "))
        assertEquals(0x801A1C1EL, parseColorHex("#801A1C1E"))
    }

    @Test
    fun `parse color hex rejects invalid input`() {
        assertNull(parseColorHex(null))
        assertNull(parseColorHex(""))
        assertNull(parseColorHex("#12345"))
        assertNull(parseColorHex("#1234567"))
        assertNull(parseColorHex("#GGGGGG"))
    }

    @Test
    fun `format color hex round trips`() {
        assertEquals("#1A1C1E", formatColorHex(0xFF1A1C1EL))
        assertEquals("#FFFFFF", formatColorHex(0xFFFFFFFFL))
        assertEquals("#000000", formatColorHex(0xFF000000L))
        val parsed = parseColorHex("#E3E2E6")!!
        assertEquals("#E3E2E6", formatColorHex(parsed))
    }
}
