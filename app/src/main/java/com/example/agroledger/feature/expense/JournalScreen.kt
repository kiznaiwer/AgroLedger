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
import com.example.agroledger.domain.validation.MassUnit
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
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ExpenseSummary(list.totals, breakdown = true)
            if (list.items.isEmpty()) Text(str(emptyMessage))
        }
    }
    items(list.items, key = { "expense:${it.expense.id}" }) { row ->
        Card({ edit(row.expense.id) }, Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) { ExpenseInfo(row) }
        }
    }
}

@Composable
internal fun HarvestInfo(row: HarvestDetails, showPosition: Boolean = true) {
    Text(str(R.string.journal_dated_mass, row.harvest.date.displayText(), MassUnit.KILOGRAM.format(row.harvest.weightGrams)),
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    if (showPosition) Text(positionName(row.cropName, row.varietyName))
    row.harvest.comment?.let { Text(it) }
}

@Composable
private fun JournalModes(selected: JournalMode, select: (JournalMode) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        JournalMode.entries.forEach { mode ->
            val label = when (mode) {
                JournalMode.ALL -> R.string.any_choice
                JournalMode.EXPENSES -> R.string.journal_expenses
                JournalMode.HARVEST -> R.string.journal_harvest
            }
            FilterChip(selected == mode, { select(mode) }, label = { Text(str(label)) },
                leadingIcon = if (selected == mode) ({ Text(str(R.string.journal_selected)) }) else null)
        }
    }
}

@Composable
private fun ExpenseSummary(totals: ExpenseTotals, breakdown: Boolean) {
    Text(str(R.string.expense_total, Byn.format(totals.totalKopecks)),
        style = MaterialTheme.typography.titleLarge)
    if (breakdown) {
        Text(str(R.string.production_total, Byn.format(totals.productionKopecks)))
        Text(str(R.string.selling_total, Byn.format(totals.sellingKopecks)))
    }
}

@Composable
private fun JournalTotals(s: JournalState) {
    s.harvests.data?.let {
        Text(str(R.string.journal_harvest_total, MassUnit.KILOGRAM.format(it.totalGrams)),
            style = MaterialTheme.typography.titleLarge)
    }
    s.expenses.data?.let { ExpenseSummary(it.totals, breakdown = s.mode == JournalMode.EXPENSES) }
    if (s.rows.isEmpty() && s.positions.isNotEmpty()) Text(str(if (!s.empty) R.string.no_matches else when (s.mode) {
        JournalMode.ALL -> R.string.journal_empty
        JournalMode.EXPENSES -> R.string.no_expenses
        JournalMode.HARVEST -> R.string.details_no_harvest
    }))
}

@Composable
fun JournalScreen(vm: JournalViewModel, back: () -> Unit, categories: () -> Unit,
                  create: (UUID) -> Unit, edit: (UUID) -> Unit,
                  createHarvest: (UUID) -> Unit, editHarvest: (UUID) -> Unit) {
    val s = vm.state.collectAsStateWithLifecycle().value
    val season = s.season
    var choice by remember(season?.id, s.mode, s.failed, s.loading) { mutableStateOf<Any?>(null) }
    fun add(action: (UUID) -> Unit) {
        val current = vm.state.value
        if (season != null && current.season?.id == season.id && current.mode == s.mode &&
            !current.loading && !current.failed && current.positions.isNotEmpty()) action(season.id)
    }
    Page(str(R.string.operations), back) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            item {
                if (season != null) {
                    Text(status(season.name, season.status), style = MaterialTheme.typography.titleLarge)
                    JournalModes(s.mode, vm::select)
                }
                when {
                    s.message != null -> Text(str(requireNotNull(s.message)))
                    s.failed -> Retry(vm::retry)
                    s.loading -> CircularProgressIndicator()
                    s.positions.isEmpty() -> Text(str(R.string.no_positions))
                    season != null -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (s.mode) {
                                JournalMode.ALL -> Button({ choice = Any() }) { Text(str(R.string.journal_add)) }
                                JournalMode.EXPENSES -> Button({ add(create) }) { Text(str(R.string.add_expense)) }
                                JournalMode.HARVEST -> Button({ add(createHarvest) }) { Text(str(R.string.details_add_harvest)) }
                            }
                            OutlinedButton(vm::edit) { Text(str(R.string.filters)) }
                            if (s.applied.active) TextButton(vm::reset) { Text(str(R.string.reset_filters)) }
                        }
                    }
                }
                TextButton(categories) { Text(str(R.string.expense_categories)) }
            }
            if (!s.failed && !s.loading && season != null) item { JournalTotals(s) }
            items(s.rows, key = { it.key }) { entry ->
                Card({
                    if (vm.state.value.season?.id == season?.id && entry in vm.state.value.rows) {
                        when (entry) {
                            is JournalRow.Cost -> edit(entry.row.expense.id)
                            is JournalRow.Collection -> editHarvest(entry.row.harvest.id)
                        }
                    }
                }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        when (entry) {
                            is JournalRow.Cost -> ExpenseInfo(entry.row)
                            is JournalRow.Collection -> HarvestInfo(entry.row)
                        }
                    }
                }
            }
        }
    }
    val dialog = choice
    if (dialog != null && s.positions.isNotEmpty()) {
        fun choose(action: (UUID) -> Unit) {
            if (choice !== dialog) return
            choice = null
            add(action)
        }
        AlertDialog(onDismissRequest = { if (choice === dialog) choice = null }, title = { Text(str(R.string.journal_choose)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedButton({ choose(create) }, Modifier.fillMaxWidth()) {
                        Text(str(R.string.journal_expense))
                    }
                    OutlinedButton({ choose(createHarvest) }, Modifier.fillMaxWidth()) {
                        Text(str(R.string.journal_harvest))
                    }
                }
            },
            confirmButton = { TextButton({ if (choice === dialog) choice = null }) { Text(str(R.string.season_cancel)) } })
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
                if (s.mode == JournalMode.EXPENSES) {
                    FilterField(f.category != null, R.string.clear_category_filter, { vm.change(f.copy(category = null)) }) {
                        ExpenseChoice(R.string.category, s.categories.map { it.id to it.name }, f.category, R.string.any_choice) {
                            vm.change(f.copy(category = it))
                        }
                    }
                    TypeOptions(f.type, true) { vm.change(f.copy(type = it.takeUnless { it == f.type })) }
                }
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
