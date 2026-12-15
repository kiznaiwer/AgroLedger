package com.example.agroledger.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteTest {
    @Test
    fun keyRolesMatchFieldTokens() {
        assertEquals(Color(0xFF2C6A42), lightColors.primary)
        assertEquals(Color(0xFFF6F5EF), lightColors.surface)
        assertEquals(Color.White, lightColors.surfaceContainerLowest)
        assertEquals(Color(0xFF1F6B3A), lightSemantic.positive)
        assertEquals(Color(0xFFA8261D), lightSemantic.negative)
        assertEquals(Color(0xFF805000), lightSemantic.warning)
        assertEquals(Color(0xFF8FD0A0), darkColors.primary)
        assertEquals(Color(0xFF101512), darkColors.surface)
        assertEquals(Color(0xFF1A211D), darkColors.surfaceContainer)
        assertEquals(Color(0xFF8FD0A0), darkSemantic.positive)
        assertEquals(Color(0xFFFF9A90), darkSemantic.negative)
        assertEquals(Color(0xFFF0C36A), darkSemantic.warning)
    }

    @Test
    fun lightOpaquePairsMeetContrastThresholds() = checkPairs(lightColors, lightSemantic)

    @Test
    fun darkOpaquePairsMeetContrastThresholds() = checkPairs(darkColors, darkSemantic)

    // D02_CONTRAST_REPORT.csv: 82 text and 13 non-text pairs per palette.
    private fun checkPairs(c: ColorScheme, semantic: SemanticColors) = with(c) {
        val surfaces = listOf(
            surface, surfaceDim, surfaceBright, surfaceContainerLowest, surfaceContainerLow,
            surfaceContainer, surfaceContainerHigh, surfaceContainerHighest,
        )
        for (base in surfaces) {
            for (foreground in listOf(
                onSurface, onSurfaceVariant, primary, semantic.positive, semantic.negative,
                semantic.warning, semantic.neutral,
            )) {
                contrast(foreground, base)
            }
            contrast(outline, base, 3f)
        }

        contrast(onBackground, background)
        contrast(onSurfaceVariant, surfaceVariant)
        contrast(inverseOnSurface, inverseSurface)
        contrast(inversePrimary, inverseSurface)
        contrast(onPrimary, primary)
        contrast(onPrimaryContainer, primaryContainer)
        contrast(onSecondary, secondary)
        contrast(onSecondaryContainer, secondaryContainer)
        contrast(onTertiary, tertiary)
        contrast(onTertiaryContainer, tertiaryContainer)
        contrast(onError, error)
        contrast(onErrorContainer, errorContainer)
        contrast(semantic.onWarningContainer, semantic.warningContainer)
        contrast(semantic.onPositiveContainer, semantic.positiveContainer)
        for (base in listOf(primaryFixed, primaryFixedDim)) {
            contrast(onPrimaryFixed, base)
            contrast(onPrimaryFixedVariant, base)
        }
        for (base in listOf(secondaryFixed, secondaryFixedDim)) {
            contrast(onSecondaryFixed, base)
            contrast(onSecondaryFixedVariant, base)
        }
        for (base in listOf(tertiaryFixed, tertiaryFixedDim)) {
            contrast(onTertiaryFixed, base)
            contrast(onTertiaryFixedVariant, base)
        }

        contrast(outline, primaryContainer, 3f)
        contrast(outline, secondaryContainer, 3f)
        contrast(onPrimaryContainer, primaryContainer, 3f)
        contrast(onErrorContainer, errorContainer, 3f)
        contrast(semantic.onWarningContainer, semantic.warningContainer, 3f)
        assertEquals(error, semantic.negative)
        assertEquals(errorContainer, semantic.negativeContainer)
        assertEquals(onErrorContainer, semantic.onNegativeContainer)
    }

    private fun contrast(foreground: Color, background: Color, minimum: Float = 4.5f) {
        assertEquals(1f, foreground.alpha, 0f)
        assertEquals(1f, background.alpha, 0f)
        val a = foreground.luminance()
        val b = background.luminance()
        val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        assertTrue("$foreground on $background = $ratio, minimum $minimum", ratio >= minimum)
    }
}
