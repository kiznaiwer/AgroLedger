package com.example.agroledger.feature.navigation

import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.agroledger.feature.operation.FormLayer
import com.example.agroledger.feature.operation.OperationOutcome
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.agroledger.feature.settings.SettingsScreen
import com.example.agroledger.feature.settings.ThemeViewModel
import androidx.compose.runtime.DisposableEffect
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.ViewModel
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.example.agroledger.R
import com.example.agroledger.feature.crop.CatalogScreen
import com.example.agroledger.feature.crop.CatalogViewModel
import com.example.agroledger.feature.expense.*
import com.example.agroledger.feature.harvest.*
import com.example.agroledger.feature.sale.SaleMode
import com.example.agroledger.feature.sale.SaleFormViewModel
import com.example.agroledger.feature.sale.SaleScreen
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.feature.season.SeasonScreen
import com.example.agroledger.feature.season.SeasonViewModel
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable data object Operations : NavKey
@Serializable data object Categories : NavKey
@Serializable data class HarvestRoute(val mode: HarvestMode, val owner: String) : NavKey
@Serializable internal data class SaleFormRoute(val mode: SaleMode, val owner: String) : NavKey
@Serializable data class ExpenseRoute(val mode: ExpenseMode, val owner: String) : NavKey
@Serializable data object Home : NavKey
@Serializable data object Seasons : NavKey
@Serializable internal data object NewSeason : NavKey
@Serializable internal data object Settings : NavKey
@Serializable data object Catalog : NavKey
@Serializable data class Varieties(val cropId: String) : NavKey
@Serializable internal data class CulturePage(val cycleId: String, val page: CultureSection) : NavKey
@Serializable data class Details(val cycleId: String) : NavKey
@Serializable data class Create(val seasonId: String) : NavKey
@Serializable data class Edit(val cycleId: String) : NavKey

@Composable
fun AgroLedgerApp(theme: ThemeViewModel = hiltViewModel()) {
    val stack = rememberNavBackStack(Home)
    val navigation = rememberSaveable(saver = Saver<Navigator, String>(
        save = { it.root.section.name },
        restore = { Navigator(stack, Section.valueOf(it)) },
    )) { Navigator(stack) }
    DisposableEffect(navigation) { onDispose(navigation::dispose) }
    val displayed = stack.last()
    NavDisplay(
        backStack = stack,
        onBack = { navigation.back(displayed) },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = entryProvider {
            entry<Home> {
                RootShell(navigation, hiltViewModel(), hiltViewModel())
            }
            entry<Visit>(clazzContentKey = { it.id }) { visit ->
                Destination(navigation, visit, theme)
            }
        },
    )
}

// A callback must own both the visible visit and the current VM registration. The checks
// below run at dispatch, even if a gesture started before a write or an editor opened.
@Composable
private fun Navigator.bind(visit: Visit, model: ViewModel?, back: (EntryOwner) -> Unit): EntryOwner {
    val owner = remember(visit, model) { EntryOwner(visit, model, back) }
    DisposableEffect(owner) {
        attach(owner)
        onDispose { detach(owner) }
    }
    BackHandler(enabled = activeVisit(visit)) { if (active(owner)) owner.back() }
    return owner
}

internal fun String.canonicalId() = runCatching { UUID.fromString(this) }.getOrNull()
    ?.takeIf { it.toString() == this }

@Composable
private fun Navigator.workingSeason(): UUID? {
    val rootState = overview
    // On restoration the root entry may not have been composed yet.
    return if (rootState != null) rootState.collectAsStateWithLifecycle().value.season?.id
    else hiltViewModel<SeasonViewModel>().uiState.collectAsStateWithLifecycle().value.selectedSeasonId
}

