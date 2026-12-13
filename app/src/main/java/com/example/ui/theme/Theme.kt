package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val AlphaDarkColorScheme =
    darkColorScheme(
        primary = AlphaElectricBlue,
        onPrimary = Color.White,
        primaryContainer = AlphaElectricBlueDark,
        onPrimaryContainer = Color.White,
        secondary = AlphaElectricBlueLight,
        onSecondary = Color.Black,
        background = AlphaBlack,
        onBackground = AlphaTextPrimary,
        surface = AlphaSurface,
        onSurface = AlphaTextPrimary,
        surfaceVariant = AlphaSurfaceVariant,
        onSurfaceVariant = AlphaTextSecondary,
        outline = AlphaOutline,
        error = AlphaError,
        onError = Color.White
    )

@Composable
fun AlphaAITheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = AlphaDarkColorScheme,
        typography = Typography,
        content = content
    )
}
