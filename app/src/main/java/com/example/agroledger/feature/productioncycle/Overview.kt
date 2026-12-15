package com.example.agroledger.feature.productioncycle

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.Serializable
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.math.BigInteger

data class Read<T>(val data: T? = null, val loading: Boolean = true, val failed: Boolean = false)

internal fun <T> read(source: () -> Flow<T>): Flow<Read<T>> = flow {
    emit(Read<T>())
    source().collect { emit(Read(it, loading = false)) }
}.catch {
    if (it is CancellationException) throw it
    emit(Read(loading = false, failed = true))
}

data class Overview(
    val seasons: Read<List<Season>> = Read(),
    val selection: Read<UUID?> = Read(),
    val positions: Read<List<ProductionCycleDetails>> = Read(),
) {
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
) : ViewModel() {
    private val reload = MutableStateFlow(0)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val state = reload.flatMapLatest {
        combine(read(seasons::observeSeasons), read { store.selectedSeasonId }) { list, id ->
            Overview(list, id)
        }.flatMapLatest { current ->
            val season = current.season
            if (season == null) flowOf(current)
            else read { cycles.observeDetails(season.id) }.map { current.copy(positions = it) }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Overview())

    fun retry() { reload.value++ }
}

@HiltViewModel
class DetailsViewModel @Inject constructor(
    private val cycles: ProductionCycleRepository,
    private val expenses: ExpenseRepository,
) : ViewModel() {
    private val result = MutableStateFlow(Read<ProductionCycleDetails?>())
    val state = result.asStateFlow()
    private var job: kotlinx.coroutines.Job? = null

    private val history = MutableStateFlow(Read<ExpenseList>())
    val expenseState = history.asStateFlow()
    private var readingExpenses: kotlinx.coroutines.Job? = null

    fun loadExpenses(id: UUID) {
        readingExpenses?.cancel()
        readingExpenses = viewModelScope.launch {
            read { expenses.observeByCycle(id) }.collect { history.value = it }
        }
    }

    fun load(id: UUID) {
        loadExpenses(id)
        job?.cancel()
        job = viewModelScope.launch {
            read { cycles.observeDetailsById(id) }.collect { result.value = it }
        }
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
    }
    else -> R.string.season_error_unexpected
}
