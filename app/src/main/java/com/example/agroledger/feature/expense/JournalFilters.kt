package com.example.agroledger.feature.expense

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.agroledger.R
import com.example.agroledger.feature.operation.*
import com.example.agroledger.feature.productioncycle.ErrorLabel
import com.example.agroledger.feature.season.CalendarDialog
import com.example.agroledger.feature.season.displayText
import java.time.LocalDate
import kotlinx.coroutines.flow.first

internal class ReturnRequest(val context: Any)

internal class FilterEditor(val vm: JournalModel, val active: () -> Boolean) {
    val trigger = FocusRequester()
    var attached = true
    var generation by mutableStateOf(Any())
        private set
    var session: Any? = null
        private set
    var restore by mutableStateOf<ReturnRequest?>(null)
        private set

    fun current(s: JournalState) = attached && active() && vm.state.value.let {
        it.inputOwner === s.inputOwner && it.editor == null
    }

    fun selection(s: JournalState) = current(s) && vm.state.value.selectionOwner === s.selectionOwner

    fun clearSearch() {
        // Explicit clear ends this input session, even before the next frame.
        generation = Any()
        vm.search("")
    }

    fun open() {
        restore = null
        generation = Any()
        vm.edit()
        session = vm.state.value.editor
    }

    fun finish(apply: Boolean) {
        if (apply) vm.apply() else vm.cancel()
        val now = vm.state.value
        if (now.editor == null) {
            generation = Any()
            session = null
            restore = ReturnRequest(now.inputOwner)
        }
    }

    fun consume(request: Any) {
        if (restore === request) restore = null
    }

    fun detach() {
        attached = false
        if (session != null && vm.state.value.editor === session) vm.cancel()
        session = null
        restore = null
    }
}

@Composable
internal fun rememberFilterEditor(vm: JournalModel, owner: Any, active: () -> Boolean): FilterEditor {
    val latest by rememberUpdatedState(active)
    val labels = journalLabels()
    SideEffect { vm.localize(labels) }
    val editor = remember(vm, owner) { FilterEditor(vm) { latest() } }
    DisposableEffect(editor) { onDispose { editor.detach() } }
    return editor
}

@Composable
internal fun RestoreFilterFocus(editor: FilterEditor) {
    val window = LocalWindowInfo.current
    val request = editor.restore ?: return
    val active = editor.active()
    LaunchedEffect(editor, request, active) {
        try {
            if (!active) return@LaunchedEffect
            snapshotFlow { window.isWindowFocused }.first { it }
            val now = editor.vm.state.value
            if (editor.restore === request && now.inputOwner === request.context && editor.current(now)) {
                editor.trigger.requestFocus()
            }
        } finally {
            editor.consume(request)
        }
    }
}

@Composable
private fun cancelFocus(valid: () -> Boolean): Modifier {
    val focus = remember { FocusRequester() }
    val window = LocalWindowInfo.current
    LaunchedEffect(focus) {
        snapshotFlow { window.isWindowFocused }.first { it }
        if (valid()) focus.requestFocus()
    }
    return Modifier.focusRequester(focus)
}

@Composable
internal fun FilterDialog(editor: FilterEditor, s: JournalState) {
    val token = s.editor ?: return
    if (editor.session !== token) return
    val f = s.editing ?: return
    val vm = editor.vm
    key(token) {
        DisposableEffect(editor, token) {
            onDispose { if (vm.state.value.editor === token) vm.cancel() }
        }
        val layer = remember { FormLayer() }
        val triggers = remember { FormTriggers(layer) { FormFocus(token, null, false) } }
        fun valid(): Boolean {
            val now = vm.state.value
            return editor.attached && editor.active() && editor.session === token && now.editor === token &&
                now.ready && now.mode == s.mode && now.seasonId == f.season && now.editing?.season == f.season
        }
        fun dispatch(action: (ExpenseFilter) -> Unit) {
            if (valid() && layer.opening == null) vm.state.value.editing?.let(action)
        }
        fun dismiss() = dispatch { editor.finish(false) }

        @Composable fun dateField(label: Int, clear: Int, value: LocalDate?, set: (ExpenseFilter, LocalDate?) -> ExpenseFilter) {
            FilterField(value != null, clear, { dispatch { vm.change(set(it, null)) } }) {
                val text = str(R.string.field, str(label), value?.displayText() ?: str(R.string.season_date_unset))
                FormTrigger(text, triggers, true, { valid() }) { current, close ->
                    CalendarDialog(label, value, value ?: LocalDate.now(), false, DialogProperties(),
                        { if (current()) close(null) },
                        { date -> if (current()) close { dispatch { vm.change(set(it, date)) } } },
                        cancelModifier = { cancelFocus(current) })
                }
            }
        }
        Dialog(onDismissRequest = { dismiss() }) {
            Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(str(R.string.filters), style = MaterialTheme.typography.titleLarge)
                    if (s.fixed == null) {
                        FilterField(f.cycle != null, R.string.clear_position_filter, {
                            dispatch { vm.change(it.copy(cycle = null)) }
                        }) {
                            OperationChoice(R.string.details, s.positions.options(), f.cycle, R.string.any_choice,
                                triggers, true, { valid() }) { id -> dispatch { vm.change(it.copy(cycle = id)) } }
                        }
                    }
                    if (s.mode == JournalMode.EXPENSES) {
                        FilterField(f.category != null, R.string.clear_category_filter, {
                            dispatch { vm.change(it.copy(category = null)) }
                        }) {
                            OperationChoice(R.string.category, s.categories.map { it.id to it.name },
                                f.category, R.string.any_choice, triggers, true, { valid() }) { id ->
                                dispatch { vm.change(it.copy(category = id)) }
                            }
                        }
                        TypeOptions(f.type, true) { type ->
                            dispatch { draft -> vm.change(draft.copy(type = type.takeUnless { it == draft.type })) }
                        }
                    }
                    dateField(R.string.period_start, R.string.clear_period_start, f.from) { d, date -> d.copy(from = date) }
                    dateField(R.string.period_end, R.string.clear_period_end, f.to) { d, date -> d.copy(to = date) }
                    if (s.invalidPeriod) ErrorLabel(R.string.season_error_date_range)
                    TextButton({ dispatch { vm.resetDraft() } }) { Text(str(R.string.reset_filters)) }
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton({ dismiss() }, cancelFocus { valid() && layer.opening == null }) {
                            Text(str(R.string.season_cancel))
                        }
                        Button({ dispatch { editor.finish(true) } }) { Text(str(R.string.apply_filter)) }
                    }
                }
            }
        }
    }
}
