package com.example.agroledger.feature.expense

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
internal fun JournalModes(selected: JournalMode, select: (JournalMode) -> Unit) {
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

// The root VM outlives the dialog. Only the opening owns a token, never a draft value.
internal class FilterEditor(val vm: JournalViewModel) {
    var session by mutableStateOf<Any?>(null)
        private set

    fun open() {
        if (vm.state.value.editing != null) return
        vm.edit()
        if (vm.state.value.editing != null) session = Any()
    }

    fun apply() {
        vm.apply()
        if (vm.state.value.editing == null) session = null
    }

    fun close() {
        if (session == null) return
        session = null
        vm.cancel()
    }
}

@Composable
internal fun rememberFilterEditor(vm: JournalViewModel): FilterEditor {
    val editor = remember(vm) { FilterEditor(vm) }
    DisposableEffect(editor) { onDispose { editor.close() } }
    return editor
}

@Composable
internal fun FilterActions(editor: FilterEditor, s: JournalState, active: () -> Boolean = { true }) {
    OutlinedButton({ if (active()) editor.open() }) { Text(str(R.string.filters)) }
    if (s.applied.active) TextButton({ if (active()) editor.vm.reset() }) { Text(str(R.string.reset_filters)) }
}

internal fun LazyListScope.journalRows(
    vm: JournalViewModel,
    s: JournalState,
    edit: (UUID) -> Unit,
    editHarvest: (UUID) -> Unit,
) {
    val season = s.season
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

@Composable
fun JournalScreen(vm: JournalViewModel, back: () -> Unit, categories: () -> Unit,
                  create: (UUID) -> Unit, edit: (UUID) -> Unit,
                  createHarvest: (UUID) -> Unit, editHarvest: (UUID) -> Unit) {
    val s = vm.state.collectAsStateWithLifecycle().value
    val season = s.season
    val filters = rememberFilterEditor(vm)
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
                            FilterActions(filters, s)
                        }
                    }
                }
                TextButton(categories) { Text(str(R.string.expense_categories)) }
            }
            journalRows(vm, s, edit, editHarvest)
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
    FilterDialog(filters, s)
}

@Composable
internal fun FilterDialog(editor: FilterEditor, s: JournalState, active: () -> Boolean = { true }) {
    val token = editor.session ?: return
    val f = s.editing ?: return
    val vm = editor.vm

    fun dispatch(action: (ExpenseFilter) -> Unit) {
        val current = vm.state.value
        val draft = current.editing ?: return
        if (editor.session === token && active() && current.mode == s.mode &&
            current.season?.id == f.season && draft.season == f.season) {
            action(draft)
        }
    }

    key(token) {
        DisposableEffect(editor, token) {
            onDispose { if (editor.session === token) editor.close() }
        }
        AlertDialog(onDismissRequest = { dispatch { editor.close() } }, title = { Text(str(R.string.filters)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    FilterField(f.cycle != null, R.string.clear_position_filter, {
                        dispatch { vm.change(it.copy(cycle = null)) }
                    }) {
                        ExpenseChoice(R.string.details, s.positions.options(), f.cycle, R.string.any_choice) { id ->
                            dispatch { vm.change(it.copy(cycle = id)) }
                        }
                    }
                    if (s.mode == JournalMode.EXPENSES) {
                        FilterField(f.category != null, R.string.clear_category_filter, {
                            dispatch { vm.change(it.copy(category = null)) }
                        }) {
                            ExpenseChoice(R.string.category, s.categories.map { it.id to it.name },
                                f.category, R.string.any_choice) { id ->
                                dispatch { vm.change(it.copy(category = id)) }
                            }
                        }
                        TypeOptions(f.type, true) { type ->
                            dispatch { draft -> vm.change(draft.copy(type = type.takeUnless { it == draft.type })) }
                        }
                    }
                    FilterField(f.from != null, R.string.clear_period_start, {
                        dispatch { vm.change(it.copy(from = null)) }
                    }) {
                        DateField(R.string.period_start, f.from) { date -> dispatch { vm.change(it.copy(from = date)) } }
                    }
                    FilterField(f.to != null, R.string.clear_period_end, {
                        dispatch { vm.change(it.copy(to = null)) }
                    }) {
                        DateField(R.string.period_end, f.to) { date -> dispatch { vm.change(it.copy(to = date)) } }
                    }
                    if (s.invalidPeriod) ErrorLabel(R.string.season_error_date_range)
                    TextButton({ dispatch { vm.resetDraft() } }) { Text(str(R.string.reset_filters)) }
                }
            },
            confirmButton = { TextButton({ dispatch { editor.apply() } }) { Text(str(R.string.apply_filter)) } },
            dismissButton = { TextButton({ dispatch { editor.close() } }) { Text(str(R.string.season_cancel)) } })
    }
}
