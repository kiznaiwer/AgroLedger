package com.example.agroledger.feature.productioncycle

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.feature.harvest.accept
import com.example.agroledger.feature.harvest.harvestError
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigInteger
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

// Only the snapshot supplies the displayed completion date, including during Room invalidation.
internal data class CompletionSource(
    val id: UUID,
    val season: UUID,
    val crop: UUID,
    val variety: UUID?,
    val completedOn: LocalDate?,
)

private fun ProductionCycle.source(date: LocalDate?) =
    CompletionSource(id, seasonId, cropId, varietyId, date)

// Each dialog instance is also a one-use callback token, even for identical repeated requests.
internal class CompletionDialog(
    val source: CompletionSource,
    val date: LocalDate?,
    val accepted: HarvestConfirmations = HarvestConfirmations(),
    val request: HarvestResult<*>? = null,
    val error: Int? = null,
)

internal data class DetailsState(
    val owner: UUID? = null,
    val position: Read<ProductionCycleDetails?> = Read(),
    val snapshot: Read<CycleHarvestSnapshot?> = Read(),
    val expenses: Read<ExpenseList> = Read(),
    val stock: Read<BigInteger?> = Read(),
    val sales: Read<Sales> = Read(),
    val dialog: CompletionDialog? = null,
    val writing: Boolean = false,
    val conflict: Boolean = false,
) {
    val verifiedSales get() = position.data?.cycle?.takeIf { it.id == owner }?.let {
        sales.forPositions(mapOf(it.id to it))
    } ?: Read()

    val balance: Read<BigInteger> get() {
        val id = owner ?: return Read()
        val value = stock.data ?: return Read(loading = stock.loading, failed = !stock.loading)
        val grams = snapshot.data?.takeIf { source != null }?.harvests?.gramsByCycle()
        return checkedStock(setOf(id), Read(mapOf(id to value), false), grams, verifiedSales.data)
    }

    val sellable get() = position.data?.cycle?.id == owner && owner != null &&
        stock.data?.signum() == 1 && !writing && dialog == null

    val source: CompletionSource? get() {
        val cycle = position.data?.cycle ?: return null
        val current = snapshot.data ?: return null
        if (cycle.id != owner || current.cycleId != owner) return null
        return cycle.source(current.harvestCompletedOn)
    }
}

@HiltViewModel
class DetailsViewModel @Inject constructor(
    private val cycles: ProductionCycleRepository,
    private val expenses: ExpenseRepository,
    private val harvests: HarvestRepository,
    private val sales: SaleRepository,
    private val clocks: Provider<Clock>,
) : ViewModel() {
    private val current = MutableStateFlow(DetailsState())
    internal val state = current.asStateFlow()
    private var reading: Job? = null
    private var stockJob: Job? = null
    private var salesJob: Job? = null

    internal fun retrySales(shown: DetailsState) {
        val id = shown.owner ?: return
        if (current.value === shown && shown.verifiedSales.failed) watchSales(id)
    }

    private fun watchSales(id: UUID) {
        salesJob?.cancel()
        current.update { it.copy(sales = Read()) }
        salesJob = viewModelScope.launch {
            read { sales.observeByCycle(id) }.collect { result ->
                if (isActive && current.value.owner == id) current.update { it.copy(sales = result) }
            }
        }
    }

    internal fun canSell(id: UUID, shown: DetailsState) =
        current.value === shown && shown.owner == id && shown.sellable

    internal fun retryStock(shown: DetailsState) {
        val id = shown.owner ?: return
        if (current.value === shown && canNavigate(id) && shown.balance.failed) {
            watchStock(id)
        }
    }

    private fun watchStock(id: UUID) {
        stockJob?.cancel()
        current.update { it.copy(stock = Read()) }
        stockJob = viewModelScope.launch {
            read { sales.observeStock(setOf(id)).map { values -> values[id]?.takeIf { values.size == 1 } } }.collect { result ->
                if (isActive && current.value.owner == id) current.update { it.copy(stock = result) }
            }
        }
    }

    fun canNavigate(id: UUID): Boolean = with(current.value) {
        (owner == null || owner == id) && !writing && dialog == null
    }

    internal fun load(id: UUID, retry: Boolean = false) {
        if (current.value.writing || (!retry && current.value.owner == id)) return
        subscribe(id)
    }

    private fun subscribe(id: UUID, conflict: Boolean = false) {
        reading?.cancel()
        current.value = DetailsState(owner = id, conflict = conflict)
        watchStock(id)
        watchSales(id)
        reading = viewModelScope.launch {
            combine(
                read { cycles.observeDetailsById(id) },
                read { harvests.observeCycleSnapshot(id) },
                read { expenses.observeByCycle(id) },
            ) { row, snapshot, history ->
                current.value.copy(position = row, snapshot = snapshot, expenses = history)
            }.collect { next ->
                if (!isActive || current.value.owner != id) return@collect
                val stale = next.dialog != null && next.dialog.source != next.source
                current.value = if (stale) next.copy(dialog = null, conflict = true) else next
            }
        }
    }

    internal fun begin(source: CompletionSource, reopen: Boolean = false) {
        val s = current.value
        if (!canNavigate(source.id) || s.source != source || (reopen && source.completedOn == null)) return
        val date = if (reopen) null else source.completedOn ?: LocalDate.now(clocks.get())
        current.value = s.copy(dialog = CompletionDialog(source, date), conflict = false)
    }

    internal fun changeDate(dialog: CompletionDialog, date: LocalDate) {
        val s = current.value
        if (s.writing || s.dialog !== dialog || dialog.request != null || dialog.date == null) return
        current.value = s.copy(dialog = CompletionDialog(dialog.source, date))
    }

    internal fun cancel(dialog: CompletionDialog) {
        val s = current.value
        if (s.writing || s.dialog !== dialog) return
        val draft = if (dialog.request == null) null else CompletionDialog(dialog.source, dialog.date)
        current.value = s.copy(dialog = draft)
    }

    internal fun confirm(dialog: CompletionDialog) {
        val s = current.value
        if (s.writing || s.dialog !== dialog || s.source != dialog.source) return
        val source = dialog.source
        val date = dialog.date
        val accepted = dialog.request?.let { dialog.accepted.accept(it) } ?: HarvestConfirmations()
        current.value = s.copy(writing = true, dialog = null)
        viewModelScope.launch {
            var next: CompletionDialog? = null
            var refresh = false
            try {
                // A fresh read also covers a delayed emission after another edit.
                val cycle = cycles.observeProductionCycleById(source.id).first()
                if (cycle == null || cycle.source(cycle.harvestCompletedOn) != source ||
                    current.value.source != source) {
                    refresh = true
                    return@launch
                }
                val result = cycles.setHarvestCompletedOn(source.id, date, accepted)
                next = when (result) {
                    is HarvestResult.Success -> null
                    is HarvestResult.Invalid, is HarvestResult.Failure ->
                        CompletionDialog(source, date, error = harvestError(result))
                    is HarvestResult.SeasonRequired, is HarvestResult.ZeroHarvestRequired,
                    is HarvestResult.ReopenRequired -> CompletionDialog(source, date, accepted, result)
                }
            } catch (e: CancellationException) {
                next = CompletionDialog(source, date)
                throw e
            } catch (_: Exception) {
                next = CompletionDialog(source, date, error = R.string.season_error_unexpected)
            } finally {
                val latest = current.value
                if (refresh || (next != null && latest.source != source)) {
                    subscribe(source.id, conflict = true)
                } else {
                    current.value = latest.copy(writing = false, dialog = next)
                }
            }
        }
    }
}
