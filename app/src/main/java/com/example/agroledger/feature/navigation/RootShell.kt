package com.example.agroledger.feature.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import com.example.agroledger.feature.season.SeasonPicker
import com.example.agroledger.feature.season.SeasonViewModel
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import com.example.agroledger.feature.crop.ListSearch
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
import com.example.agroledger.feature.analytics.AnalyticsScreen
import com.example.agroledger.feature.analytics.AnalyticsViewModel
import com.example.agroledger.feature.expense.*
import com.example.agroledger.feature.harvest.HarvestMode
import com.example.agroledger.feature.sale.SaleMode
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.ui.theme.Spacing
import kotlinx.coroutines.flow.first

internal fun JournalRow.editRoute(): NavKey = when (this) {
    is JournalRow.Cost -> ExpenseRoute(ExpenseMode.EDIT, row.expense.id.toString())
    is JournalRow.Collection -> HarvestRoute(HarvestMode.EDIT, row.harvest.id.toString())
    is JournalRow.Sold -> SaleFormRoute(SaleMode.EDIT, row.entry.sale.id.toString())
}

internal fun Panel.valid(summary: Overview, journal: JournalState): Boolean {
    if (seasonId == null) return true
    if (summary.season?.id != seasonId || summary.positions.data == null ||
        summary.positions.loading || summary.positions.failed || journal.editing != null) return false
    return mode == null || (journal.season?.id == seasonId && journal.mode == mode &&
        !journal.failed && !journal.loading)
}

internal fun Panel.localActions(summary: Overview, journal: JournalState) =
    valid(summary, journal) && !summary.positions.data.isNullOrEmpty() &&
        (mode == null || journal.positions.isNotEmpty())

// A requester can be attached again after its original button leaves composition.
private class PanelOrigin(val panel: Panel, val target: FocusRequester, val attachment: Any)
private class FocusReturn(val origin: PanelOrigin, val interaction: Any)

