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
import com.example.agroledger.R
import com.example.agroledger.feature.expense.*
import com.example.agroledger.feature.harvest.HarvestMode
import com.example.agroledger.feature.operation.OperationOutcome
import com.example.agroledger.ui.theme.Spacing
import java.util.UUID
import kotlinx.coroutines.delay

internal class SaveNotice(val source: Any, val saved: OperationOutcome.Saved) {
    val route: NavKey get() = when (saved.kind) {
        OperationOutcome.Kind.Expense -> ExpenseRoute(ExpenseMode.EDIT, saved.id.toString())
        OperationOutcome.Kind.Harvest -> HarvestRoute(HarvestMode.EDIT, saved.id.toString())
    }

    // Only compare facts from the completed write and applied selection. A row
    // missing from the latest independent Room emission proves nothing.
    fun reason(season: UUID?, journal: JournalState? = null, cycle: UUID? = null): Int? {
        if (season != null && season != saved.season) return R.string.op_other_season
        if (cycle != null && cycle != saved.cycle) return R.string.op_other_cycle
        if (journal == null || journal.season?.id != saved.season) return null
        val expense = saved.kind == OperationOutcome.Kind.Expense
        if ((expense && journal.mode == JournalMode.HARVEST) ||
            (!expense && journal.mode == JournalMode.EXPENSES)) return R.string.op_mode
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
            Text(str(R.string.op_saved), style = MaterialTheme.typography.titleMedium)
            reason?.let { Text(str(it)) }
            TextButton({
                if (available() && nav.notice === notice) open(notice.route)
            }, Modifier.heightIn(min = Spacing.touchTarget)) { Text(str(R.string.op_open)) }
        }
    }
}
