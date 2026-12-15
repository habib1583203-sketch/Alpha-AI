package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val AlphaDarkColorScheme =
    darkColorScheme(
        primary = AlphaGold,
        onPrimary = AlphaDeepBlack,
        primaryContainer = AlphaCharcoalElevated,
        onPrimaryContainer = AlphaChampagneGold,
        secondary = AlphaChampagneGold,
        onSecondary = AlphaDeepBlack,
        secondaryContainer = AlphaCharcoal,
        onSecondaryContainer = AlphaSoftWhite,
        background = AlphaDeepBlack,
        onBackground = AlphaSoftWhite,
        surface = AlphaCharcoal,
        onSurface = AlphaSoftWhite,
        surfaceVariant = AlphaCharcoalElevated,
        onSurfaceVariant = AlphaGray,
        outline = AlphaHairline,
        error = AlphaError,
        onError = AlphaSoftWhite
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
