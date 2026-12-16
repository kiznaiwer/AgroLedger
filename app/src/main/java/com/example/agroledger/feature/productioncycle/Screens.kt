package com.example.agroledger.feature.productioncycle

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.validation.*
import com.example.agroledger.feature.expense.DateField
import com.example.agroledger.feature.expense.expenseHistory
import com.example.agroledger.feature.expense.HarvestInfo
import com.example.agroledger.feature.harvest.HarvestPrompt
import com.example.agroledger.feature.season.displayText
import com.example.agroledger.R
import java.util.UUID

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
private fun Position(row: ProductionCycleDetails) {
    Text(row.cropName, style = MaterialTheme.typography.titleMedium)
    Text(row.varietyName ?: str(R.string.no_variety))
    Text(str(R.string.meters, row.cycle.areaSquareMeters.toString()),
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun OverviewTotals(s: Overview) {
    Text(str(R.string.positions, s.positions.data.orEmpty().size))
    Text(str(R.string.total, s.total.toString()))
    if (s.positions.data.isNullOrEmpty()) Text(str(R.string.no_positions))
}

internal fun LazyListScope.cultureRows(s: Overview, details: (UUID) -> Unit) {
    items(s.positions.data.orEmpty(), key = { it.cycle.id.toString() }) { row ->
        Card({ details(row.cycle.id) }, Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) { Position(row) }
        }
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
            cultureRows(s, details)
        }
    }
}

@Composable
fun DetailsScreen(vm: DetailsViewModel, id: UUID, back: () -> Unit, edit: () -> Unit,
                  createExpense: () -> Unit, editExpense: (UUID) -> Unit,
                  createHarvest: () -> Unit, editHarvest: (UUID) -> Unit) {
    LaunchedEffect(id) { vm.load(id) }
    val observed by vm.state.collectAsStateWithLifecycle()
    val s = observed.takeIf { it.owner == id } ?: DetailsState()
    val row = s.position.data
    val enabled = !s.writing && s.dialog == null
    val retry = { vm.load(id, retry = true) }
    BackHandler(enabled = s.writing) {}
    Page(str(R.string.details), { if (vm.canNavigate(id)) back() }, enabled) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            item {
                when {
                    s.position.loading -> CircularProgressIndicator()
                    s.position.failed -> Retry(retry)
                    row == null -> ErrorLabel(R.string.missing)
                    else -> {
                        Text(status(row.seasonName, row.seasonStatus))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Position(row) }
                            TextButton(edit, enabled = enabled) { Text(str(R.string.season_edit)) }
                        }
                        val snapshot = s.snapshot.data
                        when {
                            s.snapshot.loading -> CircularProgressIndicator()
                            s.snapshot.failed -> Retry(retry, R.string.details_harvest_failed)
                            snapshot == null -> ErrorLabel(R.string.missing)
                            else -> {
                                Text(str(R.string.details_total), style = MaterialTheme.typography.titleMedium)
                                Text(str(R.string.details_kg, MassUnit.KILOGRAM.format(snapshot.harvests.totalGrams)),
                                    style = MaterialTheme.typography.headlineLarge)
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(createHarvest, enabled = enabled && s.source != null) {
                                Text(str(R.string.details_add_harvest))
                            }
                            FilledTonalButton(createExpense, enabled = enabled) { Text(str(R.string.add_expense)) }
                        }
                        if (s.writing) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (s.conflict) ErrorLabel(R.string.details_changed)
                        s.source?.let { CompletionControls(vm, it, enabled) }
                    }
                }
            }
            if (row != null) {
                s.snapshot.data?.harvests?.let { list ->
                    item {
                        Text(str(R.string.details_history), style = MaterialTheme.typography.titleMedium)
                        if (list.items.isEmpty()) Text(str(R.string.details_no_harvest))
                    }
                    items(list.items, key = { "harvest-" + it.harvest.id }) { entry ->
                        Card({ editHarvest(entry.harvest.id) }, Modifier.fillMaxWidth(), enabled = enabled) {
                            Column(Modifier.padding(16.dp)) { HarvestInfo(entry, showPosition = false) }
                        }
                    }
                }
                item {
                    when {
                        s.expenses.loading -> CircularProgressIndicator()
                        s.expenses.failed -> Retry(retry, R.string.expenses_failed)
                        else -> HorizontalDivider()
                    }
                }
                s.expenses.data?.let { list ->
                    expenseHistory(list, R.string.no_expenses) { if (vm.canNavigate(id)) editExpense(it) }
                }
            }
        }
    }
    s.dialog?.let { dialog ->
        key(dialog) { CompletionPrompt(vm, dialog, requireNotNull(row).seasonName) }
    }
}

@Composable
private fun CompletionControls(vm: DetailsViewModel, source: CompletionSource, enabled: Boolean) {
    val completed = source.completedOn
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(completed != null, enabled = enabled, role = Role.Checkbox,
            onValueChange = { vm.begin(source, reopen = !it) }),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(completed != null, onCheckedChange = null, enabled = enabled)
        Text(str(R.string.details_complete), Modifier.padding(start = 12.dp))
    }
    if (completed != null) {
        Text(str(R.string.field, str(R.string.details_date), completed.displayText()))
        FlowRow {
            TextButton({ vm.begin(source) }, enabled = enabled) { Text(str(R.string.details_correct)) }
            TextButton({ vm.begin(source, reopen = true) }, enabled = enabled) {
                Text(str(R.string.details_reopen))
            }
        }
    }
}

@Composable
private fun CompletionPrompt(vm: DetailsViewModel, dialog: CompletionDialog, season: String) {
    val accept = { vm.confirm(dialog) }
    val cancel = { vm.cancel(dialog) }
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
                DateField(R.string.details_date, dialog.date) { vm.changeDate(dialog, it) }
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
