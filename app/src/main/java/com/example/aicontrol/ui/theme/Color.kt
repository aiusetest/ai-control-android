package com.example.aicontrol.ui.theme

import androidx.compose.ui.graphics.Color

// ---- 品牌色 ----
val Blue80 = Color(0xFF90CAF9)
val Blue20 = Color(0xFF0D47A1)
val Teal80 = Color(0xFF80CBC4)
val Teal20 = Color(0xFF004D40)
val AccentBlue = Color(0xFF42A5F5)

// ---- 深色背景 ----
val Ink = Color(0xFF101418)
val Surface = Color(0xFF1B2129)
val SurfaceVariant = Color(0xFF232B33)

// ---- 浅色背景 ----
val LightBg = Color(0xFFF7F9FC)
val LightSurfaceVariant = Color(0xFFE9EEF5)

// ---- 文字色：浅色主题 ----
val TextPrimaryLight = Color(0xFF1A1C1E)
val TextSecondaryLight = Color(0xFF44474E)

// ---- 文字色：深色主题 ----
val TextPrimaryDark = Color(0xFFE3E2E6)
val TextSecondaryDark = Color(0xFFB8C4D0)

/**
 * 界面文字配色方案。见 docs/02-核心实现.md §13。
 *
 * - SYSTEM：跟随系统深/浅色
 * - LIGHT / DARK：强制使用对应色板
 * - CUSTOM：使用用户自定义主文字色（副文字色取 60% 透明度）
 */
enum class TextMode {
    SYSTEM,
    LIGHT,
    DARK,
    CUSTOM;

    companion object {
        /** 未知值一律回落到 SYSTEM，保证旧配置可读。 */
        fun parse(raw: String?): TextMode = when (raw?.trim()?.lowercase()) {
            "light" -> LIGHT
            "dark" -> DARK
            "custom" -> CUSTOM
            else -> SYSTEM
        }
    }
}
