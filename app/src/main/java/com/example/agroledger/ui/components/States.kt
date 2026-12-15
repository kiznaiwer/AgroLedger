package com.example.agroledger.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.example.agroledger.R
import com.example.agroledger.domain.validation.AreaUnit
import com.example.agroledger.domain.validation.MassUnit
import com.example.agroledger.ui.formatting.areaEquivalent
import com.example.agroledger.ui.formatting.massEquivalent
import com.example.agroledger.ui.theme.LocalSemanticColors
import com.example.agroledger.ui.theme.Spacing

internal enum class StatusTone { Neutral, Positive, Warning, Negative }

@Composable
internal fun StatusText(text: String, tone: StatusTone, modifier: Modifier = Modifier) {
    val colors = LocalSemanticColors.current
    val color = when (tone) {
        StatusTone.Neutral -> colors.neutral
        StatusTone.Positive -> colors.positive
        StatusTone.Warning -> colors.warning
        StatusTone.Negative -> colors.negative
    }
    Text(text, modifier, color = color, style = MaterialTheme.typography.titleSmall)
}

@Composable
internal fun LoadingState(label: String, modifier: Modifier = Modifier) {
    Column(
        modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Spacing.s2),
    ) {
        CircularProgressIndicator()
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun EmptyState(
    title: String,
    explanation: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.s2)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(explanation, style = MaterialTheme.typography.bodyLarge)
        Button(
            onClick = onAction,
            modifier = Modifier.sizeIn(minWidth = Spacing.touchTarget, minHeight = Spacing.touchTarget),
        ) { Text(actionLabel) }
    }
}

@Composable
internal fun FieldMessage(text: String, isError: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Text(
        text = text,
        modifier = modifier.padding(top = Spacing.s1).semantics {
            if (isError) {
                error(text)
                liveRegion = LiveRegionMode.Polite
            }
        },
        color = if (isError) colors.error else colors.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
internal fun EquivalentHint(input: String, unit: MassUnit, modifier: Modifier = Modifier) {
    EquivalentHint(massEquivalent(input, unit), modifier)
}

@Composable
internal fun EquivalentHint(input: String, unit: AreaUnit, modifier: Modifier = Modifier) {
    EquivalentHint(areaEquivalent(input, unit), modifier)
}

@Composable
private fun EquivalentHint(value: String?, modifier: Modifier) {
    if (value != null) {
        FieldMessage(stringResource(R.string.quantity_equivalent, value), isError = false, modifier = modifier)
    }
}
