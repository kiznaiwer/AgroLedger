package com.example.agroledger.feature.analytics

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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.R
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.feature.season.displayText
import com.example.agroledger.ui.components.AgroCard
import com.example.agroledger.ui.components.Metric
import com.example.agroledger.ui.formatting.formatArea
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.Spacing
import kotlinx.coroutines.flow.first

@Composable
internal fun Catalog.seasonLabel(c: Conditions): String {
    val season = seasons.find { it.id == c.season }
    return when {
        c.all -> str(R.string.report_all)
        season != null -> status(season.name, season.status)
        c.season == null -> str(R.string.season_select)
        else -> str(R.string.missing)
    }
}

@Composable
internal fun reportName(label: Int, name: String) = str(R.string.report_named, str(label), name)

@Composable
private fun reportLabel(label: Int, name: String?, fallback: Int, field: Boolean): String = when {
    name != null -> reportName(label, name)
    field -> str(R.string.field, str(label), str(fallback))
    else -> str(fallback)
}

@Composable
internal fun Catalog.cropLabel(c: Conditions, field: Boolean = false) = reportLabel(
    R.string.crop, crops.find { it.id == c.crop }?.name,
    if (c.crop == null) R.string.report_all_crops else R.string.missing, field,
)

@Composable
internal fun Catalog.varietyLabel(c: Conditions, field: Boolean = false) = reportLabel(
    R.string.variety, varieties.find { it.id == c.variety && it.cropId == c.crop }?.name,
    when {
        c.ungraded -> R.string.no_variety
        c.variety == null -> R.string.report_all_varieties
        else -> R.string.missing
    }, field,
)

@Composable
private fun Scope(c: Conditions, catalog: Catalog) {
    Text(catalog.seasonLabel(c), style = MaterialTheme.typography.titleMedium)
    Text(str(R.string.journal_pair, catalog.cropLabel(c), catalog.varietyLabel(c)))
    if (c.from == null && c.to == null) Text(str(R.string.report_cycle))
    c.from?.let { Text(str(R.string.journal_from, it.displayText())) }
    c.to?.let { Text(str(R.string.journal_to, it.displayText())) }
}

@Composable
private fun ReportCard(r: Report) {
    when {
        r.positions == 0 -> Text(str(R.string.report_no_cycles))
        r.noMatches -> Text(str(R.string.no_matches))
        r.empty -> Text(str(if (r.totals != null) R.string.no_expenses else R.string.details_no_harvest))
    }
    if (r.positions == 0) return
    AgroCard {
        r.totals?.let {
            Metric(str(R.string.report_costs), money(it.totalKopecks))
            Metric(str(R.string.op_production), money(it.productionKopecks))
            Metric(str(R.string.op_selling), money(it.sellingKopecks))
        }
        r.grams?.let {
            Metric(str(R.string.culture_collected), formatMass(it))
            Metric(str(R.string.report_area), formatArea(r.area))
            Text(str(R.string.report_area_hint), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun AnalyticsScreen(
    vm: AnalyticsViewModel, owner: Any, interaction: Any, modifier: Modifier, active: () -> Boolean,
    session: Any?, changeSession: (Any?) -> Unit, menu: @Composable () -> Unit,
) {
    DisposableEffect(vm, owner) {
        vm.enter(owner)
        onDispose { vm.leave(owner) }
    }
    val screen by vm.state.collectAsStateWithLifecycle()
    val s = screen
    val catalog = s.catalog.data
    val scroll = rememberScrollState()
    val waiting = s.catalog.loading || (s.applied.hasScope && !s.missing && s.result.loading)
    val trigger = remember(owner) { FocusRequester() }
    var restore by remember(owner) { mutableStateOf<Any?>(null) }
    var generation by remember(owner) { mutableStateOf(Any()) }
    val captured = generation
    var live by remember(owner) { mutableStateOf(true) }
    DisposableEffect(owner) { onDispose { live = false } }
    fun valid() = session == null && live && active() && captured === generation && vm.state.value === s
    fun reload(mode: ReportMode = s.mode) {
        if (valid()) {
            restore = null
            generation = Any()
            vm.load(mode)
        }
    }
    Column(modifier.verticalScroll(if (waiting) rememberScrollState() else scroll).padding(Spacing.s4),
        verticalArrangement = Arrangement.spacedBy(Spacing.s2)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(str(R.string.nav_analytics), Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall)
            menu()
        }
        when {
            s.catalog.failed -> key(interaction, s.generation) { Retry({ reload() }) }
            catalog == null -> CircularProgressIndicator()
            else -> {
                if (!s.applied.hasScope) Text(str(R.string.report_choose))
                key(interaction, captured, s.generation) {
                    FilledTonalButton({
                        if (valid()) {
                            restore = null
                            generation = Any()
                            vm.edit(s.applied)
                            changeSession(Any())
                        }
                    }, Modifier.focusRequester(trigger).heightIn(min = Spacing.touchTarget)) {
                        Text(str(R.string.report_settings))
                    }
                }
                if (s.applied.hasScope) {
                    Scope(s.applied, catalog)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                        ReportMode.entries.forEach { mode ->
                            key(interaction, captured, s.generation, mode) {
                                FilterChip(s.mode == mode, { if (mode != s.mode) reload(mode) },
                                    modifier = Modifier.heightIn(min = Spacing.touchTarget),
                                    label = { Text(str(if (mode == ReportMode.Finance) R.string.culture_finance
                                        else R.string.report_production)) },
                                    leadingIcon = if (s.mode == mode) ({ Text(str(R.string.journal_selected)) }) else null)
                            }
                        }
                    }
                    when {
                        s.missing -> ErrorLabel(R.string.report_missing)
                        s.result.failed || s.conflict -> key(interaction, captured, s.generation) {
                            Retry({ reload() }, if (s.conflict) R.string.report_conflict else R.string.load_failed)
                        }
                        s.result.loading -> CircularProgressIndicator()
                        else -> s.result.data?.let { ReportCard(it) }
                    }
                }
            }
        }
    }
    if (session != null) key(session) {
        ReportDialog(vm, s, session, { live && active() && generation === captured }) {
            changeSession(null)
            generation = Any()
            restore = generation
        }
    }
    val window = LocalWindowInfo.current
    LaunchedEffect(restore, session, catalog != null, s.catalog.failed) {
        val request = restore ?: return@LaunchedEffect
        if (catalog == null && !s.catalog.failed) return@LaunchedEffect
        snapshotFlow { window.isWindowFocused || !active() }.first { it }
        if (restore === request && generation === request && active() && live && catalog != null &&
            vm.state.value.catalog.data != null && window.isWindowFocused) trigger.requestFocus()
        if (restore === request) restore = null
    }
}
