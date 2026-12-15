package com.example.agroledger.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class ThemeMode { System, Light, Dark }

internal val LocalSemanticColors = staticCompositionLocalOf { lightSemantic }
internal val LocalCardColor = staticCompositionLocalOf<Color> { lightColors.surfaceContainerLowest }

@Composable
fun AgroLedgerTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val colors = if (dark) darkColors else lightColors
    CompositionLocalProvider(
        LocalSemanticColors provides if (dark) darkSemantic else lightSemantic,
        LocalCardColor provides if (dark) colors.surfaceContainer else colors.surfaceContainerLowest,
    ) {
        MaterialTheme(
            colorScheme = colors,
            typography = Typography,
            shapes = AgroShapes,
            content = content,
        )
    }
}

// Existing previews pass dynamicColor by name. Device palettes are disabled for «Поле».
@Suppress("UNUSED_PARAMETER")
@Composable
fun AgroLedgerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    AgroLedgerTheme(if (darkTheme) ThemeMode.Dark else ThemeMode.Light, content)
}
