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
import java.util.UUID

private enum class Picker { SEASON, CROP, VARIETY }

@Composable
fun FormScreen(vm: CycleFormViewModel, mode: Mode, id: UUID, back: () -> Unit) {
    LaunchedEffect(mode, id) { vm.start(mode, id) }
    val s by vm.state.collectAsStateWithLifecycle()
    val d = s.draft
    val choices = s.choices.data
    BackHandler { vm.leave() }
    LaunchedEffect(s.finished) { if (s.finished) back() }
    Page(str(if (mode == Mode.CREATE) R.string.new_cycle else R.string.edit_cycle), { vm.leave() }) {
        when {
            s.choices.loading -> CircularProgressIndicator()
            s.choices.failed -> Retry({ vm.retry() })
            choices == null || d == null || (mode == Mode.EDIT && choices.existing == null) ->
                ErrorLabel(R.string.missing)
            else -> Fields(vm, s, choices, d)
        }
    }
    NameDialog(vm.editor)
    if (s.discard) Confirm(R.string.discard, R.string.leave, { vm.leave(true) }, vm::keep)
    s.pending?.let { pending ->
        Confirm(R.string.confirm, R.string.accept, {
            if (vm.state.value.pending === pending) vm.save(true)
        }, {
            if (vm.state.value.pending === pending) vm.cancelConfirmation()
        }) {
            pending.missing.forEach { pair ->
                val season = choices?.seasons?.find { it.id == pair.seasonId }
                Text(status(season?.name ?: str(R.string.season_error_not_found), pair.status))
            }
        }
    }
}

@Composable
private fun Fields(vm: CycleFormViewModel, s: FormState, data: Choices, d: Draft) {
    var picker by remember(s.locked) { mutableStateOf<Picker?>(null) }
    val season = data.seasons.find { it.id == d.season }
    val crop = data.crops.find { it.id == d.crop }
    val varieties = s.varieties.data.orEmpty()
    val variety = varieties.find { it.id == d.variety }
    val editable = !s.writing && !s.locked
    val seasonName = season?.let { status(it.name, it.status) } ?: str(R.string.season_error_not_found)
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (d.mode == Mode.EDIT) {
            when {
                s.harvest.loading -> Text(str(R.string.checking_cycle_harvests))
                s.harvest.failed -> Retry(vm::retry, R.string.cycle_harvests_failed)
                s.harvest.data == null -> ErrorLabel(R.string.missing)
                s.completed -> Text(str(R.string.locked))
                s.harvest.data.hasHarvests -> Text(str(R.string.cycle_has_harvests))
            }
            when {
                s.hasExpenses.loading -> Text(str(R.string.checking_expenses))
                s.hasExpenses.failed -> Retry(vm::retry, R.string.expenses_failed)
                s.hasExpenses.data == true -> Text(str(R.string.cycle_has_expenses))
            }
            if (s.restoreRequired) TextButton(vm::restoreLinks, enabled = !s.writing) {
                Text(str(R.string.restore_links))
            }
        }
        if (d.mode == Mode.CREATE) Text(seasonName)
        else OutlinedButton({ picker = Picker.SEASON }, enabled = editable) {
            Text(str(R.string.field, str(R.string.season), seasonName))
        }
        OutlinedButton({ picker = Picker.CROP }, enabled = editable) {
            Text(str(R.string.field, str(R.string.crop), crop?.name ?: str(
                if (d.crop == null) R.string.choose_crop else R.string.missing_crop)))
        }
        if (editable) TextButton({ vm.addName(null) }) { Text(str(R.string.add_crop)) }
        if (crop != null) {
            when {
                s.varieties.loading -> CircularProgressIndicator()
                s.varieties.failed -> Retry({ vm.retry() })
                else -> {
                    OutlinedButton({ picker = Picker.VARIETY }, enabled = editable) {
                        Text(str(R.string.field, str(R.string.variety), variety?.name ?: str(
                            if (d.variety == null) R.string.no_variety else R.string.missing_variety)))
                    }
                    if (varieties.isEmpty()) Text(str(R.string.empty_varieties))
                    if (editable) TextButton({ vm.addName(crop.id) }) { Text(str(R.string.add_variety)) }
                }
            }
        }
        OutlinedTextField(d.area, vm::area, Modifier.fillMaxWidth(), enabled = !s.writing,
            singleLine = true, label = { Text(str(R.string.area)) }, isError = s.areaError != null,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AreaUnit.entries.forEach { unit ->
                FilterChip(d.unit == unit, { vm.unit(unit) }, enabled = !s.writing, label = {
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
        s.error?.let { ErrorLabel(it) }
        Button({ vm.save() }, Modifier.fillMaxWidth(), enabled = !s.writing && !s.restoreRequired && season != null) {
            Text(str(if (s.writing) R.string.season_saving else R.string.season_save))
        }
    }
    if (editable) picker?.let { type ->
        val options = when (type) {
            Picker.SEASON -> data.seasons.map { it.id to status(it.name, it.status) }
            Picker.CROP -> data.crops.map { it.id to it.name }
            Picker.VARIETY -> varieties.map { it.id to it.name }
        }
        var query by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { picker = null }, confirmButton = {
            TextButton({ picker = null }) { Text(str(R.string.season_cancel)) }
        }, text = {
            Column {
                Search(query) { query = it }
                val rows = options.matching(query)
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    if (type == Picker.VARIETY) item {
                        TextButton({ vm.variety(null); picker = null }) { Text(str(R.string.no_variety)) }
                    }
                    if (rows.isEmpty()) item { Text(str(R.string.no_matches)) }
                    items(rows, key = { it.first.toString() }) { (key, name) ->
                        TextButton({
                            when (type) {
                                Picker.SEASON -> vm.season(key)
                                Picker.CROP -> vm.crop(key)
                                Picker.VARIETY -> vm.variety(key)
                            }
                            picker = null
                        }, Modifier.fillMaxWidth()) { Text(name, Modifier.fillMaxWidth()) }
                    }
                }
            }
        })
    }
}
