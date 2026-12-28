package com.example.agroledger.feature.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.navigation3.runtime.NavKey
import com.example.agroledger.R
import com.example.agroledger.feature.expense.ExpenseMode
import com.example.agroledger.feature.harvest.HarvestMode
import com.example.agroledger.feature.sale.SaleMode
import com.example.agroledger.ui.theme.Spacing
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RootSheet(panel: Panel, localActions: Boolean, dismiss: () -> Unit, choose: (NavKey) -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val season = panel.seasonId
    val actions = if (season == null) listOf(
        R.string.season_title to Seasons,
        R.string.directories to Catalog,
        R.string.expense_categories to Categories,
        R.string.settings_title to Settings,
    ) else listOf(
        R.string.journal_expense to ExpenseRoute(ExpenseMode.SEASON, season.toString()),
        R.string.journal_harvest to HarvestRoute(HarvestMode.SEASON, season.toString()),
        (if (panel.mode == null) R.string.sale_action else R.string.sale_add) to
            SaleFormRoute(SaleMode.SEASON, season.toString()),
    )
    fun enabled(route: NavKey) = season == null || localActions || route is SaleFormRoute
    val start = actions.indexOfFirst { enabled(it.second) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = state) {
        val first = remember { FocusRequester() }
        val last = remember { FocusRequester() }
        val window = LocalWindowInfo.current
        LaunchedEffect(state, start) {
            snapshotFlow { window.isWindowFocused && state.isVisible }.first { it }
            first.requestFocus()
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(Spacing.s4),
            verticalArrangement = Arrangement.spacedBy(Spacing.s2)) {
            Text(str(if (season == null) R.string.nav_menu else R.string.journal_choose),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            actions.forEachIndexed { index, (label, route) ->
                val focus = if (index == start) Modifier.focusProperties { previous = last }.focusRequester(first)
                    else Modifier
                FilledTonalButton({ if (enabled(route)) choose(route) },
                    Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).then(focus),
                    enabled = enabled(route)) { Text(str(label)) }
            }
            TextButton(dismiss, Modifier.fillMaxWidth().focusProperties { next = first }.focusRequester(last)) {
                Text(str(R.string.season_cancel))
            }
        }
    }
}
