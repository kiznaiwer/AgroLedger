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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.flow.first
import com.example.agroledger.ui.components.EquivalentHint
import com.example.agroledger.ui.theme.Spacing
import java.util.UUID

private enum class Picker { SEASON, CROP, VARIETY }

private class Opening(val type: Picker, val restoreFocus: () -> Unit)

@Composable
internal fun FormScreen(vm: CycleFormViewModel, mode: Mode, id: UUID, active: () -> Boolean, back: () -> Unit) {
    LaunchedEffect(vm, mode, id) { vm.start(mode, id) }
    val s by vm.state.collectAsStateWithLifecycle()
    val editor by vm.editor.state.collectAsStateWithLifecycle()
    val d = s.draft
    val choices = s.choices.data
    var picker by remember(vm, id, d?.season, d?.crop, s.locked, choices == null) { mutableStateOf<Opening?>(null) }
    val enabled = !s.writing && !s.finished && !s.prompting && editor.draft == null && picker == null
    val session = remember(vm, id, enabled, d?.season, d?.crop, s.locked, s.duplicate) { Any() }
    val latest by rememberUpdatedState(session)
    fun ready(): Boolean {
        val now = vm.state.value
        return latest === session && active() && !now.finished && !now.writing && !now.prompting &&
            vm.editor.state.value.draft == null && picker == null
    }
    fun leave() { if (ready()) vm.leave() }
    BackHandler { leave() }
    LaunchedEffect(s.finished, s.writing) { if (s.finished && !s.writing && active()) back() }
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.safeDrawingPadding().imePadding().padding(horizontal = Spacing.screenHorizontal)) {
            val compact = maxHeight < 240.dp
            val show = d != null && choices != null && (mode == Mode.CREATE || choices.existing != null)
            val save: @Composable () -> Unit = {
                Button({ if (ready()) vm.save() }, Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget),
                    enabled = enabled && !s.restoreRequired && s.duplicate == null &&
                        choices?.seasons?.any { it.id == d?.season } == true) {
                    Text(str(if (s.writing) R.string.season_saving else R.string.season_save))
                }
            }
            Column {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                    TextButton({ leave() }, enabled = enabled) { Text(str(R.string.back)) }
                    Text(str(if (mode == Mode.CREATE) R.string.add_crop else R.string.culture_change),
                        style = MaterialTheme.typography.headlineSmall)
                    when {
                        s.choices.loading -> CircularProgressIndicator()
                        s.choices.failed -> Retry({ if (ready()) vm.retry() })
                        !show -> ErrorLabel(R.string.missing)
                        else -> {
                            Fields(vm, s, choices, d, enabled, { ready() }) { opening ->
                                if (ready() && !vm.state.value.locked && vm.state.value.draft == d) {
                                    picker = opening
                                }
                            }
                            if (compact) save()
                        }
                    }
                }
                if (!compact && show) save()
            }
        }
    }
    picker?.let { token ->
        if (d != null && choices != null && !s.locked) key(token) {
            fun current(): Boolean {
                val now = vm.state.value
                return latest === session && active() && picker === token && !now.locked && !now.prompting &&
                    !now.writing && !now.finished && now.draft == d && now.choices.data == choices &&
                    (token.type != Picker.VARIETY || now.varieties.data == s.varieties.data)
            }
            fun close() {
                picker = null
                token.restoreFocus()
            }
            CyclePicker(token.type, choices, s.varieties.data.orEmpty(), { current() },
                { if (current()) close() },
                {
                    if (current()) {
                        close()
                        vm.addName(if (token.type == Picker.VARIETY) d.crop else null)
                    }
                },
                { selected ->
                    if (current()) {
                        close()
                        when (token.type) {
                            Picker.SEASON -> vm.season(requireNotNull(selected))
                            Picker.CROP -> vm.crop(requireNotNull(selected))
                            Picker.VARIETY -> vm.variety(selected)
                        }
                    }
                })
        }
    }
    NameDialog(vm.editor)
    s.discardToken?.let { token ->
        key(token) {
            fun current() = active() && vm.state.value.discardToken === token
            Confirm(R.string.discard, R.string.leave, { if (current()) vm.leave(true) }, { if (current()) vm.keep() })
        }
    }
    s.duplicate?.takeIf { it.confirming }?.let { offer ->
        key(offer) {
            Confirm(R.string.culture_abandon, R.string.culture_open_existing,
                { if (active()) vm.duplicateAction(offer) },
                { if (active()) vm.duplicateAction(offer, cancel = true) })
        }
    }
    s.pending?.let { pending ->
        key(pending) {
            Confirm(R.string.confirm, R.string.accept, {
                if (active() && vm.state.value.pending === pending) vm.save(true)
            }, {
                if (active() && vm.state.value.pending === pending) vm.cancelConfirmation()
            }) {
                pending.missing.forEach { pair ->
                    val season = choices?.seasons?.find { it.id == pair.seasonId }
                    Text(status(season?.name ?: str(R.string.season_error_not_found), pair.status))
                }
            }
        }
    }
}

