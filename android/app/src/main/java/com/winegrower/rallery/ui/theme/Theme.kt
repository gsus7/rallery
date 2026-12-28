package com.winegrower.rallery.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Palette {
    val background = Color(0xFF10141A)
    val card = Color(0xFF1B222C)
    val rust = Color(0xFFC4784A)
    val sand = Color(0xFFE8C39E)
    val keep = Color(0xFF4CD787)
    val danger = Color(0xFFFF5C7A)
}

private val scheme = darkColorScheme(
    primary = Palette.rust,
    onPrimary = Color(0xFF1A120E),
    secondary = Palette.sand,
    background = Palette.background,
    onBackground = Color(0xFFE8EDF2),
    surface = Palette.background,
    onSurface = Color(0xFFE8EDF2),
    surfaceVariant = Palette.card,
    onSurfaceVariant = Color(0xFFB0B8C2),
    surfaceContainer = Palette.card,
    error = Palette.danger,
)

@Composable
fun RalleryTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
