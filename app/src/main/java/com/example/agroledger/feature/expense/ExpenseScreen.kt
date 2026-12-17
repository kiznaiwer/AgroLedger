package com.example.agroledger.feature.expense

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.feature.crop.DirectoryList
import com.example.agroledger.feature.crop.DirectoryNameDialog
import com.example.agroledger.feature.productioncycle.*
import java.util.UUID
import com.example.agroledger.domain.validation.MoneyError
import com.example.agroledger.feature.operation.*
import com.example.agroledger.ui.components.AgroCard
import com.example.agroledger.ui.theme.Spacing

@Composable
fun CategoriesScreen(vm: CategoriesViewModel, back: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val rows = s.data
    if (rows == null) {
        Page(str(R.string.expense_categories), back) {
            if (s.failed) Retry(vm::retry) else CircularProgressIndicator()
        }
    } else {
        DirectoryList(str(R.string.expense_categories), R.string.add_category,
            rows.map { it.id to it.name }, back, { vm.editor.open() },
            { id, _ -> rows.find { it.id == id }?.let { vm.editor.open(it) } })
    }
    CategoryDialog(vm.editor)
}

@Composable
private fun CategoryDialog(editor: CategoryEditor, active: () -> Boolean = { true }) {
    val s = editor.state.collectAsStateWithLifecycle().value
    val d = s.draft ?: return
    val token = editor.session ?: return
    DirectoryNameDialog(token, d.name, if (d.editing) R.string.rename else R.string.add_category,
        s.writing, s.discard, s.error,
        { active() && editor.session === token && (!s.discard || editor.state.value === s) && !editor.state.value.writing && editor.state.value.discard == s.discard },
        editor::change, editor::save, editor::close, editor::keep)
}

