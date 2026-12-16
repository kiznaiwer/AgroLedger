package com.example.agroledger.feature.productioncycle

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.validation.*
import com.example.agroledger.feature.expense.DateField
import com.example.agroledger.feature.expense.expenseHistory
import com.example.agroledger.feature.harvest.HarvestPrompt
import com.example.agroledger.feature.season.displayText
import com.example.agroledger.R
import java.util.UUID
import com.example.agroledger.ui.components.Metric
import com.example.agroledger.ui.formatting.formatArea
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.Spacing

@Composable
internal fun Page(title: String, back: (() -> Unit)? = null, backEnabled: Boolean = true,
                  content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (back != null) TextButton(onClick = back, enabled = backEnabled) { Text(str(R.string.back)) }
                Text(title, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(vertical = 12.dp), maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            content()
        }
    }
}

@Composable
internal fun ErrorLabel(id: Int) = Text(str(id), color = MaterialTheme.colorScheme.error)

@Composable
internal fun Retry(action: () -> Unit, message: Int = R.string.load_failed) {
    ErrorLabel(message)
    TextButton(onClick = action) { Text(str(R.string.season_retry)) }
}

@Composable
internal fun status(name: String, value: SeasonStatus) = str(R.string.status, name, str(when (value) {
    SeasonStatus.ACTIVE -> R.string.season_status_active
    SeasonStatus.COMPLETED -> R.string.season_status_completed
    SeasonStatus.ARCHIVED -> R.string.season_status_archived
}))

@Composable
internal fun OverviewTotals(s: Overview) {
    Text(str(R.string.positions, s.positions.data.orEmpty().size))
    Text(str(R.string.total, s.total.toString()))
    if (s.positions.data.isNullOrEmpty()) Text(str(R.string.no_positions))
}

internal fun LazyListScope.cultureRows(
    s: Overview, rows: List<ProductionCycleDetails>, session: Any, details: (ProductionCycleDetails) -> Unit,
) {
    items(rows, key = { it.cycle.id.toString() }) { row ->
        key(session) { CultureCard(row, s) { details(row) } }
    }
}

@Composable
fun OverviewScreen(vm: OverviewViewModel, seasons: () -> Unit, catalog: () -> Unit,
                   create: (UUID) -> Unit, details: (UUID) -> Unit, operations: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val season = s.season
    Page(str(R.string.home)) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(seasons, Modifier.weight(1f)) { Text(str(R.string.season_title)) }
                    FilledTonalButton(catalog, Modifier.weight(1f)) { Text(str(R.string.directories)) }
                }
            }
            item { FilledTonalButton(operations) { Text(str(R.string.operations)) } }
            item {
                when {
                    s.seasons.loading -> Text(str(R.string.season_loading))
                    s.seasons.failed -> Retry(vm::retry, R.string.season_load_error)
                    s.seasons.data.isNullOrEmpty() -> Text(str(R.string.season_empty))
                    s.selection.loading -> Text(str(R.string.loading_choice))
                    s.selection.failed -> Retry(vm::retry, R.string.season_selection_load_error)
                    s.selection.data == null -> Text(str(R.string.season_no_selection))
                    season == null -> Text(str(R.string.stale))
                    else -> {
                        Text(status(season.name, season.status), style = MaterialTheme.typography.titleLarge)
                        Button({ create(season.id) }, Modifier.padding(vertical = 8.dp)) {
                            Text(str(R.string.new_cycle))
                        }
                        when {
                            s.positions.loading -> CircularProgressIndicator()
                            s.positions.failed -> Retry(vm::retry)
                            else -> OverviewTotals(s)
                        }
                    }
                }
            }
            cultureRows(s, s.positions.data.orEmpty(), vm) { details(it.cycle.id) }
        }
    }
}

internal enum class CultureSection(val title: Int) {
    Card(R.string.home), Finance(R.string.culture_finance), History(R.string.culture_history),
    Manage(R.string.culture_manage)
}

