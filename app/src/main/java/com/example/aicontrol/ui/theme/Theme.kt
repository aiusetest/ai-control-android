package com.example.aicontrol.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val DarkScheme = darkColorScheme(
    primary = Blue80,
    secondary = Teal80,
    background = Ink,
    surface = Surface,
    onSurface = androidx.compose.ui.graphics.Color.White,
    surfaceVariant = SurfaceVariant
)

private val LightScheme = lightColorScheme(
    primary = Blue20,
    secondary = Teal20
)

/** 尺寸内建兜底，不引入 material-icons-extended。 */
val AppTypography = Typography()

@Composable
fun AiControlTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        typography = AppTypography,
        content = content
    )
}