@Composable
internal fun RootShell(
    nav: Navigator, overview: OverviewViewModel, journal: JournalViewModel,
    analytics: @Composable () -> AnalyticsViewModel = { hiltViewModel() },
) {
    SideEffect { nav.overview = overview.state }
    val owner = nav.root
    val section = owner.section
    val interaction = owner.interaction
    val attached = remember(owner) { mutableStateMapOf<FocusRequester, Any>() }
    @Composable fun anchor(target: FocusRequester): Modifier {
        DisposableEffect(owner, target) {
            val attachment = Any()
            attached[target] = attachment
            onDispose {
                if (attached[target] === attachment) attached.remove(target)
            }
        }
        return Modifier.focusRequester(target)
    }
    var reportSession by remember(owner) { mutableStateOf<Any?>(null) }
    val log = section == Section.Journal
    val summary = overview.state.collectAsStateWithLifecycle().value
    val state = journal.state.collectAsStateWithLifecycle().value
    val season = summary.season
    val sameSeason = season != null && state.season?.id == season.id
    val panel = nav.panel
    val menu = remember { FocusRequester() }
    val selector = remember { FocusRequester() }
    // Restore the write barrier only. A retained request can attach a fresh panel owner.
    var choosing by rememberSaveable { mutableStateOf<String?>(null) }
    val add = remember { FocusRequester() }
    var origin by remember(owner) { mutableStateOf<PanelOrigin?>(null) }
    var restore by remember(owner) { mutableStateOf<FocusReturn?>(null) }

    fun show(next: Panel, target: FocusRequester) {
        val attachment = attached[target] ?: return
        nav.show(owner, next)
        if (nav.panel === next) {
            restore = null
            origin = PanelOrigin(next, target, attachment)
        }
    }

    fun close(current: Panel): Boolean {
        if (!nav.dismiss(owner, current)) return false
        // A picker restored for a pending write has no original trigger in this composition.
        restore = origin?.takeIf { it.panel === current && attached[it.target] === it.attachment }
            ?.let { FocusReturn(it, owner.interaction) }
        origin = null
        return true
    }

    val operation = season?.let { Panel(it.id, state.mode.takeIf { log }) }
    val enabled = operation?.valid(summary, state) == true

    fun available() = interaction === owner.interaction && reportSession == null && choosing == null &&
        nav.active(owner) && nav.panel == null && journal.state.value.editing == null
    fun currentSeason() = season != null && overview.state.value.season?.id == season.id
    fun switch(target: Section) {
        if (available()) nav.select(owner, target)
    }

    val filters = if (log) rememberFilterEditor(journal, owner) {
        nav.active(owner) && nav.panel == null && choosing == null && currentSeason() &&
            overview.state.value.positions.data != null && journal.state.value.seasonId == season?.id
    } else null
    BackHandler(enabled = choosing != null) {}
    if (section != Section.Overview) key(owner) {
        BackHandler(enabled = reportSession == null && nav.active(owner) && panel == null && choosing == null && state.editing == null) {
            switch(Section.Overview)
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            val holder = rememberSaveableStateHolder()
            holder.SaveableStateProvider(section.name) {
                if (section == Section.Analytics) {
                    val opening = reportSession
                    AnalyticsScreen(analytics(), owner, interaction, Modifier.fillMaxWidth().weight(1f),
                        { nav.active(owner) && owner.interaction === interaction && nav.panel == null &&
                            reportSession === opening },
                        opening, { owner.renew(); reportSession = it }) {
                        TextButton({ if (available()) show(Panel(), menu) }, anchor(menu)) {
                            Text(str(R.string.nav_menu))
                        }
                    }
                    return@SaveableStateProvider
                }
                val list = rememberLazyListState()
                var query by rememberSaveable { mutableStateOf("") }
                var lastSeason by rememberSaveable { mutableStateOf<String?>(null) }
                val session = remember(owner, season?.id) { Any() }
                val latest by rememberUpdatedState(session)
                fun canBrowse() = latest === session && available() && currentSeason() &&
                    overview.state.value.positions.data != null
                val rows = remember(summary.positions.data, query, section) {
                    if (section == Section.Crops) summary.positions.data.orEmpty().filter { it.matchesCulture(query) }
                    else emptyList()
                }
                LaunchedEffect(section, season?.id) {
                    if (!log && season != null) {
                        val id = season.id.toString()
                        if (lastSeason != null && lastSeason != id) {
                            // A tab restored after a season switch must discard its old anchor at the next measure.
                            list.requestScrollToItem(0)
                        }
                        lastSeason = id
                    }
                }
                var version by rememberSaveable { mutableLongStateOf(state.scrollVersion) }
                LaunchedEffect(log, state.scrollVersion) {
                    if (log && version != state.scrollVersion) {
                        list.scrollToItem(0)
                        version = state.scrollVersion
                    }
                }
                // Do not clamp a restored row index against a transient header-only list.
                val home = section == Section.Overview
                val waiting = (log && (!sameSeason || !state.ready || summary.positions.data == null)) ||
                    (home && (summary.seasons.loading || summary.selection.loading || (season != null &&
                        (summary.positions.loading || summary.costs.loading || summary.grams.loading || summary.sales.loading))))
                fun currentSummary() = available() && overview.state.value === summary
                fun retry() { if (currentSummary()) overview.retry() }
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    state = if (waiting) rememberLazyListState() else list,
                    contentPadding = PaddingValues(Spacing.screenHorizontal),
                    verticalArrangement = Arrangement.spacedBy(if (log) Spacing.s1 else Spacing.s2),
                ) {
                    item("context") {
                        Column(verticalArrangement = Arrangement.spacedBy(if (log) Spacing.s1 else Spacing.s2)) {
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(str(section.title), Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.headlineSmall)
                                TextButton({
                                    if (available()) show(Panel(), menu)
                                }, anchor(menu)) { Text(str(R.string.nav_menu)) }
                            }
                            SeasonContext(summary, { anchor(selector) }, { retry() }) {
                                val latest = overview.state.value
                                if (available() && latest.seasons == summary.seasons &&
                                    latest.selection == summary.selection) {
                                    if (latest.seasons.data?.isEmpty() == true) nav.open(owner, NewSeason)
                                    else show(Panel(picker = true), selector)
                                }
                            }
                            if (section == Section.Crops) {
                                Button({
                                    if (canBrowse() && season != null) {
                                        nav.open(owner, Create(season.id.toString()))
                                    }
                                }, enabled = summary.positions.data != null && season != null) { Text(str(R.string.add_crop)) }
                            } else {
                                Button({
                                    if (available() && latest === session && operation != null && (!log || filters?.current(state) == true) &&
                                        operation.valid(overview.state.value, journal.state.value)) {
                                        show(Panel(operation.seasonId, operation.mode), add)
                                    }
                                }, anchor(add), enabled = enabled) { Text(str(R.string.nav_add)) }
                            }
                            if (filters != null && sameSeason) JournalModes(state, filters)
                            if (season != null) {
                                when {
                                    summary.positions.failed -> Retry({ retry() })
                                    summary.positions.loading -> CircularProgressIndicator()
                                    log && state.failed -> Retry({ if (nav.active(owner) && journal.state.value === state) journal.retry() })
                                    log && (!sameSeason || state.loading) -> CircularProgressIndicator()
                                    home -> {
                                        SeasonSummary(summary)
                                        if (summary.positions.data?.isNotEmpty() == true) {
                                            when {
                                                summary.grams.failed || summary.costs.failed || summary.sales.failed -> key(summary) {
                                                    Retry({ if (currentSummary()) overview.retryMetrics(season.id) },
                                                        R.string.overview_error)
                                                }
                                                summary.latest == null -> CircularProgressIndicator()
                                                summary.latest.isEmpty() -> Text(str(R.string.journal_empty))
                                            }
                                            if (summary.balance.failed && !summary.grams.failed &&
                                                !summary.costs.failed && !summary.sales.failed) {
                                                Retry({ if (currentSummary()) overview.retryMetrics(season.id) },
                                                    R.string.stock_mismatch)
                                            }
                                        }
                                    }
                                    section == Section.Crops -> key(session, interaction) {
                                        ListSearch(query, { query = it }, R.string.culture_search, rows.size) {
                                            canBrowse()
                                        }
                                        if (summary.positions.data.isNullOrEmpty()) Text(str(R.string.cultures_empty))
                                        else if (rows.isEmpty()) Text(str(R.string.no_matches))
                                        if (summary.costs.failed || summary.grams.failed) {
                                            Retry({ if (canBrowse()) overview.retryMetrics(season.id) })
                                        }
                                    }
                                    state.positions.isEmpty() -> Text(str(R.string.no_positions))
                                    filters != null -> JournalTools(filters, state)
                                }
                                if (section != Section.Crops && summary.positions.data?.isEmpty() == true) {
                                    Button({
                                        if (available() && currentSeason() &&
                                            overview.state.value.positions.data?.isEmpty() == true) {
                                            nav.open(owner, Create(season.id.toString()))
                                        }
                                    }) { Text(str(R.string.add_crop)) }
                                }
                            }
                        }
                    }
                    if (home && season != null && !summary.positions.data.isNullOrEmpty()) {
                        summary.latest.orEmpty().forEach { row ->
                            item(row.key) {
                                key(owner, interaction, session, row) {
                                    OperationRow(row, showDate = true) {
                                        if (currentSummary() && latest === session) {
                                            nav.open(owner, row.editRoute())
                                        }
                                    }
                                }
                            }
                        }
                        item("journal") {
                            key(owner, interaction, session) {
                                TextButton({ if (currentSummary()) switch(Section.Journal) }) {
                                    Text(str(R.string.overview_journal))
                                }
                            }
                        }
                    }
                    if (section == Section.Crops) {
                        cultureRows(summary, rows, session) { row ->
                            if (canBrowse() && row.matchesCulture(query) &&
                                overview.state.value.positions.data?.contains(row) == true) {
                                nav.open(owner, Details(row.cycle.id.toString()))
                            }
                        }
                    }
                    if (filters != null && sameSeason && summary.positions.data != null) {
                        journalRows(filters, state) { row ->
                            if (available() && filters.selection(state)) nav.open(owner, row.editRoute())
                        }
                    }
                }
            }
            nav.notice?.takeIf { it.source === owner && panel == null && choosing == null && state.editing == null }
                ?.let { notice ->
                    SavedMessage(nav, notice, notice.journalReason(season?.id, journal.takeIf { log }, state.takeIf { log }),
                        { available() }, { nav.open(owner, it) })
                }
            // Keep even the selectable nodes scoped to the current interaction.
            // A remembered reference to a local function can compare equal across owners.
            key(owner, interaction) { RootBar(section) { switch(it) } }
        }
    }

    if (filters != null && sameSeason && summary.positions.data != null) {
        FilterDialog(filters, state)
    }
    if (panel?.picker == true || choosing != null) {
        // This store exists only for this picker opening. Management has its own Visit.
        val picker = hiltViewModel<SeasonViewModel>(rememberViewModelStoreOwner())
        val result = picker.uiState.collectAsStateWithLifecycle().value
        fun dismissPicker() {
            if (panel != null && close(panel)) choosing = null
        }
        LaunchedEffect(choosing, panel, result.isWriting, result.pendingSelectionId, result.selectedSeasonId) {
            val target = choosing ?: return@LaunchedEffect
            val now = picker.uiState.value
            if (panel == null && (now.isWriting || now.pendingSelectionId != null || now.retrySelectionId != null)) {
                nav.show(owner, Panel(picker = true))
                return@LaunchedEffect
            }
            if (now.isWriting || now.pendingSelectionId != null) return@LaunchedEffect
            choosing = null
            if (now.retrySelectionId == null && now.selectedSeasonId?.toString() == target) dismissPicker()
        }
        if (panel != null) key(panel) {
            SeasonPicker(picker,
                active = { nav.active(owner) && nav.panel === panel &&
                    (choosing == null || picker.uiState.value.pendingSelectionId != null) },
                manage = { nav.open(owner, Seasons, panel) },
                dismiss = { dismissPicker() },
                started = { choosing = it.toString() })
        }
    } else if (panel != null) key(panel) {
        fun dismiss() {
            close(panel)
        }
        if (panel.valid(summary, state)) {
            RootSheet(panel, panel.localActions(summary, state), { dismiss() }) { route ->
                val live = overview.state.value
                val logState = journal.state.value
                if (!panel.valid(live, logState)) dismiss()
                else if (panel.seasonId == null || route is SaleFormRoute || panel.localActions(live, logState)) {
                    nav.open(owner, route, panel)
                }
            }
        } else LaunchedEffect(panel) { dismiss() }
    }
    val window = LocalWindowInfo.current
    val request = restore
    LaunchedEffect(request, owner, window) {
        if (request == null) return@LaunchedEffect
        val source = request.origin
        fun current() = restore === request && owner.interaction === request.interaction &&
            attached[source.target] === source.attachment && available()
        snapshotFlow { window.isWindowFocused || !current() }.first { it }
        if (restore !== request) return@LaunchedEffect
        val allowed = source.target !== add || source.panel.valid(overview.state.value, journal.state.value)
        val returnFocus = window.isWindowFocused && current() && allowed
        restore = null
        if (returnFocus) source.target.requestFocus()
    }
}

@Composable
private fun SeasonContext(s: Overview, trigger: @Composable () -> Modifier, retry: () -> Unit, open: () -> Unit) {
    val season = s.season
    @Composable fun target() = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).then(trigger())
    when {
        s.seasons.loading -> Text(str(R.string.season_loading))
        s.seasons.failed -> Retry(retry, R.string.season_load_error)
        s.seasons.data.isNullOrEmpty() -> {
            Text(str(R.string.season_empty))
            Button(open, target()) { Text(str(R.string.season_create)) }
        }
        s.selection.loading -> Text(str(R.string.loading_choice))
        s.selection.failed -> Retry(retry, R.string.season_selection_load_error)
        season == null -> {
            Text(str(if (s.selection.data == null) R.string.season_no_selection else R.string.stale))
            FilledTonalButton(open, target()) { Text(str(R.string.season_select)) }
        }
        else -> FilledTonalButton(open, target(), shape = MaterialTheme.shapes.medium) {
            Column(Modifier.weight(1f)) {
                Text(str(R.string.work_season), style = MaterialTheme.typography.labelMedium)
                Text(status(season.name, season.status), style = MaterialTheme.typography.titleMedium)
            }
            Text("▾")
        }
    }
}
