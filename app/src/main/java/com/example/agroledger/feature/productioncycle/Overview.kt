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

internal fun recent(expenses: ExpenseList, harvests: HarvestList): List<JournalRow> =
    (expenses.items.map(JournalRow::Cost) + harvests.items.map(JournalRow::Collection))
        .sortedWith(chronology).take(3)

private fun <T, R> Read<T>.convert(transform: (T) -> R) = Read(data?.let(transform), loading, failed)

data class Overview(
    val seasons: Read<List<Season>> = Read(),
    val selection: Read<UUID?> = Read(),
    val positions: Read<List<ProductionCycleDetails>> = Read(),
    val grams: Read<Map<UUID, BigInteger>> = Read(),
    val costs: Read<Map<UUID, BigInteger>> = Read(),
    val expenses: Read<ExpenseList> = Read(),
    val harvests: Read<HarvestList> = Read(),
) {
    internal val latest = expenses.data?.let { costs ->
        harvests.data?.let { recent(costs, it) }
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
) : ViewModel() {
    private val reload = MutableStateFlow(0)
    private val reloadCosts = MutableStateFlow(0)
    private val reloadGrams = MutableStateFlow(0)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val state = reload.flatMapLatest {
        combine(read(seasons::observeSeasons), read { store.selectedSeasonId }) { list, id ->
            Overview(list, id)
        }.flatMapLatest { current ->
            val season = current.season
            if (season == null) flowOf(current)
            else combine(
                read { cycles.observeDetails(season.id) },
                reloadCosts.flatMapLatest {
                    read { expenses.observeBySeason(season.id) }
                },
                reloadGrams.flatMapLatest {
                    read { harvests.observeBySeason(season.id) }
                },
            ) { rows, costs, grams -> current.copy(
                positions = rows, expenses = costs, harvests = grams,
                costs = costs.convert { it.costsByCycle() }, grams = grams.convert { it.gramsByCycle() },
            ) }
        }
    }.buffer(0).stateIn(viewModelScope, SharingStarted.Eagerly, Overview())

    fun retry() { reload.value++ }

    fun retryMetrics(id: UUID) {
        val current = state.value
        if (current.season?.id != id) return
        if (current.costs.failed) reloadCosts.value++
        if (current.grams.failed) reloadGrams.value++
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
