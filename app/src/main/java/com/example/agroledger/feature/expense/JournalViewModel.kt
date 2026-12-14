package com.example.agroledger.feature.expense

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.feature.productioncycle.Read
import com.example.agroledger.feature.productioncycle.read
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.Serializable
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class ExpenseFilter(
    val season: UUID? = null,
    val cycle: UUID? = null,
    val category: UUID? = null,
    val type: ExpenseType? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
) : Serializable {
    val active get() = cycle != null || category != null || type != null || from != null || to != null

    fun applyTo(list: ExpenseList) = if (!active) list else ExpenseList(list.items.filter { row ->
        val item = row.expense
        (cycle == null || cycle == item.cycleId) && (category == null || category == item.categoryId) &&
            (type == null || type == item.type) && (from == null || item.date >= from) &&
            (to == null || item.date <= to)
    })
}

data class JournalState(
    val season: Season? = null,
    val message: Int? = null,
    val positions: List<ProductionCycleDetails> = emptyList(),
    val categories: List<ExpenseCategory> = emptyList(),
    val expenses: Read<ExpenseList> = Read(),
    val empty: Boolean = false,
    val filter: ExpenseFilter = ExpenseFilter(),
    val editing: ExpenseFilter? = null,
    val invalidPeriod: Boolean = false,
)

@HiltViewModel
class JournalViewModel @Inject constructor(
    private val seasons: SeasonRepository,
    private val selection: SelectedSeasonStore,
    private val cycles: ProductionCycleRepository,
    private val categories: ExpenseCategoryRepository,
    private val expenses: ExpenseRepository,
    private val handle: SavedStateHandle,
) : ViewModel() {
    private val ui = MutableStateFlow(JournalState(filter = handle["filter"] ?: ExpenseFilter()))
    val state = ui.asStateFlow()
    private var source: ExpenseList? = null
    private var job: Job? = null

    init { retry() }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun retry() {
        job?.cancel()
        job = viewModelScope.launch {
            read { combine(seasons.observeSeasons(), selection.selectedSeasonId, ::Pair) }
                .flatMapLatest { result ->
                    val (list, id) = result.data ?: return@flatMapLatest flowOf(JournalState(
                        expenses = Read(loading = result.loading, failed = result.failed)))
                    val season = list.find { it.id == id }
                    if (season == null) return@flatMapLatest flowOf(JournalState(message = when {
                        list.isEmpty() -> R.string.season_empty
                        id == null -> R.string.season_no_selection
                        else -> R.string.stale
                    }))
                    read {
                        combine(cycles.observeDetails(season.id), categories.observeCategories(),
                            expenses.observeBySeason(season.id), ::Triple)
                    }.map { snapshot ->
                        val data = snapshot.data
                        JournalState(season = season, positions = data?.first.orEmpty(),
                            categories = data?.second.orEmpty(),
                            expenses = Read(data?.third, snapshot.loading, snapshot.failed),
                            empty = data?.third?.items?.isEmpty() == true)
                    }
                }.collect { next ->
                    val previous = ui.value
                    val id = next.season?.id
                    val old = previous.filter
                    val filter = when {
                        id == null && next.message == null -> old // unresolved or failed read
                        old.season != id || (next.expenses.data != null &&
                            next.positions.none { it.cycle.id == old.cycle }) -> old.copy(season = id, cycle = null)
                        else -> old
                    }
                    val editing = previous.editing?.takeIf { it.season == id && next.expenses.data != null }
                        ?.let { draft -> draft.takeIf { next.positions.any { it.cycle.id == draft.cycle } }
                            ?: draft.copy(cycle = null) }
                    source = next.expenses.data
                    publish(next.copy(filter = filter, editing = editing,
                        invalidPeriod = editing != null && previous.invalidPeriod))
                }
        }
    }

    private fun publish(s: JournalState) {
        handle["filter"] = s.filter
        ui.value = s.copy(expenses = s.expenses.copy(data = source?.let(s.filter::applyTo)))
    }

    fun edit() { ui.update { it.copy(editing = it.filter, invalidPeriod = false) } }
    fun cancel() { ui.update { it.copy(editing = null, invalidPeriod = false) } }
    fun change(filter: ExpenseFilter) {
        val s = ui.value
        if (s.editing == null || filter.season != s.season?.id) return
        if (filter.cycle != null && s.positions.none { it.cycle.id == filter.cycle }) return
        ui.value = s.copy(editing = filter, invalidPeriod = false)
    }

    fun apply() {
        val s = ui.value
        val draft = s.editing ?: return
        if (draft.from != null && draft.to != null && draft.from > draft.to) {
            ui.value = s.copy(invalidPeriod = true)
        } else publish(s.copy(filter = draft, editing = null, invalidPeriod = false))
    }

    fun resetDraft() = change(ExpenseFilter(season = ui.value.season?.id))

    fun reset() = publish(ui.value.copy(filter = ExpenseFilter(season = ui.value.season?.id),
        editing = null, invalidPeriod = false))
}
