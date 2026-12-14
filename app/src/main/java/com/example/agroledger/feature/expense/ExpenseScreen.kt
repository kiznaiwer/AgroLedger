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
import com.example.agroledger.feature.crop.Search
import com.example.agroledger.feature.crop.matching
import com.example.agroledger.feature.productioncycle.*
import java.util.UUID
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.DialogProperties
import com.example.agroledger.domain.validation.MoneyError

@Composable
fun CategoriesScreen(vm: CategoriesViewModel, back: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    Page(str(R.string.expense_categories), back) {
        when {
            s.loading -> CircularProgressIndicator()
            s.failed -> Retry(vm::retry)
            else -> {
                Search(query) { query = it }
                val rows = remember(s.data, query) {
                    val categories = s.data.orEmpty()
                    val matches = categories.map { it.id to it.name }.matching(query).map { it.first }.toSet()
                    categories.filter { it.id in matches }
                }
                LazyColumn {
                    item {
                        Button({ vm.editor.open() }) { Text(str(R.string.add_category)) }
                        if (rows.isEmpty()) Text(str(R.string.no_matches))
                    }
                    items(rows, key = { it.id.toString() }) { row ->
                        HorizontalDivider()
                        TextButton({ vm.editor.open(row) }, Modifier.fillMaxWidth()) {
                            Text(row.name, Modifier.weight(1f))
                            Text(str(R.string.rename))
                        }
                    }
                }
            }
        }
    }
    CategoryDialog(vm.editor)
}

@Composable
private fun CategoryDialog(editor: CategoryEditor) {
    val s by editor.state.collectAsStateWithLifecycle()
    val d = s.draft ?: return
    if (s.discard) {
        Confirm(R.string.discard, R.string.leave, { editor.close(true) }, editor::keep)
        return
    }
    AlertDialog(onDismissRequest = { editor.close() },
        properties = DialogProperties(dismissOnBackPress = !s.writing, dismissOnClickOutside = !s.writing),
        title = { Text(str(if (d.editing) R.string.rename else R.string.add_category)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(d.name, editor::change, enabled = !s.writing,
                    label = { Text(str(R.string.season_name)) }, singleLine = true)
                s.error?.let { ErrorLabel(it) }
                if (d.name.length > 32768) ErrorLabel(R.string.large)
            }
        },
        confirmButton = { TextButton(editor::save, enabled = !s.writing) { Text(str(R.string.season_save)) } },
        dismissButton = { TextButton({ editor.close() }, enabled = !s.writing) { Text(str(R.string.season_cancel)) } })
}

@Composable
fun ExpenseScreen(vm: ExpenseFormViewModel, mode: ExpenseMode, owner: UUID, back: () -> Unit, done: () -> Unit) {
    LaunchedEffect(mode, owner) { vm.start(mode, owner) }
    val s by vm.state.collectAsStateWithLifecycle()
    val editor by vm.editor.state.collectAsStateWithLifecycle()
    val d = s.draft
    val choices = s.choices.data
    BackHandler(onBack = back)
    LaunchedEffect(s.finished, s.writing) { if (s.finished && !s.writing) done() }
    Page(str(if (mode == ExpenseMode.EDIT) R.string.edit_expense else R.string.new_expense), back,
        backEnabled = !s.writing && editor.draft == null) {
        when {
            s.choices.loading -> CircularProgressIndicator()
            s.choices.failed -> Retry(vm::retry)
            d == null || choices == null || (mode == ExpenseMode.EDIT && choices.existing == null) ->
                if (s.writing || s.finished) CircularProgressIndicator() else ErrorLabel(R.string.missing)
            mode == ExpenseMode.CYCLE && choices.origin?.seasonId != d.season -> ErrorLabel(R.string.missing_position)
            else -> ExpenseFields(vm, s, choices, d)
        }
    }
    CategoryDialog(vm.editor)
    if (s.discard) Confirm(R.string.discard, R.string.leave, { vm.leave(true) }, vm::cancel)
    if (s.reloadRequested) {
        Confirm(R.string.reload_expense_question, R.string.reload_expense, vm::confirmReload, vm::cancel) {
            Text(str(R.string.reload_expense_warning))
        }
    }
    s.pending?.let { pending ->
        val deletion = pending.action as? ExpenseAction.Delete
        if (deletion != null && pending.missing.isEmpty()) {
            Confirm(R.string.delete_question, R.string.delete_action, { vm.confirm(pending) }, vm::cancel) {
                Text(deletion.row.seasonName)
                ExpenseInfo(deletion.row)
                Text(str(R.string.expense_id, deletion.row.expense.id.toString()))
            }
        } else {
            Confirm(R.string.confirm, R.string.accept, { vm.confirm(pending) }, vm::cancel) {
                Text(str(if (deletion == null) R.string.save_expense else R.string.delete_expense))
                pending.missing.forEach { pair ->
                    val season = choices?.seasons?.find { it.id == pair.seasonId }
                    Text(status(season?.name ?: pair.seasonId.toString(), pair.status))
                }
            }
        }
    }
}

