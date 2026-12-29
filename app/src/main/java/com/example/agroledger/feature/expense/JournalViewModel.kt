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
import com.example.agroledger.domain.validation.CatalogName
import com.example.agroledger.feature.operation.OperationOutcome
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class JournalMode(val expenses: Boolean, val harvests: Boolean, val sales: Boolean) {
    ALL(true, true, true),
    EXPENSES(true, false, false),
    HARVEST(false, true, false),
    SALES(false, false, true),
}

sealed class JournalRow(val date: LocalDate, val createdAt: Instant, val key: String) {
    data class Cost(val row: ExpenseDetails) : JournalRow(
        row.expense.date, row.expense.createdAt, "expense:${row.expense.id}"
    )
    data class Collection(val row: HarvestDetails) : JournalRow(
        row.harvest.date, row.harvest.createdAt, "harvest:${row.harvest.id}"
    )
    data class Sold(val row: SaleRecord) : JournalRow(
        row.entry.sale.date, row.entry.sale.createdAt, "sale:${row.entry.sale.id}"
    )
}

internal val chronology = compareByDescending<JournalRow> { it.date }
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

    internal fun accepts(item: Expense) = matches(item.cycleId, item.date) &&
        (category == null || category == item.categoryId) && (type == null || type == item.type)
    internal fun accepts(item: Sale) = matches(item.cycleId, item.date)
    internal fun accepts(item: Harvest) = matches(item.cycleId, item.date)

    fun applyTo(list: ExpenseList) = if (!active) list else ExpenseList(list.items.filter { accepts(it.expense) })
    fun applyTo(list: HarvestList) = if (!active) list else HarvestList(list.items.filter { accepts(it.harvest) })
}

data class JournalState(
    val season: Season? = null,
    val fixed: ProductionCycleDetails? = null,
    val message: Int? = null,
    val mode: JournalMode = JournalMode.ALL,
    val positions: List<ProductionCycleDetails> = emptyList(),
    val categories: List<ExpenseCategory> = emptyList(),
    val expenses: Read<ExpenseList> = Read(),
    val harvests: Read<HarvestList> = Read(),
    val sales: Read<Sales> = Read(),
    val rows: List<JournalRow> = emptyList(),
    val empty: Boolean = false,
    val filter: ExpenseFilter = ExpenseFilter(),
    val editing: ExpenseFilter? = null,
    val invalidPeriod: Boolean = false,
    val query: String = "",
    val expanded: Boolean = false,
    val scrollVersion: Long = 0,
    // Input survives successive keystrokes. Rows and chips also depend on the applied selection.
    val inputOwner: Any = Any(),
    val selectionOwner: Any = Any(),
    val editor: Any? = null,
) {
    val seasonId get() = season?.id ?: fixed?.cycle?.seasonId
    val applied get() = filter.forMode(mode)
    val failed get() = expenses.failed || harvests.failed || sales.failed
    val loading get() = expenses.loading || harvests.loading || sales.loading
    val ready get() = seasonId != null && !failed && !loading
    val oversized get() = query.length > 32768
}

internal data class JournalLabels(
    val expense: String, val harvest: String, val production: String, val selling: String, val sale: String,
) {
    fun matches(row: JournalRow, key: String): Boolean {
        fun any(vararg fields: String?) = fields.any {
            it != null && CatalogName.parse(it)?.key?.contains(key) == true
        }
        return when (row) {
            is JournalRow.Cost -> with(row.row) {
                any(cropName, varietyName, categoryName, this@JournalLabels.expense,
                    when (expense.type) {
                        ExpenseType.PRODUCTION -> production
                        ExpenseType.SELLING -> selling
                    }, expense.comment)
            }
            is JournalRow.Collection -> with(row.row) {
                any(cropName, varietyName, this@JournalLabels.harvest, harvest.comment)
            }
            is JournalRow.Sold -> with(row.row) {
                any(source.cropName, source.varietyName, sale, entry.sale.comment)
            }
        }
    }
}

