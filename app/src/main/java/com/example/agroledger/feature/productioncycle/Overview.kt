package com.example.agroledger.feature.productioncycle

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import com.example.agroledger.feature.expense.JournalRow
import com.example.agroledger.feature.expense.chronology
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import java.math.BigInteger

data class Read<T>(val data: T? = null, val loading: Boolean = true, val failed: Boolean = false)

internal fun <T> read(source: () -> Flow<T>): Flow<Read<T>> = flow {
    emit(Read<T>())
    source().collect { emit(Read(it, loading = false)) }
}.catch {
    if (it is CancellationException) throw it
    emit(Read(loading = false, failed = true))
}

private inline fun <T> List<T>.totals(key: (T) -> UUID, amount: (T) -> Long): Map<UUID, BigInteger> {
    val result = mutableMapOf<UUID, BigInteger>()
    for (row in this) {
        val id = key(row)
        result[id] = result.getOrDefault(id, BigInteger.ZERO) + BigInteger.valueOf(amount(row))
    }
    return result
}

internal fun ExpenseList.costsByCycle() = items.totals({ it.expense.cycleId }, { it.expense.amountKopecks })
internal fun HarvestList.gramsByCycle() = items.totals({ it.harvest.cycleId }, { it.harvest.weightGrams })

internal fun ProductionCycleDetails.matchesCulture(query: String): Boolean {
    val key = CatalogName.parse(query)?.key ?: return true
    return CatalogName.parse(cropName)?.key?.contains(key) == true ||
        varietyName?.let { CatalogName.parse(it)?.key?.contains(key) } == true
}

internal fun recent(expenses: ExpenseList, harvests: HarvestList, sales: List<SaleRecord> = emptyList()): List<JournalRow> =
    (expenses.items.map(JournalRow::Cost) + harvests.items.map(JournalRow::Collection) +
        sales.map(JournalRow::Sold))
        .sortedWith(chronology).take(3)

internal fun Read<Sales>.forPositions(positions: Map<UUID, ProductionCycle>): Read<Sales> {
    val records = data ?: return this
    val valid = records.items.all {
        val source = it.source.cycle
        val current = positions[it.entry.sale.cycleId]
        current != null && current.id == source.id && current.seasonId == source.seasonId &&
            current.cropId == source.cropId && current.varietyId == source.varietyId
    }
    return if (valid) this else Read(loading = false, failed = true)
}

// Stock is an independent snapshot. Equal season totals can hide a transfer between positions.
internal fun checkedStock(ids: Set<UUID>, stock: Read<Map<UUID, BigInteger>>,
                          grams: Map<UUID, BigInteger>?, sales: Sales?): Read<BigInteger> {
    val values = stock.data ?: return Read(loading = stock.loading, failed = stock.failed)
    if (values.keys != ids || values.values.any { it.signum() < 0 }) return Read(loading = false, failed = true)
    if (grams != null && sales != null) {
        val sold = sales.items.totals({ it.entry.sale.cycleId }, { it.entry.sale.weightGrams })
        if (ids.any { grams.getOrDefault(it, BigInteger.ZERO) - sold.getOrDefault(it, BigInteger.ZERO) != values[it] })
            return Read(loading = false, failed = true)
    }
    return Read(values.values.fold(BigInteger.ZERO, BigInteger::add), loading = false)
}

private fun <T, R> Read<T>.convert(transform: (T) -> R) = Read(data?.let(transform), loading, failed)

data class Overview(
    val seasons: Read<List<Season>> = Read(),
    val selection: Read<UUID?> = Read(),
    val positions: Read<List<ProductionCycleDetails>> = Read(),
    val grams: Read<Map<UUID, BigInteger>> = Read(),
    val costs: Read<Map<UUID, BigInteger>> = Read(),
    val expenses: Read<ExpenseList> = Read(),
    val harvests: Read<HarvestList> = Read(),
    val sales: Read<Sales> = Read(),
    val balance: Read<BigInteger> = Read(),
) {
    internal val latest = expenses.data?.let { costs ->
        harvests.data?.let { harvest -> sales.data?.let { recent(costs, harvest, it.items) } }
    }
    val season = seasons.data?.find { it.id == selection.data }
    val total = positions.data.orEmpty().fold(BigInteger.ZERO) { sum, row ->
        sum + BigInteger.valueOf(row.cycle.areaSquareMeters)
    }
}