@Composable
private fun ExpenseFields(vm: ExpenseFormViewModel, s: ExpenseFormState, data: ExpenseChoices, d: ExpenseDraft) {
    val enabled = !s.writing && !s.finished
    val season = data.seasons.find { it.id == d.season }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (d.mode == ExpenseMode.EDIT) {
            data.existing?.let { Text(str(R.string.source_season, status(it.seasonName, it.seasonStatus))) }
            ExpenseChoice(R.string.target_season, data.seasons.map { it.id to status(it.name, it.status) },
                d.season, R.string.season_select, enabled, vm::season)
        } else if (season != null) Text(status(season.name, season.status))
        else ErrorLabel(R.string.season_error_not_found)
        when {
            s.positions.failed -> Retry(vm::retry)
            s.positions.loading -> CircularProgressIndicator()
            s.positions.data.isNullOrEmpty() -> Text(str(R.string.no_positions))
            else -> ExpenseChoice(R.string.details, s.positions.data.options(), d.cycle,
                R.string.choose_position, enabled, vm::cycle)
        }
        OutlinedTextField(d.amount, vm::amount, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            isError = s.moneyError != null, label = { Text(str(R.string.amount)) })
        s.moneyError?.let {
            ErrorLabel(when (it) {
                MoneyError.EMPTY -> R.string.money_empty
                MoneyError.NEGATIVE -> R.string.money_negative
                MoneyError.FORMAT -> R.string.money_format
                MoneyError.PRECISION -> R.string.money_precision
                MoneyError.OVERFLOW -> R.string.money_overflow
            })
        }
        TypeOptions(d.type, enabled, vm::type)
        ExpenseChoice(R.string.category, data.categories.map { it.id to it.name }, d.category,
            R.string.choose_category, enabled, vm::category)
        TextButton(vm::addCategory, enabled = enabled) { Text(str(R.string.add_category)) }
        DateField(R.string.expense_date, d.date, enabled, vm::date)
        OutlinedTextField(d.comment, vm::comment, Modifier.fillMaxWidth(), enabled = enabled,
            label = { Text(str(R.string.expense_comment)) }, maxLines = 5)
        if (d.large) ErrorLabel(R.string.large)
        s.error?.let { ErrorLabel(it) }
        if (s.conflict && enabled) {
            ErrorLabel(R.string.expense_changed)
            OutlinedButton(vm::requestReload, Modifier.fillMaxWidth()) { Text(str(R.string.reload_expense)) }
        }
        Button(vm::save, Modifier.fillMaxWidth(), enabled = enabled && !s.conflict &&
            s.positions.data != null && season != null) {
            Text(str(if (s.writing) R.string.season_saving else R.string.season_save))
        }
        if (d.mode == ExpenseMode.EDIT) TextButton(vm::requestDelete, enabled = enabled) {
            Text(str(R.string.delete_expense), color = MaterialTheme.colorScheme.error)
        }
    }
}