// One render produces both rows and exact aggregates. Separate Room flows are not a transaction.
internal data class JournalSource(
    val season: Season? = null,
    val fixed: ProductionCycleDetails? = null,
    val message: Int? = null,
    val positions: Read<List<ProductionCycleDetails>> = Read(),
    val categories: Read<List<ExpenseCategory>> = Read(),
    val expenses: Read<ExpenseList> = Read(),
    val harvests: Read<HarvestList> = Read(),
    val sales: Read<Sales> = Read(),
) {
    val id get() = season?.id ?: fixed?.cycle?.seasonId

    fun render(s: JournalState, labels: JournalLabels?): JournalState {
        val mode = s.mode
        val required = listOfNotNull(positions, categories.takeIf { mode == JournalMode.EXPENSES },
            expenses.takeIf { mode.expenses }, harvests.takeIf { mode.harvests }, sales.takeIf { mode.sales })
        val failed = required.any { it.failed }
        val key = CatalogName.parse(s.query)?.key
        val loading = message == null && !failed && (required.any { it.loading } || (key != null && labels == null))
        val ready = id != null && !loading && !failed
        val costs = expenses.data?.takeIf { ready && mode.expenses }
        val collections = harvests.data?.takeIf { ready && mode.harvests }
        val filter = s.applied
        fun belongs(seasonId: UUID, cycle: UUID) = seasonId == id && (fixed == null || fixed.cycle.id == cycle)
        fun matches(row: JournalRow) = key == null || requireNotNull(labels).matches(row, key)
        var empty = ready
        val visibleCosts = costs?.let { list ->
            ExpenseList(list.items.filter {
                if (!belongs(it.seasonId, it.expense.cycleId)) return@filter false
                empty = false
                filter.accepts(it.expense) && matches(JournalRow.Cost(it))
            })
        }
        val visibleCollections = collections?.let { list ->
            HarvestList(list.items.filter {
                if (!belongs(it.seasonId, it.harvest.cycleId)) return@filter false
                empty = false
                filter.accepts(it.harvest) && matches(JournalRow.Collection(it))
            })
        }
        val visibleSales = sales.data?.takeIf { ready && mode.sales }?.let { list ->
            val cycles = positions.data.orEmpty().mapTo(mutableSetOf()) { it.cycle.id }
            val items = list.items.filter { record ->
                val cycle = record.source.cycle
                val sale = record.entry.sale
                if (!belongs(cycle.seasonId, cycle.id) || cycle.id != sale.cycleId || cycle.id !in cycles) {
                    return@filter false
                }
                empty = false
                filter.accepts(sale) && matches(JournalRow.Sold(record))
            }
            Sales(items, SaleTotals.calculate(items.map { it.entry.sale }))
        }
        val rows = buildList<JournalRow> {
            visibleCosts?.items?.mapTo(this) { JournalRow.Cost(it) }
            visibleCollections?.items?.mapTo(this) { JournalRow.Collection(it) }
            visibleSales?.items?.mapTo(this) { JournalRow.Sold(it) }
            sortWith(chronology)
        }
        return s.copy(season = season, fixed = fixed, message = message,
            positions = positions.data.orEmpty(), categories = categories.data.orEmpty(),
            expenses = Read(visibleCosts, loading, failed), harvests = Read(visibleCollections, loading, failed),
            sales = Read(visibleSales, loading, failed), rows = rows, empty = empty, editor = s.editor.takeIf { ready },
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
    private val sales: SaleRepository,
    handle: SavedStateHandle,
) : JournalModel(handle, expenses, harvests, sales) {
    init { retry() }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal override fun sources() =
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
                    read { expenses.observeBySeason(season.id) }, read { harvests.observeBySeason(season.id) },
                    read { sales.observeBySeason(season.id) }
                ) { positions, names, costs, collections, sold ->
                    JournalSource(season = season, positions = positions.copy(
                        data = positions.data?.filter { it.cycle.seasonId == season.id }),
                        categories = names, expenses = costs, harvests = collections, sales = sold)
                }
            }
}

