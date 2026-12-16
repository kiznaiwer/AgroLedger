package com.example.agroledger.feature.productioncycle

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import com.example.agroledger.R
import com.example.agroledger.domain.model.ProductionCycleDetails
import com.example.agroledger.domain.validation.Byn
import com.example.agroledger.ui.components.Metric
import com.example.agroledger.ui.formatting.formatArea
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.LocalCardColor
import com.example.agroledger.ui.theme.NumericType
import com.example.agroledger.ui.theme.Spacing
import java.math.BigInteger
import java.util.UUID

internal fun money(value: BigInteger): String {
    val amount = Byn.format(value)
    val whole = amount.substringBefore(',').reversed().chunked(3).joinToString("\u00a0").reversed()
    return "$whole,${amount.substringAfter(',')} BYN"
}

internal fun Read<Map<UUID, BigInteger>>.amount(id: UUID) = data?.getOrDefault(id, BigInteger.ZERO)

@Composable
internal fun CollectionStatus(closed: Boolean, grams: BigInteger?) {
    Text(str(when {
        !closed -> R.string.culture_open
        grams == BigInteger.ZERO -> R.string.culture_zero
        else -> R.string.details_complete
    }), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun CultureCard(row: ProductionCycleDetails, overview: Overview, open: () -> Unit) {
    val id = row.cycle.id
    val grams = overview.grams.amount(id)
    val costs = overview.costs.amount(id)
    Card(open, Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget),
        colors = CardDefaults.cardColors(containerColor = LocalCardColor.current)) {
        Column(Modifier.padding(Spacing.s3), verticalArrangement = Arrangement.spacedBy(Spacing.s1)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                Text(row.cropName, style = MaterialTheme.typography.titleMedium)
                Text(row.varietyName ?: str(R.string.no_variety), style = MaterialTheme.typography.bodyLarge)
            }
            CollectionStatus(row.cycle.harvestCompletedOn != null, grams)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s3),
                verticalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                CompactValue(R.string.area, formatArea(row.cycle.areaSquareMeters))
                CompactValue(R.string.culture_collected, grams?.let(::formatMass), overview.grams.failed)
                CompactValue(R.string.culture_cost, costs?.let(::money), overview.costs.failed)
            }
        }
    }
}

@Composable
private fun CompactValue(label: Int, value: String?, failed: Boolean = false) {
    if (value != null && value.length > 14) {
        Metric(str(label), value)
    } else {
        Column {
            Text(str(label), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (value != null) Text(value, style = NumericType.body)
            else Text(str(if (failed) R.string.culture_error else R.string.culture_wait),
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
