package com.example.agroledger.feature.productioncycle

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.validation.*
import com.example.agroledger.feature.crop.*
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.feature.expense.expenseHistory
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
                            else -> {
                                Text(str(R.string.positions, s.positions.data.orEmpty().size))
                                Text(str(R.string.total, s.total.toString()))
                                if (s.positions.data.isNullOrEmpty()) Text(str(R.string.no_positions))
                            }
                        }
                    }
                }
            }
            items(s.positions.data.orEmpty(), key = { it.cycle.id.toString() }) { row ->
                Card({ details(row.cycle.id) }, Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) { Position(row) }
                }
            }
        }
    }
}

@Composable
fun DetailsScreen(vm: DetailsViewModel, id: UUID, back: () -> Unit, edit: () -> Unit,
                  createExpense: () -> Unit, editExpense: (UUID) -> Unit) {
    LaunchedEffect(id) { vm.load(id) }
    val s by vm.state.collectAsStateWithLifecycle()
    val history by vm.expenseState.collectAsStateWithLifecycle()
    val row = s.data
    Page(str(R.string.details), back) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            item {
                when {
                    s.loading -> CircularProgressIndicator()
                    s.failed -> Retry({ vm.load(id) })
                    row == null -> ErrorLabel(R.string.missing)
                    else -> {
                        Text(status(row.seasonName, row.seasonStatus))
                        Position(row)
                        Button(edit) { Text(str(R.string.season_edit)) }
                        FilledTonalButton(createExpense) { Text(str(R.string.add_expense)) }
                        when {
                            history.loading -> CircularProgressIndicator()
                            history.failed -> Retry({ vm.loadExpenses(id) }, R.string.expenses_failed)
                        }
                    }
                }
            }
            if (row != null) history.data?.let { expenseHistory(it, R.string.no_expenses, editExpense) }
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
