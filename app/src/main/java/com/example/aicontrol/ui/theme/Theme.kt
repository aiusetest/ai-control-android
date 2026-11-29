package com.example.aicontrol.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkScheme = darkColorScheme(
    primary = Blue80,
    secondary = Teal80,
    background = Ink,
    surface = Surface,
    onBackground = TextPrimaryDark,
    onSurface = TextPrimaryDark,
    onSurfaceVariant = TextSecondaryDark,
    surfaceVariant = SurfaceVariant
)

private val LightScheme = lightColorScheme(
    primary = Blue20,
    secondary = Teal20,
    background = LightBg,
    surface = Color.White,
    onBackground = TextPrimaryLight,
    onSurface = TextPrimaryLight,
    onSurfaceVariant = TextSecondaryLight,
    surfaceVariant = LightSurfaceVariant
)

/** 尺寸内建兜底，不引入 material-icons-extended。 */
val AppTypography = Typography()

/**
 * 应用主题。
 *
 * [textMode] 为 CUSTOM 时用 [customText] 覆盖主文字色，副文字色取同色 60% 透明度；
 * LIGHT / DARK 强制使用对应色板；SYSTEM 跟随系统。
 */
@Composable
fun AiControlTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    textMode: TextMode = TextMode.SYSTEM,
    customText: Long? = null,
    content: @Composable () -> Unit
) {
    val useDark = when (textMode) {
        TextMode.LIGHT -> false
        TextMode.DARK -> true
        TextMode.SYSTEM, TextMode.CUSTOM -> darkTheme
    }
    var scheme = if (useDark) DarkScheme else LightScheme
    if (textMode == TextMode.CUSTOM && customText != null) {
        val primary = Color(customText)
        val secondary = Color(customText and 0x00FFFFFFL or 0x99000000L)
        scheme = scheme.copy(onBackground = primary, onSurface = primary, onSurfaceVariant = secondary)
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = AppTypography,
        content = content
    )
}
