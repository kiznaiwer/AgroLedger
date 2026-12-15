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
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class JournalMode { ALL, EXPENSES, HARVEST }

sealed class JournalRow(val date: LocalDate, val createdAt: Instant, val key: String) {
    data class Cost(val row: ExpenseDetails) : JournalRow(
        row.expense.date, row.expense.createdAt, "expense:${row.expense.id}"
    )
    data class Collection(val row: HarvestDetails) : JournalRow(
        row.harvest.date, row.harvest.createdAt, "harvest:${row.harvest.id}"
    )
}

private val chronology = compareByDescending<JournalRow> { it.date }
    .thenByDescending { it.createdAt }
    .thenBy { it.key } // Type first, then canonical UUID even when the IDs coincide.

data class ExpenseFilter(
    val season: UUID? = null,
    val cycle: UUID? = null,
    val category: UUID? = null,
    val type: ExpenseType? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
) : Serializable {
    val active get() = cycle != null || category != null || type != null || from != null || to != null

    fun forMode(mode: JournalMode) = if (mode == JournalMode.EXPENSES) this else copy(category = null, type = null)

    private fun matches(id: UUID, date: LocalDate) = (cycle == null || cycle == id) &&
        (from == null || date >= from) && (to == null || date <= to)

    fun applyTo(list: ExpenseList) = if (!active) list else ExpenseList(list.items.filter { row ->
        val item = row.expense
        matches(item.cycleId, item.date) && (category == null || category == item.categoryId) &&
            (type == null || type == item.type)
    })

    fun applyTo(list: HarvestList) = if (!active) list else HarvestList(list.items.filter { row ->
        matches(row.harvest.cycleId, row.harvest.date)
    })
}

data class JournalState(
    val season: Season? = null,
    val message: Int? = null,
    val mode: JournalMode = JournalMode.ALL,
    val positions: List<ProductionCycleDetails> = emptyList(),
    val categories: List<ExpenseCategory> = emptyList(),
    val expenses: Read<ExpenseList> = Read(),
    val harvests: Read<HarvestList> = Read(),
    val rows: List<JournalRow> = emptyList(),
    val empty: Boolean = false,
    val filter: ExpenseFilter = ExpenseFilter(),
    val editing: ExpenseFilter? = null,
    val invalidPeriod: Boolean = false,
) {
    val applied get() = filter.forMode(mode)
    val failed get() = expenses.failed || harvests.failed
    val loading get() = expenses.loading || harvests.loading
}

// A failed stream blocks only the modes that use it. ALL never publishes a partial sum.
private data class JournalSource(
    val season: Season? = null,
    val message: Int? = null,
    val positions: Read<List<ProductionCycleDetails>> = Read(),
    val categories: Read<List<ExpenseCategory>> = Read(),
    val expenses: Read<ExpenseList> = Read(),
    val harvests: Read<HarvestList> = Read(),
) {
    fun render(s: JournalState): JournalState {
        val showExpenses = s.mode != JournalMode.HARVEST
        val showHarvests = s.mode != JournalMode.EXPENSES
        val required = listOfNotNull(positions, categories.takeIf { s.mode == JournalMode.EXPENSES },
            expenses.takeIf { showExpenses }, harvests.takeIf { showHarvests })
        val failed = required.any { it.failed }
        val loading = message == null && !failed && required.any { it.loading }
        val ready = season != null && !loading && !failed
        val costs = expenses.data?.takeIf { ready && showExpenses }
        val collections = harvests.data?.takeIf { ready && showHarvests }
        val filter = s.applied
        val visibleCosts = costs?.let(filter::applyTo)
        val visibleCollections = collections?.let(filter::applyTo)
        val rows = buildList<JournalRow> {
            visibleCosts?.items?.mapTo(this) { JournalRow.Cost(it) }
            visibleCollections?.items?.mapTo(this) { JournalRow.Collection(it) }
            if (s.mode == JournalMode.ALL) sortWith(chronology)
        }
        return s.copy(season = season, message = message,
            positions = positions.data.orEmpty(), categories = categories.data.orEmpty(),
            expenses = Read(visibleCosts, loading, failed), harvests = Read(visibleCollections, loading, failed),
            rows = rows, empty = ready && costs?.items.isNullOrEmpty() && collections?.items.isNullOrEmpty(),
            editing = s.editing.takeIf { ready }, invalidPeriod = ready && s.invalidPeriod)
    }
}

