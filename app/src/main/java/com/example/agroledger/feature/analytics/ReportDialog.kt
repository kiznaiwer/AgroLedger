package com.example.agroledger.feature.analytics

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.R
import com.example.agroledger.feature.operation.*
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.feature.season.CalendarDialog
import com.example.agroledger.feature.season.displayText
import com.example.agroledger.ui.theme.Spacing
import java.time.LocalDate
import kotlinx.coroutines.flow.first

@Composable
private fun initialFocus(valid: () -> Boolean): Modifier {
    val focus = remember { FocusRequester() }
    val window = LocalWindowInfo.current
    val current by rememberUpdatedState(valid)
    LaunchedEffect(focus) {
        snapshotFlow { window.isWindowFocused || !current() }.first { it }
        if (window.isWindowFocused && current()) focus.requestFocus()
    }
    return Modifier.focusRequester(focus)
}

// Each Android dialog creates a new composition root. Keep the report's
// density and font scale in the editor and its nested list of choices.
@Composable
private fun ReportWindow(onDismissRequest: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    Dialog(onDismissRequest = onDismissRequest) {
        CompositionLocalProvider(LocalDensity provides density, content = content)
    }
}

@Composable
internal fun ReportDialog(
    vm: AnalyticsViewModel, s: ReportState, token: Any, active: () -> Boolean, close: () -> Unit,
) {
    val draft by vm.draft.collectAsStateWithLifecycle()
    val d = draft ?: return
    val c = d.value
    val layer = remember { FormLayer() }
    val triggers = remember { FormTriggers(layer) { FormFocus(vm.draft.value?.value ?: token, null, false) } }
    val catalog = s.catalog.data?.copy(varieties = d.varieties.data.orEmpty())
    fun current() = active() && vm.draft.value === d && vm.state.value.catalog.data === s.catalog.data
    fun available() = current() && layer.opening == null
    fun dismiss() {
        if (available()) {
            vm.cancel()
            close()
        }
    }

    @Composable fun field(label: Int, value: String, options: List<Pair<String, Conditions>>) {
        FormTrigger(value, triggers, true, { current() }) { valid, finish ->
            ReportWindow(onDismissRequest = { if (valid()) finish(null) }) {
                Surface(shape = MaterialTheme.shapes.large) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Spacing.s4)) {
                        Text(str(label), style = MaterialTheme.typography.titleLarge)
                        TextButton({ if (valid()) finish(null) }, initialFocus(valid)) { Text(str(R.string.season_cancel)) }
                        options.forEach { (name, next) ->
                            key(d, s.catalog, next) {
                                TextButton({
                                    if (valid()) finish { vm.edit(next) }
                                }, Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) {
                                    Text(name, Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable fun date(label: Int, clear: Int, value: LocalDate?, set: (LocalDate?) -> Conditions) {
        val text = str(R.string.field, str(label), value?.displayText() ?: str(R.string.season_date_unset))
        FormTrigger(text, triggers, true, { current() }) { valid, finish ->
            CalendarDialog(label, value, value ?: LocalDate.now(), false, DialogProperties(),
                { if (valid()) finish(null) }, { if (valid()) finish { vm.edit(set(it)) } },
                cancelModifier = { initialFocus(valid) })
        }
        if (value != null) key(d) {
            TextButton({ if (available()) vm.edit(set(null)) }) { Text(str(clear)) }
        }
    }

    ReportWindow(onDismissRequest = { dismiss() }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(Spacing.s4),
                verticalArrangement = Arrangement.spacedBy(Spacing.s1)) {
                Text(str(R.string.report_settings), style = MaterialTheme.typography.titleLarge)
                TextButton({ dismiss() }, initialFocus { available() }) { Text(str(R.string.season_cancel)) }
                if (catalog != null) {
                    val season = str(R.string.field, str(R.string.report_season), catalog.seasonLabel(c))
                    field(R.string.report_season, season, buildList {
                        add(str(R.string.report_all) to c.copy(all = true, season = null))
                        for (row in catalog.seasons) add(status(row.name, row.status) to c.copy(all = false, season = row.id))
                    })
                    field(R.string.crop, catalog.cropLabel(c, field = true), buildList {
                        add(str(R.string.report_all_crops) to c.withCrop(null))
                        for (row in catalog.crops) add(reportName(R.string.crop, row.name) to c.withCrop(row.id))
                    })
                    when {
                        d.varieties.failed -> key(d) { Retry({ if (available()) vm.edit(c, retry = true) }) }
                        d.varieties.loading -> CircularProgressIndicator()
                        else -> field(R.string.variety, catalog.varietyLabel(c, field = true), buildList {
                            add(str(R.string.report_all_varieties) to c.copy(variety = null, ungraded = false))
                            add(str(R.string.no_variety) to c.copy(variety = null, ungraded = true))
                            for (v in catalog.varieties) {
                                add(reportName(R.string.variety, v.name) to c.copy(variety = v.id, ungraded = false))
                            }
                        })
                    }
                    date(R.string.period_start, R.string.clear_period_start, c.from) { c.copy(from = it) }
                    date(R.string.period_end, R.string.clear_period_end, c.to) { c.copy(to = it) }
                    if (c.inverted) ErrorLabel(R.string.season_error_date_range)
                    if (c.hasScope && !catalog.contains(c) && d.varieties.data != null) ErrorLabel(R.string.report_missing)
                    key(d, s.catalog) {
                        TextButton({ if (available()) vm.edit(Conditions()) }) { Text(str(R.string.reset_filters)) }
                        Button({ if (available() && vm.apply(d)) close() },
                            enabled = !c.inverted && d.varieties.data != null && catalog.contains(c)) {
                            Text(str(R.string.apply_filter))
                        }
                    }
                } else if (s.catalog.failed) {
                    Retry({ if (available()) vm.load() })
                } else CircularProgressIndicator()
            }
        }
    }
}