@Composable
internal fun ExpenseScreen(
    vm: ExpenseFormViewModel, mode: ExpenseMode, owner: UUID, layer: FormLayer,
    active: () -> Boolean, back: () -> Unit, done: () -> Unit,
) {
    LaunchedEffect(vm, mode, owner) { vm.start(mode, owner) }
    val s = vm.state.collectAsStateWithLifecycle().value
    val editor by vm.editor.state.collectAsStateWithLifecycle()
    val d = s.draft
    val choices = s.choices.data
    val missing = d == null || choices == null || when (mode) {
        ExpenseMode.CYCLE -> choices.origin?.seasonId != d.season
        ExpenseMode.EDIT -> choices.existing?.expense?.id != owner
        ExpenseMode.SEASON -> choices.seasons.none { it.id == owner }
    }
    val shown = s.session
    val interaction = remember(s.session, s.writing, s.pending, layer.opening, s.prompt, editor.draft?.id) { Any() }
    val latest by rememberUpdatedState(interaction)
    fun available(): Boolean {
        val now = vm.state.value
        return latest === interaction && active() && now.session === shown && !now.writing && !now.finished &&
            now.pending == null && !now.discard && !now.reloadRequested && vm.editor.state.value.draft == null &&
            now.choices.data?.existing == choices?.existing && now.choices.data?.origin == choices?.origin &&
            now.choices.data?.seasons == choices?.seasons && now.positions == s.positions && now.conflict == s.conflict
    }
    fun current() = available() && vm.state.value.choices == s.choices
    fun ready() = current() && layer.opening == null
    val blocked = s.writing || s.finished || editor.draft != null || s.discard || s.reloadRequested ||
        s.pending != null || layer.opening != null
    LaunchedEffect(s.finished, s.writing) { if (s.finished && !s.writing && active()) done() }
    val canSave = !missing && !s.conflict && !s.positions.data.isNullOrEmpty() &&
        choices?.seasons?.any { it.id == d?.season } == true
    OperationForm(if (mode == ExpenseMode.EDIT) R.string.edit_expense else R.string.new_expense,
        { if (ready()) back() }, active, blocked, s.writing, canSave,
        if (missing) null else ({ if (ready() && canSave) vm.save() })) {
        when {
            s.choices.loading || s.finished -> CircularProgressIndicator()
            s.choices.failed -> Retry({ if (ready()) vm.retry() })
            missing -> if (s.writing) CircularProgressIndicator()
                else ErrorLabel(if (mode == ExpenseMode.CYCLE) R.string.missing_position else R.string.missing)
            else -> ExpenseFields(vm, s, choices, d, layer, !blocked, { current() }, { ready() },
                editor.draft != null, { available() })
        }
    }
    CategoryDialog(vm.editor) { active() && vm.state.value.session === shown && layer.opening == null }
    s.prompt?.let { token ->
        key(token) {
            fun valid() = active() && vm.state.value.prompt === token
            val cancel = { if (valid()) vm.cancel() }
            if (s.discard) OperationConfirm(R.string.discard, R.string.leave, {
                if (valid() && vm.state.value.discard) vm.leave(true)
            }, cancel)
            if (s.reloadRequested) OperationConfirm(R.string.reload_expense_question, R.string.reload_expense,
                { if (valid()) vm.confirmReload() }, cancel) { Text(str(R.string.reload_expense_warning)) }
        }
    }
    s.pending?.let { pending ->
        key(pending.identity) {
            val accept = { if (active()) vm.confirm(pending) }
            val cancel = { if (active() && vm.state.value.pending === pending) vm.cancel() }
            val deletion = pending.action as? ExpenseAction.Delete
            if (deletion != null && pending.missing.isEmpty()) {
                OperationConfirm(R.string.delete_question, R.string.delete_action, accept, cancel) {
                    Text(deletion.row.seasonName)
                    ExpenseInfo(deletion.row)
                    Text(str(R.string.expense_id, deletion.row.expense.id.toString()))
                }
            } else {
                OperationConfirm(R.string.confirm, R.string.accept, accept, cancel) {
                    Text(str(if (deletion == null) R.string.save_expense else R.string.delete_expense))
                    pending.missing.forEach { pair ->
                        val season = choices?.seasons?.find { it.id == pair.seasonId }
                        Text(status(season?.name ?: pair.seasonId.toString(), pair.status))
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpenseFields(
    vm: ExpenseFormViewModel, s: ExpenseFormState, data: ExpenseChoices, d: ExpenseDraft,
    layer: FormLayer, enabled: Boolean, current: () -> Boolean, ready: () -> Boolean,
    inlineOpen: Boolean, inlineAvailable: () -> Boolean,
) {
    val triggers = FormTriggers(layer) {
        val now = vm.state.value
        FormFocus(now.session, now.choices.data?.version, now.conflict)
    }
    val season = data.seasons.find { it.id == d.season }
    AgroCard {
        if (d.mode == ExpenseMode.EDIT) {
            data.existing?.let { Text(str(R.string.source_season, status(it.seasonName, it.seasonStatus))) }
            OperationChoice(R.string.target_season, data.seasons.map { it.id to status(it.name, it.status) },
                d.season, R.string.season_select, triggers, enabled, current, vm::season)
        } else if (season != null) Text(status(season.name, season.status))
        if (season == null) ErrorLabel(R.string.season_error_not_found)
        val rows = s.positions.data
        key(d.season) {
            when {
                s.positions.failed -> Retry({ if (ready()) vm.retry() })
                s.positions.loading -> CircularProgressIndicator()
                rows.isNullOrEmpty() -> Text(str(R.string.no_positions))
                else -> OperationChoice(R.string.details, rows.options(), d.cycle, R.string.choose_position,
                    triggers, enabled, current, vm::cycle)
            }
        }
        InputError(s.error?.takeIf { it == R.string.choose_position || it == R.string.missing_position },
            reveal = s.moneyError == null)
    }
    Text(str(R.string.op_fields), style = MaterialTheme.typography.bodyMedium)
    key(s.session) {
        QuantityInput(d.amount, R.string.amount, str(R.string.op_byn), enabled, when (s.moneyError) {
            MoneyError.EMPTY -> R.string.money_empty
            MoneyError.NEGATIVE -> R.string.money_negative
            MoneyError.FORMAT -> R.string.money_format
            MoneyError.PRECISION -> R.string.money_precision
            MoneyError.OVERFLOW -> R.string.money_overflow
            null -> null
        }) { if (ready()) vm.amount(it) }
    }
    Text(str(R.string.cost_type), style = MaterialTheme.typography.titleMedium)
    Text(str(R.string.op_type_hint), style = MaterialTheme.typography.bodyMedium)
    ExpenseType.entries.forEach { type ->
        Row(Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).selectable(
            d.type == type, enabled, Role.RadioButton, onClick = { if (ready()) vm.type(type) }),
            verticalAlignment = Alignment.CenterVertically) {
            RadioButton(d.type == type, onClick = null, modifier = Modifier.padding(Spacing.s2), enabled = enabled)
            Text(str(if (type == ExpenseType.PRODUCTION) R.string.op_production else R.string.op_selling))
        }
    }
    InputError(s.error?.takeIf { it == R.string.choose_type }, s.moneyError == null)
    OperationChoice(R.string.category, data.categories.map { it.id to it.name }, d.category,
        R.string.choose_category, triggers, enabled, current, vm::category)
    InputError(s.error?.takeIf { it == R.string.choose_category || it == R.string.missing_category }, s.moneyError == null)
    FormTrigger(str(R.string.add_category), triggers, enabled, inlineAvailable,
        openInline = vm::addCategory, inlineOpen = inlineOpen)
    OperationDate(R.string.expense_date, d.date, triggers, enabled, current, vm::date)
    InputError(s.error?.takeIf { it == R.string.future_date })
    CommentField(d.comment, enabled, ready, vm::comment)
    if (d.large) ErrorLabel(R.string.large)
    InputError(s.error?.takeUnless { it in listOf(R.string.choose_position, R.string.missing_position,
        R.string.choose_type, R.string.choose_category, R.string.missing_category, R.string.future_date) })
    if (s.conflict) {
        InputError(R.string.expense_changed) {
    OutlinedButton({ if (ready()) vm.requestReload() }, Modifier.fillMaxWidth(), enabled = enabled) {
                Text(str(R.string.reload_expense))
            }
        }
    }
    if (d.mode == ExpenseMode.EDIT) TextButton({ if (ready()) vm.requestDelete() }, enabled = enabled) {
        Text(str(R.string.delete_expense), color = MaterialTheme.colorScheme.error)
    }
}