@HiltViewModel
class OverviewViewModel @Inject constructor(
    seasons: SeasonRepository,
    store: SelectedSeasonStore,
    cycles: ProductionCycleRepository,
    expenses: ExpenseRepository,
    harvests: HarvestRepository,
    sales: SaleRepository,
) : ViewModel() {
    private val reload = MutableStateFlow(0)
    private val reloadCosts = MutableStateFlow(0)
    private val reloadGrams = MutableStateFlow(0)
    private val reloadSales = MutableStateFlow(0)
    private val reloadStock = MutableStateFlow(0)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val context = reload.flatMapLatest { generation ->
        combine(read(seasons::observeSeasons), read { store.selectedSeasonId }) { list, id ->
            generation to Overview(list, id)
        }
    }.buffer(0).stateIn(viewModelScope, SharingStarted.Eagerly, 0 to Overview())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val metrics = context.map { (generation, current) -> current.season?.id to generation }
        .distinctUntilChanged().flatMapLatest { (id, generation) ->
            val active = context.filter { it.first == generation && it.second.season?.id == id }.map { it.second }
            if (id == null) return@flatMapLatest active
            combine(active, read { cycles.observeDetails(id) },
                reloadCosts.flatMapLatest { read { expenses.observeBySeason(id) } },
                reloadGrams.flatMapLatest { read { harvests.observeBySeason(id) } },
                reloadSales.flatMapLatest { read { sales.observeBySeason(id) } },
            ) { current, rows, costs, harvest, sold ->
                val positions = rows.convert { list -> list.filter { it.cycle.seasonId == id } }
                val byId = positions.data.orEmpty().associate { it.cycle.id to it.cycle }
                val costsHere = costs.checked { list ->
                    list.items.all { it.seasonId == id && it.expense.cycleId in byId }
                }
                val harvestHere = harvest.checked { list ->
                    list.items.all { it.seasonId == id && it.harvest.cycleId in byId }
                }
                current.copy(positions = positions, expenses = costsHere, harvests = harvestHere,
                    costs = costsHere.convert { it.costsByCycle() }, grams = harvestHere.convert { it.gramsByCycle() },
                    sales = sold.forPositions(byId))
            }
        }.buffer(0).stateIn(viewModelScope, SharingStarted.Eagerly, Overview())

    private fun <T> Read<T>.checked(valid: (T) -> Boolean) =
        if (data != null && !valid(data)) Read<T>(loading = false, failed = true) else this

    private fun Overview.scope() = season?.id to positions.data.orEmpty().mapTo(mutableSetOf()) { it.cycle.id }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val state = metrics.map { it.scope() }.distinctUntilChanged().flatMapLatest { scope ->
        val ids = scope.second
        val active = metrics.filter { it.scope() == scope }
        if (ids.isEmpty()) return@flatMapLatest active
        combine(active, reloadStock.flatMapLatest { read { sales.observeStock(ids) } }) { current, stock ->
            current.copy(balance = checkedStock(ids, stock, current.grams.data, current.sales.data))
        }
    }.buffer(0).stateIn(viewModelScope, SharingStarted.Eagerly, Overview())

    fun retry() { reload.value++ }

    fun retryMetrics(id: UUID) {
        val current = state.value
        if (current.season?.id != id) return
        if (current.costs.failed) reloadCosts.value++
        if (current.grams.failed) reloadGrams.value++
        if (current.sales.failed) reloadSales.value++
        if (current.balance.failed) reloadStock.value++
    }
}

internal fun ProductionResult<*>.message(): Int = when (this) {
    is ProductionResult.Invalid -> when (error) {
        ProductionFieldError.NAME_BLANK -> R.string.blank_name
        ProductionFieldError.NEGATIVE_AREA -> R.string.negative_area
    }
    is ProductionResult.Failure -> when (reason) {
        ProductionFailure.NOT_FOUND -> R.string.missing
        ProductionFailure.UUID_CONFLICT -> R.string.conflict
        ProductionFailure.DUPLICATE_NAME -> R.string.duplicate_name
        ProductionFailure.DUPLICATE_CYCLE -> R.string.duplicate_cycle
        ProductionFailure.SEASON_NOT_FOUND -> R.string.season_error_not_found
        ProductionFailure.CROP_NOT_FOUND -> R.string.missing_crop
        ProductionFailure.VARIETY_NOT_FOUND -> R.string.missing_variety
        ProductionFailure.WRONG_CROP -> R.string.wrong_crop
        ProductionFailure.HARVEST_COMPLETED -> R.string.locked
        ProductionFailure.HAS_EXPENSES -> R.string.cycle_has_expenses
        ProductionFailure.HAS_HARVESTS -> R.string.cycle_has_harvests
        ProductionFailure.HAS_SALES -> R.string.cycle_has_sales
    }
    else -> R.string.season_error_unexpected
}
