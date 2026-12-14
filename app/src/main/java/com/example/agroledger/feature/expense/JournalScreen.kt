package com.example.agroledger.feature.expense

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
import com.example.agroledger.domain.validation.Byn
import com.example.agroledger.feature.crop.Search
import com.example.agroledger.feature.crop.matching
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.feature.season.displayText
import java.util.UUID
import androidx.compose.foundation.lazy.LazyListScope

@Composable
internal fun ExpenseInfo(row: ExpenseDetails) {
    Text(str(R.string.dated_amount, row.expense.date.displayText(), Byn.format(row.expense.amountKopecks)),
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Text(row.categoryName, style = MaterialTheme.typography.titleSmall)
    Text(positionName(row.cropName, row.varietyName))
    Text(row.expense.type.label())
    row.expense.comment?.let { Text(it) }
}

internal fun LazyListScope.expenseHistory(list: ExpenseList, emptyMessage: Int, edit: (UUID) -> Unit) {
    item {
        val totals = list.totals
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(str(R.string.expense_total, Byn.format(totals.totalKopecks)),
                style = MaterialTheme.typography.titleLarge)
            Text(str(R.string.production_total, Byn.format(totals.productionKopecks)))
            Text(str(R.string.selling_total, Byn.format(totals.sellingKopecks)))
            if (list.items.isEmpty()) Text(str(emptyMessage))
        }
    }
    items(list.items, key = { it.expense.id.toString() }) { row ->
        Card({ edit(row.expense.id) }, Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) { ExpenseInfo(row) }
        }
    }
}

@Composable
fun JournalScreen(vm: JournalViewModel, back: () -> Unit, categories: () -> Unit,
                  create: (UUID) -> Unit, edit: (UUID) -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val season = s.season
    Page(str(R.string.operations), back) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            item {
                FilledTonalButton(categories) { Text(str(R.string.expense_categories)) }
                if (season != null) Text(status(season.name, season.status), style = MaterialTheme.typography.titleLarge)
                when {
                    s.message != null -> Text(str(requireNotNull(s.message)))
                    s.expenses.failed -> Retry(vm::retry)
                    s.expenses.loading -> CircularProgressIndicator()
                    s.positions.isEmpty() -> Text(str(R.string.no_positions))
                    season != null -> {
                        Button({ create(season.id) }) { Text(str(R.string.add_expense)) }
                        Row {
                            OutlinedButton(vm::edit) { Text(str(R.string.filters)) }
                            if (s.filter.active) TextButton(vm::reset) { Text(str(R.string.reset_filters)) }
                        }
                    }
                }
            }
            s.expenses.data?.let {
                expenseHistory(it, if (s.empty) R.string.no_expenses else R.string.no_matches, edit)
            }
        }
    }
    s.editing?.let { FilterDialog(vm, s, it) }
}

@Composable
private fun FilterDialog(vm: JournalViewModel, s: JournalState, f: ExpenseFilter) {
    AlertDialog(onDismissRequest = vm::cancel, title = { Text(str(R.string.filters)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                FilterField(f.cycle != null, R.string.clear_position_filter, { vm.change(f.copy(cycle = null)) }) {
                    ExpenseChoice(R.string.details, s.positions.options(), f.cycle, R.string.any_choice) {
                        vm.change(f.copy(cycle = it))
                    }
                }
                FilterField(f.category != null, R.string.clear_category_filter, { vm.change(f.copy(category = null)) }) {
                    ExpenseChoice(R.string.category, s.categories.map { it.id to it.name }, f.category, R.string.any_choice) {
                        vm.change(f.copy(category = it))
                    }
                }
                TypeOptions(f.type, true) { vm.change(f.copy(type = it.takeUnless { it == f.type })) }
                FilterField(f.from != null, R.string.clear_period_start, { vm.change(f.copy(from = null)) }) {
                    DateField(R.string.period_start, f.from) { vm.change(f.copy(from = it)) }
                }
                FilterField(f.to != null, R.string.clear_period_end, { vm.change(f.copy(to = null)) }) {
                    DateField(R.string.period_end, f.to) { vm.change(f.copy(to = it)) }
                }
                if (s.invalidPeriod) ErrorLabel(R.string.season_error_date_range)
                TextButton(vm::resetDraft) { Text(str(R.string.reset_filters)) }
            }
        },
        confirmButton = { TextButton(vm::apply) { Text(str(R.string.apply_filter)) } },
        dismissButton = { TextButton(vm::cancel) { Text(str(R.string.season_cancel)) } })
}