@Composable
private fun Destination(nav: Navigator, visit: Visit, theme: ThemeViewModel) {
    val route = visit.route
    val raw = when (route) {
        is Details -> route.cycleId
        is CulturePage -> route.cycleId
        is Edit -> route.cycleId
        is Create -> route.seasonId
        is Varieties -> route.cropId
        is ExpenseRoute -> route.owner
        is HarvestRoute -> route.owner
        is SaleFormRoute -> route.owner
        else -> null
    }
    val id = raw?.canonicalId()
    if (raw != null && id == null) {
        val owner = nav.bind(visit, null) { nav.pop(it) }
        Page(androidx.compose.ui.res.stringResource(R.string.missing), owner.back) {}
        return
    }

    when (route) {
        Settings -> {
            val owner = nav.bind(visit, theme) { if (!theme.state.value.writing) nav.pop(it) }
            SettingsScreen(theme, owner.back) { nav.active(owner) }
        }
        Seasons, NewSeason -> {
            val vm = hiltViewModel<SeasonViewModel>()
            val owner = nav.bind(visit, vm) {
                val now = vm.uiState.value
                if (!now.isWriting && now.form == null && now.createdId == null) nav.pop(it)
            }
            val state by vm.uiState.collectAsStateWithLifecycle()
            val direct = route == NewSeason
            var started by remember { mutableStateOf(!direct) }
            if (direct) LaunchedEffect(vm) {
                vm.startCreate()
                started = true
            }
            if (started && direct && state.form == null && state.createdId == null) {
                LaunchedEffect(state.isWriting) { owner.back() }
            } else if (started) {
                SeasonScreen(state, vm::onAction, onBack = owner.back,
                    current = { vm.uiState.value }, active = { nav.active(owner) })
            }
        }
        Categories -> {
            val vm = hiltViewModel<CategoriesViewModel>()
            val owner = nav.bind(visit, vm) { if (vm.editor.state.value.draft == null) nav.pop(it) }
            CategoriesScreen(vm, owner.back)
        }
        Catalog, is Varieties -> {
            val vm = hiltViewModel<CatalogViewModel>()
            val owner = nav.bind(visit, vm) { if (vm.editor.state.value.draft == null) nav.pop(it) }
            CatalogScreen(vm, id, owner.back) {
                if (route == Catalog && vm.editor.state.value.draft == null) nav.open(owner, Varieties(it.toString()))
            }
        }
        is Details, is CulturePage -> {
            requireNotNull(id)
            if (route is CulturePage && route.page == CultureSection.History) {
                HistoryDestination(nav, visit, id)
                return
            }
            val vm = hiltViewModel<DetailsViewModel>()
            val owner = nav.bind(visit, vm) { if (vm.canNavigate(id)) nav.pop(it) }
            val interaction = owner.interaction
            fun navigate(target: NavKey) {
                if (owner.interaction === interaction && vm.canNavigate(id)) nav.open(owner, target)
            }
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    DetailsScreen(vm, id, (route as? CulturePage)?.page ?: CultureSection.Card,
                        { nav.active(owner) }, owner.back, { navigate(CulturePage(id.toString(), it)) },
                        { navigate(Edit(id.toString())) },
                        { navigate(ExpenseRoute(ExpenseMode.CYCLE, id.toString())) },
                        { navigate(HarvestRoute(HarvestMode.CYCLE, id.toString())) },
                        { navigate(SaleFormRoute(SaleMode.CYCLE, id.toString())) })
                }
                nav.notice?.takeIf { it.source === visit }?.let { notice ->
                    val season = if (notice.saved is OperationOutcome.SaleSaved) nav.workingSeason()
                        else nav.overview?.collectAsStateWithLifecycle()?.value?.season?.id
                    Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal +
                        WindowInsetsSides.Bottom)).imePadding().padding(horizontal = 16.dp)) {
                        SavedMessage(nav, notice, notice.reason(season, cycle = id),
                            { nav.active(owner) && vm.canNavigate(id) }, { navigate(it) })
                    }
                }
            }
        }
        is SaleFormRoute -> {
            val vm = hiltViewModel<SaleFormViewModel>()
            val layer = remember(vm) { FormLayer() }
            val owner = nav.bind(visit, vm) {
                if (nav.active(it) && !vm.state.value.writing && !layer.close()) vm.leave()
            }
            val working = nav.workingSeason()
            SaleScreen(vm, route.mode, requireNotNull(id), working, layer, { nav.active(owner) }, owner.back) {
                val state = vm.state.value
                if (!state.writing) state.outcome?.let { nav.complete(owner, vm, it.operation()) }
            }
        }
        is HarvestRoute -> {
            val vm = hiltViewModel<HarvestFormViewModel>()
            val layer = remember(vm) { FormLayer() }
            val owner = nav.bind(visit, vm) {
                if (nav.active(it) && !vm.state.value.writing && !layer.close()) vm.leave()
            }
            HarvestScreen(vm, route.mode, requireNotNull(id), layer, { nav.active(owner) }, owner.back) {
                val state = vm.state.value
                if (state.finished && !state.writing) nav.complete(owner, vm, state.outcome)
            }
        }
        is ExpenseRoute -> {
            val vm = hiltViewModel<ExpenseFormViewModel>()
            val layer = remember(vm) { FormLayer() }
            val owner = nav.bind(visit, vm) {
                if (nav.active(it) && !vm.state.value.writing && vm.editor.state.value.draft == null && !layer.close()) vm.leave()
            }
            ExpenseScreen(vm, route.mode, requireNotNull(id), layer, { nav.active(owner) }, owner.back) {
                val state = vm.state.value
                if (state.finished && !state.writing && vm.editor.state.value.draft == null) nav.complete(owner, vm, state.outcome)
            }
        }
        is Create, is Edit -> {
            val vm = hiltViewModel<CycleFormViewModel>()
            val owner = nav.bind(visit, vm) {
                if (nav.active(it) && !vm.state.value.writing && vm.editor.state.value.draft == null) vm.leave()
            }
            FormScreen(vm, if (route is Create) Mode.CREATE else Mode.EDIT, requireNotNull(id),
                active = { nav.active(owner) }) {
                val state = vm.state.value
                if (state.finished && !state.writing && vm.editor.state.value.draft == null) {
                    if (state.opening != null) nav.openDuplicate(owner, vm, state.opening)
                    else nav.pop(owner, vm)
                }
            }
        }
    }
}

@Composable
private fun HistoryDestination(nav: Navigator, visit: Visit, id: UUID) {
    val vm = hiltViewModel<HistoryViewModel>()
    LaunchedEffect(vm, id) { vm.load(id) }
    val owner = nav.bind(visit, vm) { if (vm.state.value.editor == null) nav.pop(it) }
    val token = owner.interaction
    fun active() = nav.active(owner) && owner.interaction === token
    val s by vm.state.collectAsStateWithLifecycle()
    val filters = rememberFilterEditor(vm, token) { active() }
    fun open(target: NavKey) {
        if (active() && vm.state.value.editor == null) nav.open(owner, target)
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        HistoryScreen(s, filters, Modifier.weight(1f), { if (active()) owner.back() },
            { open(ExpenseRoute(ExpenseMode.EDIT, it.toString())) },
            { open(HarvestRoute(HarvestMode.EDIT, it.toString())) })
        nav.notice?.takeIf { it.source === visit && s.editor == null }?.let { notice ->
            SavedMessage(nav, notice, notice.journalReason(s.seasonId, vm, s, id),
                { active() && vm.state.value.editor == null }, { open(it) })
        }
    }
}
