package com.example.agroledger.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.rememberTextMeasurer
import com.example.agroledger.R
import com.example.agroledger.ui.theme.AgroElevation
import com.example.agroledger.ui.theme.LocalCardColor
import com.example.agroledger.ui.theme.NumericType
import com.example.agroledger.ui.theme.Spacing

@Composable
internal fun AgroCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = LocalCardColor.current,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = AgroElevation.card,
    ) {
        Column(
            modifier = Modifier.padding(Spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(Spacing.s2),
            content = content,
        )
    }
}

/** A formatted value including its unit. Null means unavailable, never a zero or loading state. */
@Composable
internal fun Metric(label: String, value: String?, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.s1)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (value == null) {
            Text(stringResource(R.string.metric_unavailable), style = MaterialTheme.typography.bodyLarge)
        } else {
            QuantityText(value)
        }
    }
}

@Composable
private fun QuantityText(value: String) {
    val style = if (value.count(Char::isDigit) > 12) NumericType.large else NumericType.hero
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        fun fits(text: String) = measurer.measure(text, style).size.width <= constraints.maxWidth
        if (fits(value)) {
            Text(value, style = style)
        } else {
            // Keep the sign with the first group and the fraction with the last one.
            val number = value.substringBeforeLast(' ')
            val unit = value.substringAfterLast(' ', "")
            val groups = number.split('\u00A0')
            val singleLine = fits(number)
            val wrap = !singleLine && groups.all(::fits)
            val viewport = if (singleLine || wrap) Modifier else Modifier.horizontalScroll(rememberScrollState())
            Column {
                // Keep scroll semantics outside the reset that hides the individual digit groups.
                Box(viewport.clearAndSetSemantics { contentDescription = value }) {
                    if (wrap) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s1)) {
                            groups.forEach { Text(it, style = style) }
                        }
                    } else {
                        Text(number, style = style)
                    }
                }
                if (unit.isNotEmpty()) {
                    Box(Modifier.clearAndSetSemantics {}) { Text(unit, style = NumericType.body) }
                }
            }
        }
    }
}