@Composable
private fun Fields(vm: CycleFormViewModel, s: FormState, data: Choices, d: Draft, enabled: Boolean,
                   ready: () -> Boolean, open: (Opening) -> Unit) {
    val retry = { if (ready()) vm.retry() }
    val season = data.seasons.find { it.id == d.season }
    val crop = data.crops.find { it.id == d.crop }
    val varieties = s.varieties.data.orEmpty()
    val variety = varieties.find { it.id == d.variety }
    val editable = enabled && !s.locked
    val seasonName = season?.let { status(it.name, it.status) } ?: str(R.string.season_error_not_found)
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s2)) {
        if (d.mode == Mode.EDIT) {
            when {
                s.harvest.loading -> Text(str(R.string.culture_check_harvests))
                s.harvest.failed -> Retry(retry, R.string.cycle_harvests_failed)
                s.harvest.data == null -> ErrorLabel(R.string.missing)
                s.harvest.data.hasHarvests -> Text(str(R.string.culture_harvest_lock))
            }
            if (s.completed) Text(str(R.string.locked))
            when {
                s.hasExpenses.loading -> Text(str(R.string.culture_check_costs))
                s.hasExpenses.failed -> Retry(retry, R.string.culture_cost_error)
                s.hasExpenses.data == true -> Text(str(R.string.culture_expense_lock))
            }
            if (s.restoreRequired) TextButton({ if (ready()) vm.restoreLinks() }, enabled = enabled) {
                Text(str(R.string.restore_links))
            }
        }
        if (d.mode == Mode.CREATE) Text(seasonName)
        else PickerButton(Picker.SEASON, vm, s, d, editable, ready, open) {
            Text(str(R.string.field, str(R.string.season), seasonName))
        }
        PickerButton(Picker.CROP, vm, s, d, editable, ready, open) {
            Text(str(R.string.field, str(R.string.crop), crop?.name ?: str(
                if (d.crop == null) R.string.choose_crop else R.string.missing_crop)))
        }
        if (crop != null) {
            when {
                s.varieties.loading -> CircularProgressIndicator()
                s.varieties.failed -> Retry(retry)
                else -> {
                    PickerButton(Picker.VARIETY, vm, s, d, editable, ready, open) {
                        Text(str(R.string.field, str(R.string.variety), variety?.name ?: str(
                            if (d.variety == null) R.string.no_variety else R.string.missing_variety)))
                    }
                    if (varieties.isEmpty()) Text(str(R.string.empty_varieties))
                }
            }
        }
        key(s.areaSession) {
            OutlinedTextField(d.area, { text ->
                val now = vm.state.value
                if (ready() && now.areaSession === s.areaSession && now.draft?.unit == d.unit) {
                    vm.area(text)
                }
            }, Modifier.fillMaxWidth(), enabled = enabled,
                singleLine = true, suffix = { Text(str(when (d.unit) {
                    AreaUnit.ARE -> R.string.culture_are
                    AreaUnit.SQUARE_METER -> R.string.sqm
                    AreaUnit.HECTARE -> R.string.culture_ha
                })) }, label = { Text(str(R.string.area)) }, isError = s.areaError != null,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
        }
        EquivalentHint(d.area, d.unit)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AreaUnit.entries.forEach { unit ->
                FilterChip(d.unit == unit, { if (ready()) vm.unit(unit) },
                    modifier = Modifier.heightIn(min = Spacing.touchTarget), enabled = enabled, label = {
                    Text(str(when (unit) {
                        AreaUnit.SQUARE_METER -> R.string.sqm
                        AreaUnit.ARE -> R.string.are
                        AreaUnit.HECTARE -> R.string.ha
                    }))
                })
            }
        }
        s.areaError?.let {
            ErrorLabel(when (it) {
                AreaError.EMPTY -> R.string.empty_area
                AreaError.NEGATIVE -> R.string.negative_area
                AreaError.FORMAT -> R.string.format_area
                AreaError.PRECISION -> R.string.precision_area
                AreaError.OVERFLOW -> R.string.overflow_area
            })
        }
        if (d.area.length > 32768) ErrorLabel(R.string.large)
        s.error?.let {
            ErrorLabel(when (it) {
                R.string.cycle_has_expenses -> R.string.culture_expense_lock
                R.string.cycle_has_harvests -> R.string.culture_harvest_lock
                else -> it
            })
        }
        s.duplicate?.let { offer ->
            ErrorLabel(R.string.culture_duplicate)
            if (offer.target == null) {
                Retry({ if (ready()) vm.duplicateAction(offer) }, R.string.culture_check_failed)
            } else {
                FilledTonalButton({ if (ready()) vm.duplicateAction(offer) }, enabled = enabled) {
                    Text(str(R.string.culture_open_existing))
                }
            }
        }
    }
}

