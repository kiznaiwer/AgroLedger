package com.example.agroledger.feature.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.domain.validation.CatalogName
import com.example.agroledger.R
import com.example.agroledger.feature.expense.*
import com.example.agroledger.feature.harvest.HarvestMode
import com.example.agroledger.feature.sale.SaleMode
import com.example.agroledger.feature.sale.base
import com.example.agroledger.feature.operation.OperationOutcome
import com.example.agroledger.ui.theme.Spacing
import java.util.UUID
import kotlinx.coroutines.delay

internal class SaveNotice(val source: Any, val saved: OperationOutcome.Recorded) {
    val route: NavKey get() = when (saved) {
        is OperationOutcome.SaleSaved -> SaleFormRoute(SaleMode.EDIT, saved.sale.id.toString())
        is OperationOutcome.Saved -> when (saved.kind) {
            OperationOutcome.Kind.Expense -> ExpenseRoute(ExpenseMode.EDIT, saved.id.toString())
            OperationOutcome.Kind.Harvest -> HarvestRoute(HarvestMode.EDIT, saved.id.toString())
        }
    }

    @Composable
    fun journalReason(season: UUID?, model: JournalModel?, state: JournalState?, cycle: UUID? = null): Int? {
        val known = reason(season, state, cycle)
        if (known != null || state == null || model == null || !needsRow(season, state)) return known
        // This subscription starts after completion, independently of the list and its filters.
        return key(this, model) {
            val row by remember(this, model) { model.savedRow(saved) }.collectAsStateWithLifecycle(null)
            rowReason(state, journalLabels(), row)
        }
    }

    internal fun needsRow(season: UUID?, state: JournalState): Boolean {
        if (!state.ready) return false
        val search = CatalogName.parse(state.query) != null
        return when (saved) {
            is OperationOutcome.Saved -> state.seasonId == saved.season && search
            is OperationOutcome.SaleSaved -> {
                val target = saved.sale.source
                val filter = state.applied
                season == target.season && state.seasonId == season && saved.sale.base?.source == target &&
                    (filter.season == null || filter.season == season) &&
                    (search || filter.from != null || filter.to != null)
            }
        }
    }

    internal fun rowReason(state: JournalState, labels: JournalLabels, row: JournalRow?): Int? {
        if (saved is OperationOutcome.Saved) return searchReason(state.query, labels, row)
        val result = (saved as OperationOutcome.SaleSaved).sale
        if (row !is JournalRow.Sold) return null
        val sale = row.row.entry.sale
        if (sale.id != result.id || sale.cycleId != result.source.cycle ||
            result.base?.source != result.source || row.row.base() != result.base) return null
        if (!state.applied.accepts(sale)) return R.string.op_filtered
        val key = CatalogName.parse(state.query)?.key ?: return null
        return R.string.journal_outside_search.takeUnless { labels.matches(row, key) }
    }

    internal fun searchReason(query: String, labels: JournalLabels, row: JournalRow?): Int? {
        if (saved !is OperationOutcome.Saved) return null
        val key = CatalogName.parse(query)?.key ?: return null
        val confirmed = when (row) {
            null, is JournalRow.Sold -> false
            is JournalRow.Cost -> with(row.row.expense) {
                saved.kind == OperationOutcome.Kind.Expense && id == saved.id && row.row.seasonId == saved.season &&
                    cycleId == saved.cycle && date == saved.date && type == saved.type && categoryId == saved.category &&
                    saved.confirms(amountKopecks, comment)
            }
            is JournalRow.Collection -> with(row.row.harvest) {
                saved.kind == OperationOutcome.Kind.Harvest && id == saved.id && row.row.seasonId == saved.season &&
                    cycleId == saved.cycle && date == saved.date && saved.confirms(weightGrams, comment)
            }
        }
        return R.string.journal_outside_search.takeIf { confirmed && row != null && !labels.matches(row, key) }
    }

    // Only compare facts from the completed write and applied selection. A row
    // missing from the latest independent Room emission proves nothing.
    fun reason(season: UUID?, journal: JournalState? = null, cycle: UUID? = null): Int? {
        if (saved is OperationOutcome.SaleSaved) {
            val target = saved.sale.source
            if (season != null && season != target.season) return R.string.sale_saved_other
            if (journal == null) return null
            val fixed = cycle ?: journal.fixed?.cycle?.id
            if (fixed != null && fixed != target.cycle) return R.string.op_other_cycle
            if (season == null || journal.seasonId != target.season) return null
            if (!journal.mode.sales) return R.string.op_mode
            val filter = journal.applied
            return R.string.op_filtered.takeIf {
                fixed == null && (filter.season == null || filter.season == season) &&
                    filter.cycle != null && filter.cycle != target.cycle
            }
        }
        val saved = saved as OperationOutcome.Saved
        if (season != null && season != saved.season) return R.string.op_other_season
        if (cycle != null && cycle != saved.cycle) return R.string.op_other_cycle
        if (journal == null || journal.seasonId != saved.season) return null
        val visible = when (saved.kind) {
            OperationOutcome.Kind.Expense -> journal.mode.expenses
            OperationOutcome.Kind.Harvest -> journal.mode.harvests
        }
        if (!visible) return R.string.op_mode
        val filter = journal.applied
        return R.string.op_filtered.takeIf {
            (filter.cycle != null && filter.cycle != saved.cycle) ||
                (filter.from != null && saved.date < filter.from) ||
                (filter.to != null && saved.date > filter.to) ||
                (filter.category != null && filter.category != saved.category) ||
                (filter.type != null && filter.type != saved.type)
        }
    }
}

@Composable
internal fun SavedMessage(
    nav: Navigator, notice: SaveNotice, reason: Int?, available: () -> Boolean, open: (NavKey) -> Unit,
) = key(notice) {
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(notice) {
        delay(accessibility?.calculateRecommendedTimeoutMillis(
            10000L, containsText = true, containsControls = true) ?: 10000L)
        nav.dismissNotice(notice)
    }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.s4, vertical = Spacing.s1)
            .semantics { liveRegion = LiveRegionMode.Polite }) {
            val sale = (notice.saved as? OperationOutcome.SaleSaved)?.sale
            val title = when {
                sale == null -> str(R.string.op_saved)
                reason == R.string.sale_saved_other -> str(reason, sale.seasonName)
                else -> str(R.string.sale_saved)
            }
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (reason != null && reason != R.string.sale_saved_other) Text(str(reason))
            TextButton({
                if (available() && nav.notice === notice) open(notice.route)
            }, Modifier.heightIn(min = Spacing.touchTarget)) { Text(str(R.string.op_open)) }
        }
    }
}
