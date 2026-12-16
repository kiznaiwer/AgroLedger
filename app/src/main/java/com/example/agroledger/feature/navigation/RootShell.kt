package com.example.agroledger.feature.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.example.agroledger.R
import com.example.agroledger.feature.expense.*
import com.example.agroledger.feature.harvest.HarvestMode
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.ui.theme.Spacing
import kotlinx.coroutines.flow.first

private fun Panel.valid(summary: Overview, journal: JournalState): Boolean {
    if (seasonId == null) return true
    if (summary.season?.id != seasonId || summary.positions.data.isNullOrEmpty()) return false
    return mode == null || (journal.season?.id == seasonId && journal.mode == mode &&
        !journal.failed && !journal.loading && journal.positions.isNotEmpty())
}

@Composable
internal fun RootShell(nav: Navigator, overview: OverviewViewModel, journal: JournalViewModel) {
    val owner = nav.root
    val section = owner.section
    val log = section == Section.Journal
    val summary = overview.state.collectAsStateWithLifecycle().value
    val state = journal.state.collectAsStateWithLifecycle().value
    val season = summary.season
    val sameSeason = season != null && state.season?.id == season.id
    val panel = nav.panel
    val menu = remember { FocusRequester() }
    val add = remember { FocusRequester() }
    var restore by remember(owner) { mutableStateOf<FocusRequester?>(null) }
    val operation = season?.let { Panel(it.id, state.mode.takeIf { log }) }
    val enabled = operation?.valid(summary, state) == true

    fun available() = nav.active(owner) && nav.panel == null && journal.state.value.editing == null
    fun currentSeason() = season != null && overview.state.value.season?.id == season.id
    fun currentJournal() = available() && currentSeason() &&
        journal.state.value.season?.id == season?.id && journal.state.value.mode == state.mode
    fun switch(target: Section) {
        if (available()) nav.select(owner, target)
    }

    val filters = if (log) key(owner) { rememberFilterEditor(journal) } else null
    if (section != Section.Overview) key(owner) {
        BackHandler(enabled = nav.active(owner) && panel == null && state.editing == null) {
            switch(Section.Overview)
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            val holder = rememberSaveableStateHolder()
            holder.SaveableStateProvider(section.name) {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(Spacing.screenHorizontal),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s2),
                ) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(str(section.title), Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.headlineSmall)
                                TextButton({
                                    if (available()) nav.show(owner, Panel())
                                }, Modifier.focusRequester(menu)) { Text(str(R.string.nav_menu)) }
                            }
                            SeasonContext(summary, overview::retry) {
                                if (available()) nav.open(owner, Seasons)
                            }
                            if (section == Section.Crops) {
                                Button({
                                    if (available() && currentSeason() && season != null) {
                                        nav.open(owner, Create(season.id.toString()))
                                    }
                                }, enabled = season != null) { Text(str(R.string.add_crop)) }
                            } else {
                                Button({
                                    if (available() && operation != null &&
                                        operation.valid(overview.state.value, journal.state.value)) {
                                        nav.show(owner, Panel(operation.seasonId, operation.mode))
                                    }
                                }, Modifier.focusRequester(add), enabled = enabled) { Text(str(R.string.nav_add)) }
                            }
                            if (log && sameSeason) {
                                JournalModes(state.mode) { if (currentJournal()) journal.select(it) }
                            }
                            if (season != null) {
                                when {
                                    summary.positions.failed -> Retry(overview::retry)
                                    summary.positions.loading -> CircularProgressIndicator()
                                    log && state.failed -> Retry(journal::retry)
                                    log && (!sameSeason || state.loading) -> CircularProgressIndicator()
                                    section == Section.Overview -> OverviewTotals(summary)
                                    section == Section.Crops -> {
                                        Text(str(R.string.positions, summary.positions.data.orEmpty().size))
                                        if (summary.positions.data.isNullOrEmpty()) Text(str(R.string.no_positions))
                                    }
                                    state.positions.isEmpty() -> Text(str(R.string.no_positions))
                                    filters != null -> FlowRow { FilterActions(filters, state) { currentJournal() } }
                                }
                                if (section != Section.Crops && summary.positions.data?.isEmpty() == true) {
                                    TextButton({ switch(Section.Crops) }) { Text(str(R.string.nav_to_crops)) }
                                }
                            }
                        }
                    }
                    if (section == Section.Crops) {
                        cultureRows(summary) { id ->
                            if (available() && currentSeason() &&
                                overview.state.value.positions.data?.any { it.cycle.id == id } == true) {
                                nav.open(owner, Details(id.toString()))
                            }
                        }
                    }
                    if (log && sameSeason && summary.positions.data != null) {
                        fun edit(route: NavKey) {
                            if (currentJournal()) nav.open(owner, route)
                        }
                        journalRows(journal, state,
                            { edit(ExpenseRoute(ExpenseMode.EDIT, it.toString())) },
                            { edit(HarvestRoute(HarvestMode.EDIT, it.toString())) })
                    }
                }
            }
            // Keep even the selectable nodes scoped to the current interaction.
            // A remembered reference to a local function can compare equal across owners.
            key(owner) { RootBar(section) { switch(it) } }
        }
    }

    if (filters != null && sameSeason) {
        FilterDialog(filters, state) { nav.active(owner) && nav.panel == null && currentSeason() }
    }
    if (panel != null) key(panel) {
        fun dismiss() {
            if (nav.dismiss(owner, panel)) restore = if (panel.seasonId == null) menu else add
        }
        if (panel.valid(summary, state)) {
            RootSheet(panel, { dismiss() }) { route ->
                if (panel.valid(overview.state.value, journal.state.value)) nav.open(owner, route, panel)
                else dismiss()
            }
        } else LaunchedEffect(panel) { dismiss() }
    }
    val window = LocalWindowInfo.current
    LaunchedEffect(restore, owner, panel) {
        val target = restore ?: return@LaunchedEffect
        snapshotFlow { window.isWindowFocused }.first { it }
        if (available() && (target === menu || enabled)) target.requestFocus()
        restore = null
    }
}

@Composable
private fun SeasonContext(s: Overview, retry: () -> Unit, manage: () -> Unit) {
    val season = s.season
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        when {
            s.seasons.loading -> Text(str(R.string.season_loading))
            s.seasons.failed -> Retry(retry, R.string.season_load_error)
            s.seasons.data.isNullOrEmpty() -> Text(str(R.string.season_empty))
            s.selection.loading -> Text(str(R.string.loading_choice))
            s.selection.failed -> Retry(retry, R.string.season_selection_load_error)
            s.selection.data == null -> Text(str(R.string.season_no_selection))
            season == null -> Text(str(R.string.stale))
            else -> Text(status(season.name, season.status), style = MaterialTheme.typography.titleLarge)
        }
        FilledTonalButton(manage) { Text(str(R.string.season_title)) }
    }
}