// The return request belongs to this particular button. Removing the button disposes
// both its requester and its wait, even if an identical choice becomes available again.
@Composable
private fun PickerButton(
    type: Picker, vm: CycleFormViewModel, s: FormState, d: Draft, editable: Boolean,
    ready: () -> Boolean, open: (Opening) -> Unit, label: @Composable RowScope.() -> Unit,
) {
    val focus = remember { FocusRequester() }
    val window = LocalWindowInfo.current
    val parent = d.crop.takeIf { type == Picker.VARIETY }
    var returning by remember(vm, d.id, d.season.takeUnless { type == Picker.SEASON },
        parent, s.locked, s.writing, s.prompting) { mutableStateOf(false) }

    OutlinedButton({ open(Opening(type) { returning = true }) },
        Modifier.focusRequester(focus), enabled = editable, content = label)

    // Wait until the picker (and any inline name editor) has actually closed.
    if (returning && editable) {
        val latestDraft by rememberUpdatedState(d)
        LaunchedEffect(Unit) {
            fun current(): Boolean {
                val now = vm.state.value
                val data = now.choices.data ?: return false
                if (!ready() || now.locked || now.draft != d || latestDraft != d) return false
                if (data.seasons.none { it.id == d.season }) return false
                if (d.mode == Mode.EDIT && data.existing?.id != d.id) return false
                return type != Picker.VARIETY ||
                    (data.crops.any { it.id == parent } && now.varieties.data != null)
            }
            try {
                snapshotFlow { window.isWindowFocused || !current() }.first { it }
                if (window.isWindowFocused && current()) focus.requestFocus()
            } finally {
                returning = false
            }
        }
    }
}

@Composable
private fun CyclePicker(
    type: Picker, data: Choices, varieties: List<Variety>, current: () -> Boolean,
    dismiss: () -> Unit, add: () -> Unit, select: (UUID?) -> Unit,
) {
    val options = when (type) {
        Picker.SEASON -> data.seasons.map { it.id to status(it.name, it.status) }
        Picker.CROP -> data.crops.map { it.id to it.name }
        Picker.VARIETY -> varieties.map { it.id to it.name }
    }
    var query by remember { mutableStateOf("") }
    val rows = options.matching(query)
    Dialog(onDismissRequest = dismiss) {
        Surface(shape = MaterialTheme.shapes.large) {
            LazyColumn(Modifier.fillMaxWidth().imePadding().heightIn(max = 520.dp),
                contentPadding = PaddingValues(Spacing.s4)) {
                item {
                    val focus = remember { FocusRequester() }
                    val window = LocalWindowInfo.current
                    LaunchedEffect(focus) {
                        snapshotFlow { window.isWindowFocused }.first { it }
                        if (current()) focus.requestFocus()
                    }
                    Search(query, Modifier.focusRequester(focus)) { if (current()) query = it }
                }
                item {
                    FlowRow {
                        if (type != Picker.SEASON) TextButton(add) {
                            Text(str(if (type == Picker.CROP) R.string.add_crop else R.string.add_variety))
                        }
                        TextButton(dismiss) { Text(str(R.string.season_cancel)) }
                    }
                }
                if (type == Picker.VARIETY) item {
                    TextButton({ select(null) }) { Text(str(R.string.no_variety)) }
                }
                if (rows.isEmpty()) item {
                    Text(str(when {
                        options.isNotEmpty() -> R.string.no_matches
                        type == Picker.VARIETY -> R.string.empty_varieties
                        else -> R.string.empty_catalog
                    }))
                }
                items(rows, key = { it.first.toString() }) { option ->
                    TextButton({
                        if (current() && option in options.matching(query)) select(option.first)
                    }, Modifier.fillMaxWidth()) { Text(option.second, Modifier.fillMaxWidth()) }
                }
            }
        }
    }
}