@HiltViewModel
internal class HistoryViewModel @Inject constructor(
    private val cycles: ProductionCycleRepository,
    private val categories: ExpenseCategoryRepository,
    private val expenses: ExpenseRepository,
    private val harvests: HarvestRepository,
    private val sales: SaleRepository,
    handle: SavedStateHandle,
) : JournalModel(handle, expenses, harvests, sales) {
    private var cycle: UUID? = null

    fun load(id: UUID) {
        if (cycle == id) return
        check(cycle == null) // One immutable route per Visit.
        cycle = id
        retry()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun sources(): Flow<JournalSource> {
        val id = requireNotNull(cycle)
        return read { cycles.observeDetailsById(id) }.flatMapLatest { position ->
            val row = position.data?.takeIf { it.cycle.id == id }
            if (row == null) return@flatMapLatest flowOf(JournalSource(
                message = R.string.missing.takeUnless { position.failed || position.loading },
                positions = Read(loading = position.loading, failed = position.failed)))
            combine(read { categories.observeCategories() }, read { expenses.observeByCycle(id) },
                read { harvests.observeByCycle(id) }, read { sales.observeByCycle(id) }
            ) { names, costs, collections, sold ->
                JournalSource(fixed = row, positions = Read(listOf(row), loading = false),
                    categories = names, expenses = costs, harvests = collections, sales = sold)
            }
        }
    }
}

abstract class JournalModel internal constructor(
    private val handle: SavedStateHandle,
    private val costs: ExpenseRepository,
    private val collections: HarvestRepository,
    private val sold: SaleRepository,
) : ViewModel() {
    private val ui = MutableStateFlow(JournalState(filter = handle["filter"] ?: ExpenseFilter(),
        mode = handle["journalMode"] ?: JournalMode.ALL, query = handle["query"] ?: "",
        expanded = handle["expanded"] ?: false, scrollVersion = handle["scrollVersion"] ?: 0L))
    val state = ui.asStateFlow()
    private var source = JournalSource()
    private var labels: JournalLabels? = null
    private var job: Job? = null
    internal abstract fun sources(): Flow<JournalSource>

    internal fun savedRow(saved: OperationOutcome.Recorded): Flow<JournalRow?> = flow {
        when (saved) {
            is OperationOutcome.SaleSaved -> sold.observeById(saved.sale.id).collect {
                emit(it?.let(JournalRow::Sold))
            }
            is OperationOutcome.Saved -> when (saved.kind) {
                OperationOutcome.Kind.Expense -> costs.observeDetailsById(saved.id).collect {
                    emit(it?.let(JournalRow::Cost))
                }
                OperationOutcome.Kind.Harvest -> collections.observeDetailsById(saved.id).collect {
                    emit(it?.let(JournalRow::Collection))
                }
            }
        }
    }.catch {
        if (it is CancellationException) throw it
        emit(null)
    }

    fun retry() {
        job?.cancel()
        source = JournalSource()
        publish(ui.value.copy(inputOwner = Any(), editor = null, editing = null, invalidPeriod = false))
        job = viewModelScope.launch {
            sources().buffer(0).collect { next ->
                ensureActive()
                val previous = ui.value
                val id = next.id
                val changed = (id != null || next.message != null) && previous.filter.season != id
                fun reconcile(filter: ExpenseFilter): ExpenseFilter = when {
                    id == null && next.message == null -> filter
                    next.fixed != null || filter.season != id ||
                        next.positions.data?.none { it.cycle.id == filter.cycle } == true ->
                        filter.copy(season = id, cycle = null)
                    else -> filter
                }
                val editing = previous.editing?.takeIf {
                    it.season == id && previous.positions == next.positions.data &&
                        (previous.mode != JournalMode.EXPENSES || previous.categories == next.categories.data)
                }?.let(::reconcile)
                source = next
                publish(previous.copy(filter = reconcile(previous.filter), editing = editing,
                    editor = previous.editor.takeIf { editing != null },
                    scrollVersion = previous.scrollVersion + if (changed) 1 else 0,
                    invalidPeriod = editing != null && previous.invalidPeriod))
            }
        }
    }

    internal fun localize(value: JournalLabels) {
        if (labels == value) return
        labels = value
        publish(ui.value)
    }

    private fun publish(s: JournalState) {
        val old = ui.value
        val next = source.render(s, labels)
        val changed = next.mode != old.mode || old.seasonId != next.seasonId || next.ready != old.ready ||
            next.failed != old.failed || next.filter != old.filter || next.fixed != old.fixed
        handle["filter"] = next.filter
        handle["journalMode"] = next.mode
        handle["query"] = next.query.takeUnless { next.oversized }
        handle["scrollVersion"] = next.scrollVersion
        ui.value = next.copy(inputOwner = if (changed) Any() else next.inputOwner, selectionOwner = Any())
    }

    fun search(query: String) {
        val s = ui.value
        if (s.ready && s.editing == null && query != s.query) publish(s.copy(query = query))
    }

    fun expand() {
        val next = !ui.value.expanded
        handle["expanded"] = next
        ui.update { it.copy(expanded = next) }
    }

    fun select(mode: JournalMode) {
        if (mode != ui.value.mode) publish(ui.value.copy(mode = mode, editing = null, editor = null, invalidPeriod = false))
    }

    fun edit() {
        val s = ui.value
        if (s.ready && s.editor == null) ui.value = s.copy(editing = s.applied, editor = Any(), invalidPeriod = false)
    }

    fun cancel() {
        ui.update { it.copy(editing = null, editor = null, invalidPeriod = false) }
    }

    fun change(filter: ExpenseFilter) {
        val s = ui.value
        if (s.editing == null || filter.season != s.seasonId) return
        if (filter.cycle != null && (s.fixed != null || s.positions.none { it.cycle.id == filter.cycle })) return
        if (filter.category != null && filter.category != s.editing.category &&
            s.categories.none { it.id == filter.category }) return
        ui.value = s.copy(editing = filter.forMode(s.mode), invalidPeriod = false)
    }

    fun apply() {
        val s = ui.value
        val draft = s.editing ?: return
        if (draft.from != null && draft.to != null && draft.from > draft.to) {
            ui.value = s.copy(invalidPeriod = true)
        } else commit(draft)
    }

    internal fun remove(expected: JournalState, replacement: ExpenseFilter) {
        val s = ui.value
        if (s.ready && s.editor == null && s.selectionOwner === expected.selectionOwner &&
            s.applied == expected.applied) commit(replacement)
    }

    private fun commit(draft: ExpenseFilter) {
        val s = ui.value
        val filter = if (s.mode == JournalMode.EXPENSES) draft
            else draft.copy(category = s.filter.category, type = s.filter.type)
        publish(s.copy(filter = filter, editing = null, editor = null, invalidPeriod = false))
    }

    fun resetDraft() = change(ExpenseFilter(season = ui.value.seasonId))
    fun reset() = commit(ExpenseFilter(season = ui.value.seasonId))
}
