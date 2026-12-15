package com.example.agroledger.feature.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.example.agroledger.feature.expense.*
import com.example.agroledger.feature.harvest.*
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.feature.season.SeasonScreen
import com.example.agroledger.feature.season.SeasonUiState
import com.example.agroledger.feature.season.SeasonViewModel
import java.util.UUID
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable data object Operations : NavKey
@Serializable data object Categories : NavKey
@Serializable data class HarvestRoute(val mode: HarvestMode, val owner: String) : NavKey
@Serializable data class ExpenseRoute(val mode: ExpenseMode, val owner: String) : NavKey
@Serializable data object Home : NavKey
@Serializable data object Seasons : NavKey
@Serializable data object Catalog : NavKey
@Serializable data class Varieties(val cropId: String) : NavKey
@Serializable data class Details(val cycleId: String) : NavKey
@Serializable data class Create(val seasonId: String) : NavKey
@Serializable data class Edit(val cycleId: String) : NavKey

@Composable
private fun WithId(raw: String, back: () -> Unit, content: @Composable (UUID) -> Unit) {
    val id = runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { it.toString() == raw }
    if (id == null) Page(androidx.compose.ui.res.stringResource(R.string.missing), back) {}
    else content(id)
}

@Composable
fun AgroLedgerApp() {
    val stack = rememberNavBackStack(Home)
    var seasonState by remember { mutableStateOf<StateFlow<SeasonUiState>?>(null) }

    val forms = remember { mutableMapOf<ExpenseRoute, ExpenseFormViewModel>() }
    val harvestForms = remember { mutableMapOf<HarvestRoute, HarvestFormViewModel>() }
    val cards = remember { mutableMapOf<Details, DetailsViewModel>() }
    var journal by remember { mutableStateOf<JournalViewModel?>(null) }
    var directory by remember { mutableStateOf<CategoriesViewModel?>(null) }

    // An outgoing entry can still receive callbacks during its exit transition.
    fun pop(key: NavKey, completed: androidx.lifecycle.ViewModel? = null) {
        if (stack.size <= 1 || stack.last() !== key) return
        // A gesture may have started before the write or before BackHandler recomposed.
        if (key == Seasons && seasonState?.value?.isWriting != false) return
        if (key == Categories) {
            val vm = directory ?: return
            if (vm.editor.state.value.draft != null) return
        }
        if (key is Details) {
            val id = runCatching { UUID.fromString(key.cycleId) }.getOrNull()
            if (id?.toString() == key.cycleId && id != null && cards[key]?.canNavigate(id) != true) return
        }
        if (key is HarvestRoute) {
            val vm = harvestForms[key]
            if (vm == null) {
                if (runCatching { UUID.fromString(key.owner).toString() }.getOrNull() == key.owner) return
            } else {
                if (vm.state.value.writing) return
                if (completed == null) {
                    vm.leave()
                    return
                }
                if (vm !== completed || !vm.state.value.finished) return
            }
        }
        if (key is ExpenseRoute) {
            val vm = forms[key]
            if (vm == null) {
                if (runCatching { UUID.fromString(key.owner).toString() }.getOrNull() == key.owner) return
            } else {
                if (vm.editor.state.value.draft != null || vm.state.value.writing) return
                if (completed == null) {
                    vm.leave()
                    return
                }
                if (completed !== vm || !vm.state.value.finished) return
            }
        }
        stack.removeAt(stack.lastIndex)
    }
    fun open(from: NavKey, key: NavKey) {
        if (stack.last() === from && from != key) stack.add(key)
    }
    val displayed = stack.last()
    NavDisplay(
        backStack = stack,
        onBack = { pop(displayed) },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = entryProvider {
            entry<Home> {
                OverviewScreen(hiltViewModel(), { open(Home, Seasons) }, { open(Home, Catalog) },
                    { open(Home, Create(it.toString())) }, { open(Home, Details(it.toString())) },
                    { open(Home, Operations) })
            }
            entry<Seasons> {
                val vm = hiltViewModel<SeasonViewModel>()
                DisposableEffect(vm) {
                    seasonState = vm.uiState
                    onDispose { if (seasonState === vm.uiState) seasonState = null }
                }
                val state by vm.uiState.collectAsStateWithLifecycle()
                SeasonScreen(state, vm::onAction, onBack = { pop(Seasons) })
            }
            entry<Catalog> {
                CatalogScreen(hiltViewModel(), null, { pop(Catalog) }) { open(Catalog, Varieties(it.toString())) }
            }
            entry<Varieties> { key ->
                WithId(key.cropId, { pop(key) }) { CatalogScreen(hiltViewModel(), it, { pop(key) }) {} }
            }
            entry<Details> { key ->
                WithId(key.cycleId, { pop(key) }) { id ->
                    val vm = hiltViewModel<DetailsViewModel>()
                    DisposableEffect(vm) {
                        cards[key] = vm
                        onDispose { if (cards[key] === vm) cards.remove(key) }
                    }
                    val navigate: (NavKey) -> Unit = {
                        if (cards[key] === vm && vm.canNavigate(id)) open(key, it)
                    }
                    DetailsScreen(vm, id, { if (cards[key] === vm) pop(key) },
                        { navigate(Edit(key.cycleId)) },
                        { navigate(ExpenseRoute(ExpenseMode.CYCLE, key.cycleId)) },
                        { navigate(ExpenseRoute(ExpenseMode.EDIT, it.toString())) },
                        { navigate(HarvestRoute(HarvestMode.CYCLE, key.cycleId)) },
                        { navigate(HarvestRoute(HarvestMode.EDIT, it.toString())) })
                }
            }
            entry<Operations> {
                val vm = hiltViewModel<JournalViewModel>()
                DisposableEffect(vm) {
                    journal = vm
                    onDispose { if (journal === vm) journal = null }
                }
                val navigate: (NavKey) -> Unit = { if (journal === vm) open(Operations, it) }
                JournalScreen(vm, { if (journal === vm) pop(Operations) }, { navigate(Categories) },
                    { navigate(ExpenseRoute(ExpenseMode.SEASON, it.toString())) },
                    { navigate(ExpenseRoute(ExpenseMode.EDIT, it.toString())) },
                    { navigate(HarvestRoute(HarvestMode.SEASON, it.toString())) },
                    { navigate(HarvestRoute(HarvestMode.EDIT, it.toString())) })
            }
            entry<HarvestRoute> { key ->
                WithId(key.owner, { pop(key) }) { owner ->
                    val vm = hiltViewModel<HarvestFormViewModel>()
                    DisposableEffect(vm) {
                        harvestForms[key] = vm
                        onDispose { if (harvestForms[key] === vm) harvestForms.remove(key) }
                    }
                    HarvestScreen(vm, key.mode, owner,
                        { if (harvestForms[key] === vm) pop(key) }, { pop(key, vm) })
                }
            }
            entry<Categories> {
                val vm = hiltViewModel<CategoriesViewModel>()
                DisposableEffect(vm) {
                    directory = vm
                    onDispose { if (directory === vm) directory = null }
                }
                CategoriesScreen(vm) { pop(Categories) }
            }
            entry<ExpenseRoute> { key ->
                WithId(key.owner, { pop(key) }) { owner ->
                    val vm = hiltViewModel<ExpenseFormViewModel>()
                    DisposableEffect(vm) {
                        forms[key] = vm
                        onDispose { if (forms[key] === vm) forms.remove(key) }
                    }
                    ExpenseScreen(vm, key.mode, owner, { pop(key) }, { pop(key, vm) })
                }
            }
            entry<Create> { key ->
                WithId(key.seasonId, { pop(key) }) { FormScreen(hiltViewModel(), Mode.CREATE, it) { pop(key) } }
            }
            entry<Edit> { key ->
                WithId(key.cycleId, { pop(key) }) { FormScreen(hiltViewModel(), Mode.EDIT, it) { pop(key) } }
            }
        },
    )
}