@Composable
internal fun DetailsScreen(
    vm: DetailsViewModel, id: UUID, page: CultureSection, active: () -> Boolean,
    back: () -> Unit, open: (CultureSection) -> Unit, edit: () -> Unit,
    createExpense: () -> Unit, editExpense: (UUID) -> Unit,
    createHarvest: () -> Unit, editHarvest: (UUID) -> Unit,
) {
    LaunchedEffect(id) { vm.load(id) }
    val observed by vm.state.collectAsStateWithLifecycle()
    val s = observed.takeIf { it.owner == id } ?: DetailsState()
    val row = s.position.data?.takeIf { it.cycle.id == id }
    val enabled = !s.writing && s.dialog == null
    fun ready() = active() && vm.canNavigate(id) && row != null && vm.state.value.position.data == row
    val retry = { if (active() && vm.canNavigate(id)) vm.load(id, retry = true) }
    BackHandler(enabled = s.writing) {}
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = Spacing.screenHorizontal)) {
            TextButton(back, enabled = enabled) { Text(str(R.string.back)) }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(Spacing.s3),
                contentPadding = PaddingValues(bottom = Spacing.s4)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                        if (page != CultureSection.Card) Text(str(page.title), style = MaterialTheme.typography.titleLarge)
                        when {
                            s.position.loading -> CircularProgressIndicator()
                            s.position.failed -> Retry(retry)
                            row == null -> ErrorLabel(R.string.missing)
                            else -> {
                                Text(row.cropName, style = MaterialTheme.typography.headlineSmall)
                                Text(row.varietyName ?: str(R.string.no_variety), style = MaterialTheme.typography.titleMedium)
                                Text(status(row.seasonName, row.seasonStatus))
                                if (page == CultureSection.Card || page == CultureSection.Manage) {
                                    Metric(str(R.string.area), formatArea(row.cycle.areaSquareMeters))
                                }
                                if (page != CultureSection.Finance) HarvestSummary(s, retry)
                                if (page == CultureSection.Card || page == CultureSection.Finance) {
                                    CostSummary(s.expenses, page == CultureSection.Finance, retry)
                                }
                                if (page == CultureSection.Card) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                                        Button({
                                            if (ready() && vm.state.value.source == s.source && s.source != null) createHarvest()
                                        }, enabled = enabled && s.source != null) { Text(str(R.string.details_add_harvest)) }
                                        FilledTonalButton({ if (ready()) createExpense() }, enabled = enabled) {
                                            Text(str(R.string.add_expense))
                                        }
                                    }
                                    for (target in CultureSection.entries.drop(1)) {
                                        OutlinedButton({ if (ready()) open(target) }, Modifier.fillMaxWidth(), enabled = enabled) {
                                            Text(str(target.title))
                                        }
                                    }
                                }
                                if (page == CultureSection.Manage) {
                                    if (s.writing) LinearProgressIndicator(Modifier.fillMaxWidth())
                                    if (s.conflict) ErrorLabel(R.string.culture_changed)
                                    OutlinedButton({ if (ready()) edit() }, enabled = enabled) {
                                        Text(str(R.string.culture_change))
                                    }
                                    s.source?.let { source ->
                                        Button({ if (ready()) vm.begin(source) }, enabled = enabled) {
                                            Text(str(if (source.completedOn == null) R.string.culture_complete
                                                else R.string.culture_correct))
                                        }
                                        if (source.completedOn != null) {
                                            TextButton({ if (ready()) vm.begin(source, reopen = true) }, enabled = enabled) {
                                                Text(str(R.string.details_reopen))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (row != null && page == CultureSection.History) {
                    s.snapshot.data?.harvests?.let { list ->
                        item {
                            Column {
                                Text(str(R.string.details_history), style = MaterialTheme.typography.titleMedium)
                                if (list.items.isEmpty()) Text(str(R.string.details_no_harvest))
                            }
                        }
                        items(list.items, key = { "harvest-" + it.harvest.id }) { entry ->
                            Card({
                                if (ready() && entry.harvest.cycleId == id &&
                                    vm.state.value.snapshot.data?.harvests?.items?.contains(entry) == true) {
                                    editHarvest(entry.harvest.id)
                                }
                            }, Modifier.fillMaxWidth(), enabled = enabled) {
                                Column(Modifier.padding(Spacing.s4)) {
                                    Metric(entry.harvest.date.displayText(), formatMass(entry.harvest.weightGrams))
                                    entry.harvest.comment?.let { Text(it) }
                                }
                            }
                        }
                    }
                    item {
                        Column {
                            when {
                                s.expenses.loading -> CircularProgressIndicator()
                                s.expenses.failed -> Retry(retry, R.string.culture_cost_error)
                                else -> HorizontalDivider()
                            }
                        }
                    }
                    s.expenses.data?.let { list ->
                        expenseHistory(list, R.string.no_expenses) { key ->
                            val old = list.items.find { it.expense.id == key && it.expense.cycleId == id }
                            if (ready() && old != null && vm.state.value.expenses.data?.items?.contains(old) == true) {
                                editExpense(key)
                            }
                        }
                    }
                }
            }
        }
    }
    s.dialog?.let { dialog ->
        key(dialog) { CompletionPrompt(vm, dialog, requireNotNull(row).seasonName, active) }
    }
}

@Composable
private fun HarvestSummary(s: DetailsState, retry: () -> Unit) {
    val snapshot = s.snapshot.data
    when {
        s.snapshot.loading -> CircularProgressIndicator()
        s.snapshot.failed -> Retry(retry, R.string.details_harvest_failed)
        snapshot == null || s.source == null -> Retry(retry, R.string.missing)
        else -> {
            Metric(str(R.string.details_total), formatMass(snapshot.harvests.totalGrams))
            CollectionStatus(snapshot.harvestCompletedOn != null, snapshot.harvests.totalGrams)
            snapshot.harvestCompletedOn?.let { Text(str(R.string.field, str(R.string.details_date), it.displayText())) }
        }
    }
}

@Composable
private fun CostSummary(expenses: Read<ExpenseList>, breakdown: Boolean, retry: () -> Unit) {
    when {
        expenses.loading -> CircularProgressIndicator()
        expenses.failed -> Retry(retry, R.string.culture_cost_error)
        expenses.data != null -> {
            val totals = expenses.data.totals
            Metric(str(R.string.culture_normal_cost), money(totals.totalKopecks))
            if (breakdown) {
                Metric(str(R.string.culture_production), money(totals.productionKopecks))
                Metric(str(R.string.culture_selling), money(totals.sellingKopecks))
            }
            if (expenses.data.items.isEmpty()) Text(str(R.string.no_expenses))
        }
    }
}

@Composable
private fun CompletionPrompt(vm: DetailsViewModel, dialog: CompletionDialog, season: String, active: () -> Boolean) {
    val accept = { if (active()) vm.confirm(dialog) }
    val cancel = { if (active()) vm.cancel(dialog) }
    val request = dialog.request
    when {
        request != null -> HarvestPrompt(request, season, accept, cancel)
        dialog.date == null -> Confirm(R.string.details_reopen_title, R.string.details_resume, accept, cancel) {
            Text(str(R.string.details_reopen_body, requireNotNull(dialog.source.completedOn).displayText()))
            dialog.error?.let { ErrorLabel(it) }
        }
        else -> {
            val correcting = dialog.source.completedOn != null
            Confirm(if (correcting) R.string.details_correct else R.string.details_finish_title,
                if (correcting) R.string.season_save else R.string.season_complete, accept, cancel) {
                DateField(R.string.details_date, dialog.date) { if (active()) vm.changeDate(dialog, it) }
                dialog.error?.let { ErrorLabel(it) }
            }
        }
    }
}

@Composable
internal fun Confirm(title: Int, positive: Int, accept: () -> Unit, cancel: () -> Unit,
                     body: @Composable () -> Unit = {}) {
    AlertDialog(onDismissRequest = cancel, title = { Text(str(title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { body() } },
        confirmButton = { TextButton(accept) { Text(str(positive)) } },
        dismissButton = { TextButton(cancel) {
            Text(str(if (title == R.string.discard) R.string.stay else R.string.season_cancel))
        } })
}
