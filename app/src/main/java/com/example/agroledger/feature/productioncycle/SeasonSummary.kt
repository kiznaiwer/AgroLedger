package com.example.agroledger.feature.productioncycle

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.example.agroledger.R
import com.example.agroledger.domain.model.SaleTotals
import java.math.BigInteger
import com.example.agroledger.ui.components.AgroCard
import com.example.agroledger.ui.components.Metric
import com.example.agroledger.ui.formatting.formatArea
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.NumericType
import com.example.agroledger.ui.theme.Spacing

@Composable
private fun Figure(label: Int, value: String?) {
    val tag = Modifier.testTag("metric:" + str(label))
    if (value != null && (value.length > 14 || LocalDensity.current.fontScale >= 1.5f)) {
        Metric(str(label), value, tag)
    } else {
        Column(tag) {
            Text(str(label), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value ?: str(R.string.metric_unavailable), style = NumericType.body)
        }
    }
}

@Composable
internal fun SaleFigures(totals: SaleTotals?, balance: BigInteger?) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s3)) {
        Figure(R.string.metric_sold, totals?.let { formatMass(it.totalGrams) })
        Figure(R.string.metric_stock, balance?.let { formatMass(it) })
        Figure(R.string.metric_revenue, totals?.let { money(it.totalKopecks) })
    }
}

@Composable
internal fun SeasonSummary(s: Overview) {
    if (s.positions.data.isNullOrEmpty()) {
        Text(str(R.string.positions, 0))
        Text(str(R.string.no_positions))
        return
    }
    val costs = s.expenses.data?.totals
    val scale = LocalDensity.current.fontScale
    AgroCard {
        if (s.expenses.loading) Text(str(R.string.culture_wait))
        else {
            val label = str(R.string.overview_costs)
            val value = costs?.let { money(it.totalKopecks) }
            val tag = Modifier.testTag("metric:$label")
            if (value != null && value.length <= 14 && scale < 1.3f) {
                FlowRow(tag.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, style = MaterialTheme.typography.titleMedium)
                    Text(value, style = NumericType.large)
                }
            } else Metric(label, value, tag)
        }
        if (costs != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s4)) {
                Figure(R.string.op_production, money(costs.productionKopecks))
                Figure(R.string.op_selling, money(costs.sellingKopecks))
            }
        }
        HorizontalDivider()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s3),
            maxItemsInEachRow = if (scale >= 1.5f) 1 else if (scale >= 1.3f) 2 else 3) {
            Text(str(R.string.positions, s.positions.data.size), style = MaterialTheme.typography.bodyMedium)
            Figure(R.string.report_area, formatArea(s.total))
            if (s.harvests.loading) Text(str(R.string.culture_wait))
            else Figure(R.string.culture_collected, s.harvests.data?.let { formatMass(it.totalGrams) })
        }
        SaleFigures(s.sales.data?.totals, s.balance.data)
        if (s.balance.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    Text(str(R.string.overview_recent), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}
