package com.example.agroledger.feature.harvest

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.R
import com.example.agroledger.domain.validation.MassError
import com.example.agroledger.domain.validation.MassUnit
import com.example.agroledger.feature.expense.*
import com.example.agroledger.feature.productioncycle.*
import java.util.UUID

@Composable
fun HarvestScreen(vm: HarvestFormViewModel, mode: HarvestMode, owner: UUID, back: () -> Unit, done: () -> Unit) {
    LaunchedEffect(mode, owner) { vm.start(mode, owner) }
    val s by vm.state.collectAsStateWithLifecycle()
    val d = s.draft
    val data = s.context.data
    BackHandler(onBack = back)
    LaunchedEffect(s.finished, s.writing) { if (s.finished && !s.writing) done() }
    Page(str(if (mode == HarvestMode.EDIT) R.string.harvest_edit else R.string.harvest_new), back,
        backEnabled = !s.writing && !s.finished) {
        when {
            s.context.loading || s.finished -> CircularProgressIndicator()
            s.context.failed -> Retry(vm::retry)
            d == null || data?.season == null || (mode == HarvestMode.EDIT && data.existing == null) ->
                if (s.writing) CircularProgressIndicator() else ErrorLabel(R.string.missing)
            else -> HarvestFields(vm, s, d, data)
        }
    }
    s.discard?.let { Confirm(R.string.discard, R.string.leave, { vm.discard(it) }, { vm.cancel(it) }) }
    s.reload?.let {
        Confirm(R.string.reload_expense_question, R.string.reload_expense, { vm.confirmReload(it) }, { vm.cancel(it) }) {
            Text(str(R.string.harvest_replace))
        }
    }
    s.pending?.let { pending ->
        val confirm = { vm.confirm(pending) }
        val cancel = { vm.cancel(pending) }
        if (pending.request != null) {
            HarvestPrompt(pending.request, requireNotNull(data?.season).name, confirm, cancel)
        } else if (pending.action is HarvestAction.Delete) {
            Confirm(R.string.harvest_delete_question, R.string.delete_action, confirm, cancel) {
                Text(pending.action.row.seasonName)
                HarvestInfo(pending.action.row)
            }
        }
    }
}

@Composable
private fun HarvestFields(vm: HarvestFormViewModel, s: HarvestFormState, d: HarvestDraft, data: HarvestContext) {
    val enabled = s.idle && s.pending == null
    val season = requireNotNull(data.season)
    val position = data.position(d)
    var moving by rememberSaveable(d.id, d.baseVersion) { mutableStateOf(false) }
    var commenting by rememberSaveable(d.id, d.baseVersion) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(status(season.name, season.status))
        if (!data.valid(d)) ErrorLabel(R.string.harvest_context_changed)
        if (d.mode == HarvestMode.SEASON || moving) {
            if (data.positions.isEmpty()) Text(str(R.string.no_positions))
            else ExpenseChoice(R.string.details, data.positions.options(), position?.cycle?.id,
                R.string.choose_position, enabled, vm::cycle)
        } else {
            position?.let { Text(positionName(it.cropName, it.varietyName), style = MaterialTheme.typography.titleLarge) }
        }
        OutlinedTextField(d.mass, vm::mass, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = s.massError != null,
            label = { Text(str(R.string.harvest_mass)) },
            suffix = { Text(str(if (d.unit == MassUnit.KILOGRAM) R.string.harvest_kg else R.string.harvest_t)) })
        s.massError?.let {
            ErrorLabel(when (it) {
                MassError.EMPTY, MassError.NEGATIVE, MassError.ZERO -> R.string.harvest_positive
                MassError.FORMAT -> R.string.harvest_format
                MassError.PRECISION -> R.string.harvest_precision
                MassError.OVERFLOW -> R.string.harvest_overflow
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MassUnit.entries.forEach { unit ->
                FilterChip(d.unit == unit, { vm.unit(unit) }, enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp),
                    label = { Text(str(if (unit == MassUnit.KILOGRAM) R.string.harvest_kg else R.string.harvest_t)) })
            }
        }
        DateField(R.string.harvest_date, d.date, enabled, vm::date)
        s.dateError?.let { ErrorLabel(it) }
        if (commenting || d.comment.isNotEmpty()) {
            OutlinedTextField(d.comment, { commenting = true; vm.comment(it) }, Modifier.fillMaxWidth(),
                enabled = enabled, label = { Text(str(R.string.expense_comment)) }, maxLines = 5)
        } else TextButton({ commenting = true }, enabled = enabled) { Text(str(R.string.harvest_comment)) }
        if (d.mode == HarvestMode.EDIT && !moving) {
            TextButton({ moving = true }, enabled = enabled) { Text(str(R.string.harvest_move)) }
        }
        if (d.large) ErrorLabel(R.string.large)
        s.error?.let { ErrorLabel(it) }
        if (s.conflict && enabled) {
            ErrorLabel(R.string.harvest_conflict)
            OutlinedButton(vm::requestReload, Modifier.fillMaxWidth()) { Text(str(R.string.reload_expense)) }
        }
        Button(vm::save, Modifier.fillMaxWidth(), enabled = s.ready && data.positions.isNotEmpty()) {
            Text(str(if (s.writing) R.string.season_saving else R.string.season_save))
        }
        if (d.mode == HarvestMode.EDIT) TextButton(vm::requestDelete, enabled = s.ready) {
            Text(str(R.string.harvest_delete), color = MaterialTheme.colorScheme.error)
        }
    }
}