@HiltViewModel
class JournalViewModel @Inject constructor(
    private val seasons: SeasonRepository,
    private val selection: SelectedSeasonStore,
    private val cycles: ProductionCycleRepository,
    private val categories: ExpenseCategoryRepository,
    private val expenses: ExpenseRepository,
    private val harvests: HarvestRepository,
    private val handle: SavedStateHandle,
) : ViewModel() {
    private val ui = MutableStateFlow(JournalState(filter = handle["filter"] ?: ExpenseFilter(),
        mode = handle["journalMode"] ?: JournalMode.ALL))
    val state = ui.asStateFlow()
    private var source = JournalSource()
    private var job: Job? = null

    init { retry() }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun retry() {
        job?.cancel()
        job = viewModelScope.launch {
            read { combine(seasons.observeSeasons(), selection.selectedSeasonId, ::Pair) }
                .flatMapLatest { result ->
                    val (list, id) = result.data ?: return@flatMapLatest flowOf(JournalSource(
                        positions = Read(loading = result.loading, failed = result.failed)))
                    val season = list.find { it.id == id }
                    if (season == null) return@flatMapLatest flowOf(JournalSource(message = when {
                        list.isEmpty() -> R.string.season_empty
                        id == null -> R.string.season_no_selection
                        else -> R.string.stale
                    }))
                    combine(read { cycles.observeDetails(season.id) }, read { categories.observeCategories() },
                        read { expenses.observeBySeason(season.id) }, read { harvests.observeBySeason(season.id) }
                    ) { positions, names, costs, collections ->
                        JournalSource(season, null, positions, names, costs, collections)
                    }
                }.collect { next ->
                    val previous = ui.value
                    val id = next.season?.id
                    fun reconcile(filter: ExpenseFilter): ExpenseFilter = when {
                        id == null && next.message == null -> filter // unresolved or failed read
                        filter.season != id || next.positions.data?.none { it.cycle.id == filter.cycle } == true ->
                            filter.copy(season = id, cycle = null)
                        else -> filter
                    }
                    val editing = previous.editing?.takeIf { it.season == id }?.let(::reconcile)
                    source = next
                    publish(previous.copy(filter = reconcile(previous.filter), editing = editing,
                        invalidPeriod = editing != null && previous.invalidPeriod))
                }
        }
    }

    private fun publish(s: JournalState) {
        handle["filter"] = s.filter
        handle["journalMode"] = s.mode
        ui.value = source.render(s)
    }

    fun select(mode: JournalMode) {
        if (mode != ui.value.mode) publish(ui.value.copy(mode = mode, editing = null, invalidPeriod = false))
    }

    fun edit() {
        val s = ui.value
        if (s.season != null && !s.failed && !s.loading) ui.value = s.copy(editing = s.applied, invalidPeriod = false)
    }
    fun cancel() { ui.update { it.copy(editing = null, invalidPeriod = false) } }
    fun change(filter: ExpenseFilter) {
        val s = ui.value
        if (s.editing == null || filter.season != s.season?.id) return
        if (filter.cycle != null && s.positions.none { it.cycle.id == filter.cycle }) return
        ui.value = s.copy(editing = filter.forMode(s.mode), invalidPeriod = false)
    }

    fun apply() {
        val s = ui.value
        val draft = s.editing ?: return
        if (draft.from != null && draft.to != null && draft.from > draft.to) {
            ui.value = s.copy(invalidPeriod = true)
        } else commit(draft)
    }

    private fun commit(draft: ExpenseFilter) {
        val s = ui.value
        val filter = if (s.mode == JournalMode.EXPENSES) draft
            else draft.copy(category = s.filter.category, type = s.filter.type)
        publish(s.copy(filter = filter, editing = null, invalidPeriod = false))
    }

    fun resetDraft() = change(ExpenseFilter(season = ui.value.season?.id))
    fun reset() = commit(ExpenseFilter(season = ui.value.season?.id))
}
