package com.example.agroledger.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private fun style(size: Int, line: Int, weight: Int, spacing: Double = 0.0) = TextStyle(
    fontFamily = FontFamily.Default,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = FontWeight(weight),
    letterSpacing = spacing.sp,
)

val Typography = Typography(
    headlineSmall = style(24, 32, 400),
    titleLarge = style(22, 28, 500),
    titleMedium = style(16, 24, 500, 0.15),
    titleSmall = style(14, 20, 500, 0.1),
    bodyLarge = style(16, 24, 400, 0.5),
    bodyMedium = style(14, 20, 400, 0.25),
    bodySmall = style(12, 16, 400, 0.4),
    labelLarge = style(14, 20, 500, 0.1),
    labelMedium = style(12, 16, 500, 0.5),
    labelSmall = style(12, 16, 500, 0.5),
)

internal object NumericType {
    val hero = style(36, 44, 700).copy(fontFeatureSettings = "tnum")
    val large = style(22, 28, 600).copy(fontFeatureSettings = "tnum")
    val body = style(16, 24, 500).copy(fontFeatureSettings = "tnum")
    val small = style(14, 20, 500).copy(fontFeatureSettings = "tnum")
}
