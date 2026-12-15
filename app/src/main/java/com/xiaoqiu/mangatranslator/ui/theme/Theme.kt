package com.xiaoqiu.mangatranslator.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val MangaTransColors = darkColorScheme(
    primary = Color(0xFFFFB4A8),
    onPrimary = Color(0xFF3B0A02),
    primaryContainer = Color(0xFF5D1F15),
    onPrimaryContainer = Color(0xFFFFDAD2),
    secondary = Color(0xFFE8BDB5),
    onSecondary = Color(0xFF442A25),
    secondaryContainer = Color(0xFF5D3F39),
    onSecondaryContainer = Color(0xFFFFDAD3),
    background = Color(0xFF111214),
    onBackground = Color(0xFFEDE8E6),
    surface = Color(0xFF1A1C20),
    onSurface = Color(0xFFEDE8E6),
    surfaceVariant = Color(0xFF26282D),
    onSurfaceVariant = Color(0xFFC2C4CA),
    outline = Color(0xFF8E9097),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3A0A06),
)

@Composable
fun MangaTransTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = MangaTransColors, content = content)
}
