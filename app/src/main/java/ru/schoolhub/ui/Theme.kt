package ru.schoolhub.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF294F96),
    onPrimary = Color.White,
    secondary = Color(0xFF43536F),
    onSecondary = Color.White,
    tertiary = Color(0xFF61459A),
    background = Color(0xFFF1F3F8),
    onBackground = Color(0xFF171D29),
    surface = Color(0xFFFAFBFE),
    onSurface = Color(0xFF171D29),
    surfaceVariant = Color(0xFFE0E5EF),
    onSurfaceVariant = Color(0xFF3D4758),
    outline = Color(0xFF6D7789)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB8C8FF),
    onPrimary = Color(0xFF18315B),
    secondary = Color(0xFFC0CBE1),
    onSecondary = Color(0xFF2C3546),
    tertiary = Color(0xFFD3C0FF),
    background = Color(0xFF20242D),
    onBackground = Color(0xFFE9ECF3),
    surface = Color(0xFF282D37),
    onSurface = Color(0xFFE9ECF3),
    surfaceVariant = Color(0xFF383F4D),
    onSurfaceVariant = Color(0xFFD0D6E2),
    outline = Color(0xFF8993A5)
)

@Composable
fun SchoolHubTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
