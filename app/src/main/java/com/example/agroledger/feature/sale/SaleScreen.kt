package com.example.agroledger.feature.sale

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.R
import com.example.agroledger.domain.validation.*
import com.example.agroledger.feature.expense.options
import com.example.agroledger.feature.expense.positionName
import com.example.agroledger.feature.operation.*
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.ui.components.AgroCard
import com.example.agroledger.ui.components.Metric
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.Spacing
import java.util.UUID

@Composable
internal fun SaleScreen(
    vm: SaleFormViewModel, mode: SaleMode, owner: UUID, working: UUID?, layer: FormLayer,
    active: () -> Boolean, back: () -> Unit, done: () -> Unit,
) {
    LaunchedEffect(vm, mode, owner) { vm.start(mode, owner) }
    val s by vm.state.collectAsStateWithLifecycle()
    SaleContent(vm, s, mode, working, layer, active, back)
    LaunchedEffect(s.outcome, s.writing) {
        if (s.outcome != null && !s.writing && active()) done()
    }
}

@Composable
private fun SaleContent(
    vm: SaleFormViewModel, s: SaleFormState, mode: SaleMode, working: UUID?, layer: FormLayer,
    active: () -> Boolean, back: () -> Unit,
) {
    val d = s.draft
    val token = remember(s.session, s.writing, s.prompt, layer.opening) { Any() }
    val latest by rememberUpdatedState(token)
    fun current(): Boolean {
        val live = vm.state.value
        return active() && token === latest && live.session === s.session && live.idle && live.prompt == null
    }
    fun ready() = current() && layer.opening == null
    val blocked = !s.idle || s.prompt != null || layer.opening != null
    val edit = mode == SaleMode.EDIT
    OperationForm(if (edit) R.string.sale_edit else R.string.sale_new, { if (ready()) back() },
        active, blocked, s.writing, s.canSave,
        if (d == null || s.comparison != null) null else ({ if (ready()) vm.save(s) })) {
        if (s.outcome != null) return@OperationForm
        fun retry() { if (ready()) vm.retry(s) }
        when (s.load) {
            SaleLoad.LOADING -> LinearProgressIndicator(Modifier.fillMaxWidth())
            SaleLoad.READ_ERROR -> Retry({ retry() }, R.string.sale_read_error)
            SaleLoad.STOCK_ERROR -> Retry({ retry() }, R.string.sale_stock_error)
            SaleLoad.CHECK_CREATE -> {
                ErrorLabel(R.string.sale_check)
                Button({ retry() }, enabled = !blocked) { Text(str(R.string.sale_check_action)) }
            }
            SaleLoad.MISSING -> ErrorLabel(if (edit) R.string.sale_missing else R.string.missing)
            SaleLoad.UUID_CONFLICT -> ErrorLabel(R.string.sale_duplicate)
            SaleLoad.READY -> Unit
        }
        if (d == null) return@OperationForm
        if (s.conflict && s.load == SaleLoad.READY) {
            InputError(R.string.sale_conflict) {
                OutlinedButton({ if (ready()) vm.requestReload(s) }, enabled = !blocked) {
                    Text(str(R.string.reload_expense))
                }
            }
        }
        if (d.large) ErrorLabel(R.string.large)
        if (d.omitted) {
            ErrorLabel(R.string.sale_omitted)
            Button({ if (ready()) vm.restoreFields(s) }, enabled = !blocked && !s.conflict && s.load == SaleLoad.READY) {
                Text(str(R.string.sale_restore))
            }
        }
        val enabled = s.editable && !s.conflict && !d.omitted && s.load == SaleLoad.READY && !blocked
        val triggers = FormTriggers(layer) {
            val live = vm.state.value
            FormFocus(live.draft?.target ?: live.draft?.season ?: live.session, live.draft?.base?.fingerprint, live.conflict)
        }
        val showSource = (s.prompt == null || layer.opening == null) && !s.conflict &&
            (s.load == SaleLoad.READY || s.load == SaleLoad.LOADING)
        if (showSource) {
            SaleSourceFields(vm, s, d, working, triggers, enabled) { current() && vm.state.value === s }
        }
        if (!d.omitted) {
            SaleNumbers(vm, s, d, enabled, { ready() })
            if (showSource) {
                OperationDate(R.string.sale_date, d.date, triggers, enabled, { current() }) {
                    vm.date(s.session, it)
                }
            }
            CommentField(d.comment, enabled, { ready() }) { vm.comment(s.session, it) }
        }
        if (s.load == SaleLoad.READY && !s.conflict) SaleFeedback(s)
        if (edit) {
            TextButton({ if (ready()) vm.delete(s) }, enabled = !blocked && s.canDelete) {
                Text(str(R.string.sale_delete), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    s.prompt?.let { prompt ->
        key(prompt) {
            SaleDialog(s, prompt, { if (active()) vm.confirm(prompt) }, { if (active()) vm.cancel(prompt) })
        }
    }
}

@Composable
private fun SaleSourceFields(
    vm: SaleFormViewModel, s: SaleFormState, d: SaleDraft, working: UUID?,
    triggers: FormTriggers, enabled: Boolean, current: () -> Boolean,
) {
    val seasons = s.seasons.map { it.id to status(it.name, it.status) }
    val options = s.options
    val selected = s.positions.find { SaleSource(it.cycle) == d.target }
    AgroCard {
        seasons.find { it.first == working }?.let {
            Text(str(R.string.sale_working, it.second), style = MaterialTheme.typography.bodyMedium)
        }
        OperationChoice(R.string.sale_season, seasons, d.season, R.string.sale_choose_season, triggers,
            enabled, current) { vm.season(s, it) }
        val chosen = options.find { SaleSource(it.cycle) == d.target }
        OperationChoice(R.string.details, options.options(), chosen?.cycle?.id, R.string.choose_position,
            triggers, enabled && options.isNotEmpty(), current) { id ->
            options.find { it.cycle.id == id }?.let { vm.position(s, SaleSource(it.cycle)) }
        }
        if (s.load == SaleLoad.READY) {
            when {
                seasons.none { it.first == d.season } -> ErrorLabel(R.string.sale_season_missing)
                d.target != null && selected == null -> ErrorLabel(R.string.sale_changed)
                selected != null && chosen == null -> {
                    Text(positionName(selected.cropName, selected.varietyName))
                    ErrorLabel(R.string.sale_no_stock)
                }
                options.isEmpty() -> Text(str(R.string.sale_empty))
            }
            s.preview?.availableGrams?.let { Metric(str(R.string.sale_available), formatMass(it)) }
        }
    }
}

@Composable
private fun SaleNumbers(
    vm: SaleFormViewModel, s: SaleFormState, d: SaleDraft, enabled: Boolean, ready: () -> Boolean,
) {
    val preview = s.preview
    val keyboard = LocalSoftwareKeyboardController.current
    Row(Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).toggleable(
        value = d.all, enabled = enabled, role = Role.Checkbox,
        onValueChange = { if (ready()) { keyboard?.hide(); vm.all(s.massSession, it) } },
    ), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(d.all, null, enabled = enabled)
        Text(str(R.string.sale_all), Modifier.padding(start = Spacing.s2))
    }
    if (!d.all) {
        key(s.massSession) {
            QuantityInput(d.mass, R.string.sale_mass, str(d.unit.label), enabled,
                preview?.massError?.takeIf { d.mass.isNotEmpty() || s.showErrors }?.message(d.unit)) {
                if (ready()) vm.mass(s.massSession, it)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s2)) {
            for (unit in MassUnit.entries) {
                FilterChip(unit == d.unit, { if (ready()) vm.unit(s.massSession, unit) },
                    label = { Text(str(unit.label)) }, enabled = enabled,
                    modifier = Modifier.sizeIn(minWidth = Spacing.touchTarget, minHeight = Spacing.touchTarget))
            }
        }
        if (preview?.mass !== KeepOriginal) Text(str(R.string.sale_mass_hint), style = MaterialTheme.typography.bodyMedium)
    } else if (s.load == SaleLoad.READY && !s.conflict && s.comparison == null) {
        preview?.availableGrams?.let { Metric(str(R.string.sale_mass), formatMass(it)) }
    }
    QuantityInput(d.price, R.string.sale_price, str(R.string.op_byn), enabled,
        preview?.price?.takeIf { d.price.isNotEmpty() || s.showErrors }?.message()) {
        if (ready()) vm.price(s.session, it)
    }
    if (enabled && (d.price.isBlank() || (!d.all && d.mass.isBlank()))) {
        Text(str(R.string.sale_required), style = MaterialTheme.typography.bodyMedium)
    }
    if (s.load != SaleLoad.READY || s.conflict || preview == null) return
    val change = s.comparison
    if (change != null && s.prompt == null && !s.writing) {
        AgroCard {
            Text(str(R.string.sale_compare), style = MaterialTheme.typography.titleMedium)
            Text(str(R.string.sale_before))
            QuoteMetrics(change.previous)
            Text(str(R.string.sale_now))
            QuoteMetrics(change.current)
            key(change) {
                Button({
                    if (ready() && vm.state.value.comparison === change) {
                        keyboard?.hide()
                        vm.confirmQuote(change)
                    }
                }, Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget), enabled = enabled) {
                    Text(str(R.string.sale_confirm_quote))
                }
            }
        }
    } else preview.quote?.let { Metric(str(R.string.sale_amount), money(it.amountKopecks.toBigInteger())) }
    preview.forecast?.let { balances ->
        AgroCard {
            Text(str(R.string.sale_forecast), style = MaterialTheme.typography.titleMedium)
            for ((id, grams) in balances) {
                val row = s.positions.find { it.cycle.id == id } ?: s.original?.source?.takeIf { it.cycle.id == id }
                if (row != null) Metric(str(R.string.sale_forecast_row, row.seasonName,
                    positionName(row.cropName, row.varietyName)), formatMass(grams))
            }
        }
    }
}

private val MassUnit.label get() = if (this == MassUnit.KILOGRAM) R.string.harvest_kg else R.string.harvest_t
