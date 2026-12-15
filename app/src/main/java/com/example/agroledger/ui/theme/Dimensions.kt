package com.example.agroledger.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

internal val AgroShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

internal object Spacing {
    val s1 = 4.dp
    val s2 = 8.dp
    val s3 = 12.dp
    val s4 = 16.dp
    val s5 = 24.dp
    val s6 = 32.dp
    val screenHorizontal = 16.dp
    val cardPadding = 16.dp
    val listItemMinHeight = 56.dp
    val touchTarget = 48.dp
    val textFieldMinHeight = 56.dp
    val extendedFabHeight = 56.dp
    val navigationBarMinHeight = 80.dp
}

internal object AgroIconSize {
    val default = 24.dp
    val inChip = 20.dp
}

internal object AgroElevation {
    val card = 0.dp
    val stickySaveBar = 1.dp
    val fab = 3.dp
}
