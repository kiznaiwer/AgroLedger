package com.example.agroledger.feature.harvest

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.R
import com.example.agroledger.domain.validation.*
import com.example.agroledger.feature.expense.options
import com.example.agroledger.feature.expense.positionName
import com.example.agroledger.feature.operation.*
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.feature.season.displayText
import com.example.agroledger.ui.components.AgroCard
import com.example.agroledger.ui.components.EquivalentHint
import com.example.agroledger.ui.components.Metric
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.Spacing
import java.util.UUID

@Composable
internal fun HarvestScreen(
    vm: HarvestFormViewModel, mode: HarvestMode, owner: UUID, layer: FormLayer,
    active: () -> Boolean, back: () -> Unit, done: () -> Unit,
) {
    LaunchedEffect(vm, mode, owner) { vm.start(mode, owner) }
    val s = vm.state.collectAsStateWithLifecycle().value
    val d = s.draft
    val data = s.context.data
    val missing = d == null || data?.season == null || (mode == HarvestMode.EDIT && data.existing == null)
    val blocked = !s.idle || s.pending != null || layer.opening != null
    val interaction = remember(s.session, s.writing, s.pending, layer.opening, s.discard, s.reload) { Any() }
    val latest by rememberUpdatedState(interaction)
    fun current(): Boolean {
        val now = vm.state.value
        return latest === interaction && active() && now.idle && now.pending == null && now.session === s.session &&
            now.context == s.context && now.conflict == s.conflict
    }
    fun ready() = current() && layer.opening == null
    LaunchedEffect(s.finished, s.writing) { if (s.finished && !s.writing && active()) done() }
    val canSave = s.ready && !data?.positions.isNullOrEmpty()
    OperationForm(if (mode == HarvestMode.EDIT) R.string.harvest_edit else R.string.harvest_new,
        { if (ready()) back() }, active, blocked, s.writing, canSave,
        if (missing) null else ({ if (ready() && canSave) vm.save() })) {
        when {
            s.context.loading || s.finished -> CircularProgressIndicator()
            s.context.failed -> Retry({ if (ready()) vm.retry() })
            missing -> if (s.writing) CircularProgressIndicator() else ErrorLabel(R.string.missing)
            else -> HarvestFields(vm, s, d, data, layer, !blocked, { current() }, { ready() })
        }
    }
    s.discard?.let { token ->
        key(token) {
            OperationConfirm(R.string.discard, R.string.leave,
                { if (active()) vm.discard(token) }, { if (active()) vm.cancel(token) })
        }
    }
    s.reload?.let { token ->
        key(token) {
            OperationConfirm(R.string.reload_expense_question, R.string.reload_expense,
                { if (active()) vm.confirmReload(token) }, { if (active()) vm.cancel(token) }) {
                Text(str(R.string.harvest_replace))
            }
        }
    }
    s.pending?.let { pending ->
        key(pending) {
            val confirm = { if (active()) vm.confirm(pending) }
            val cancel = { if (active()) vm.cancel(pending) }
            if (pending.request != null) {
                HarvestPrompt(pending.request, requireNotNull(data?.season).name, confirm, cancel)
            } else if (pending.action is HarvestAction.Delete) {
                val row = pending.action.row
                OperationConfirm(R.string.harvest_delete_question, R.string.delete_action, confirm, cancel) {
                    Text(row.seasonName)
                    Text(positionName(row.cropName, row.varietyName))
                    Metric(row.harvest.date.displayText(), formatMass(row.harvest.weightGrams))
                    row.harvest.comment?.let { Text(it) }
                }
            }
        }
    }
}

@Composable
private fun HarvestFields(
    vm: HarvestFormViewModel, s: HarvestFormState, d: HarvestDraft, data: HarvestContext,
    layer: FormLayer, enabled: Boolean, current: () -> Boolean, ready: () -> Boolean,
) {
    val triggers = FormTriggers(layer) {
        val now = vm.state.value
        FormFocus(now.session, now.context.data?.version, now.conflict)
    }
    val season = requireNotNull(data.season)
    val position = data.position(d)
    AgroCard {
        Text(status(season.name, season.status))
        if (!data.valid(d)) ErrorLabel(R.string.harvest_context_changed)
        if (d.mode == HarvestMode.SEASON) {
            if (data.positions.isEmpty()) Text(str(R.string.no_positions))
            else OperationChoice(R.string.details, data.positions.options(), position?.cycle?.id,
                R.string.choose_position, triggers, enabled, current, vm::cycle)
        } else {
            position?.let { Text(positionName(it.cropName, it.varietyName), style = MaterialTheme.typography.titleLarge) }
            if (d.mode == HarvestMode.EDIT) {
                OperationChoice(R.string.harvest_move, data.positions.options(), null,
                    R.string.choose_position, triggers, enabled, current, vm::cycle)
            }
        }
        InputError(s.error?.takeIf { it == R.string.choose_position }, s.massError == null)
    }
    Text(str(R.string.op_fields), style = MaterialTheme.typography.bodyMedium)
    key(s.massSession) {
        QuantityInput(d.mass, R.string.harvest_mass, str(d.unit.label), enabled, when (s.massError) {
            MassError.EMPTY -> R.string.harvest_empty
            MassError.NEGATIVE -> R.string.harvest_negative
            MassError.ZERO -> R.string.harvest_positive
            MassError.FORMAT -> if (d.unit == MassUnit.KILOGRAM) R.string.harvest_format_kg else R.string.harvest_format_t
            MassError.PRECISION -> if (d.unit == MassUnit.KILOGRAM) R.string.harvest_whole_kg else R.string.harvest_precision_t
            MassError.OVERFLOW -> R.string.harvest_overflow
            null -> null
        }) { if (ready()) vm.mass(s.massSession, d.unit, it) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s2)) {
        MassUnit.entries.forEach { unit ->
            FilterChip(d.unit == unit, { if (ready()) vm.unit(unit) }, enabled = enabled,
                modifier = Modifier.sizeIn(minWidth = Spacing.touchTarget, minHeight = Spacing.touchTarget),
                label = { Text(str(unit.label)) })
        }
    }
    val validMass = s.massInput is MassInput.Valid
    if (validMass) EquivalentHint(d.mass, d.unit)
    if (validMass && !s.conflict && data.valid(d) && !s.writing) {
        when {
            s.preview?.failed == true -> Retry({
                if (ready() && vm.state.value.preview === s.preview) vm.retryPreview()
            }, R.string.op_preview_failed)
            s.preview?.loading == true -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> s.previewGrams?.let { grams ->
                AgroCard {
                    Metric(str(R.string.op_total), formatMass(grams))
                    Text(str(R.string.op_estimate), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    OperationDate(R.string.harvest_date, d.date, triggers, enabled, current, vm::date)
    InputError(s.dateError)
    CommentField(d.comment, enabled, ready, vm::comment)
    if (d.large) ErrorLabel(R.string.large)
    InputError(s.error?.takeUnless { it == R.string.choose_position })
    if (s.conflict) {
        InputError(R.string.harvest_conflict) {
    OutlinedButton({ if (ready()) vm.requestReload() }, Modifier.fillMaxWidth(), enabled = enabled) {
                Text(str(R.string.reload_expense))
            }
        }
    }
    if (d.mode == HarvestMode.EDIT) TextButton({ if (ready()) vm.requestDelete() }, enabled = s.ready && enabled) {
        Text(str(R.string.harvest_delete), color = MaterialTheme.colorScheme.error)
    }
}

private val MassUnit.label get() = if (this == MassUnit.KILOGRAM) R.string.harvest_kg else R.string.harvest_t
