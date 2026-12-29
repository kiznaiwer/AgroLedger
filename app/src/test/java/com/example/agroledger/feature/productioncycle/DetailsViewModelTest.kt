package com.example.agroledger.feature.productioncycle

import androidx.lifecycle.viewModelScope
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.HarvestFieldError
import com.example.agroledger.feature.expense.ExpenseFake
import com.example.agroledger.feature.harvest.HarvestFake
import com.example.agroledger.feature.sale.SaleFake
import java.io.IOException
import java.time.*
import java.util.UUID
import java.util.UUID.randomUUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val clock = Clock.fixed(Instant.EPOCH, ZoneId.of("America/New_York"))
    private val today = LocalDate.now(clock)
    private val time = Instant.EPOCH
    private val row = ProductionCycle(randomUUID(), randomUUID(), randomUUID(), null, 2, null, time, time)
    private val details = ProductionCycleDetails(row, "Рожь", null, "Лето", SeasonStatus.ACTIVE)
    private val saved = MutableStateFlow(row)
    private val fake = HarvestFake()
    private val snapshot = CycleHarvestSnapshot(row.id, null, HarvestList(emptyList()))
    private val writes = mutableListOf<Pair<LocalDate?, HarvestConfirmations>>()
    private var answer: suspend () -> HarvestResult<ProductionCycle> = {
        val updated = row.copy(harvestCompletedOn = writes.last().first)
        saved.value = updated
        HarvestResult.Success(updated)
    }
    private val cycles = object : ProductionCycleRepository {
        override fun observeProductionCycleById(id: UUID) = saved.map { it.takeIf { it.id == id } }
        override fun observeDetailsById(id: UUID) = flowOf(details.takeIf { it.cycle.id == id })
        override suspend fun setHarvestCompletedOn(id: UUID, date: LocalDate?, confirmations: HarvestConfirmations):
            HarvestResult<ProductionCycle> {
            assertEquals(row.id, id)
            writes += date to confirmations
            return answer()
        }
        override fun observeProductionCycles(seasonId: UUID) = error("unexpected")
        override fun observeDetails(seasonId: UUID) = error("unexpected")
        override suspend fun create(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
                                    areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>) = error("unexpected")
        override suspend fun update(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
                                    areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>) = error("unexpected")
    }
    private var failRead = false
    private val harvests = object : HarvestRepository by fake {
        override fun observeCycleSnapshot(cycleId: UUID) = fake.snapshot.map {
            if (failRead) throw IOException()
            it
        }
    }
    private val sales = SaleFake()
    private val records = com.example.agroledger.feature.expense.JournalSalesFake()
    private val source = object : SaleRepository by sales {
        override fun observeByCycle(cycleId: UUID) = records.observeByCycle(cycleId)
    }
    private val vm = DetailsViewModel(cycles, ExpenseFake(), harvests, source) { clock }
    private val state get() = vm.state.value
    private val dialog get() = requireNotNull(state.dialog)

    @Before fun init() {
        Dispatchers.setMain(dispatcher)
        fake.snapshot.value = snapshot
        vm.load(row.id)
        dispatcher.scheduler.runCurrent()
    }

    @After fun reset() {
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun send() {
        vm.confirm(dialog)
        dispatcher.scheduler.runCurrent()
    }

    @Test fun saleListRetryPreservesDialogStockAndOwner() = runTest(dispatcher) {
        val feed = records.cycle(row.id)
        assertEquals(SaleTotals.calculate(emptyList()), state.verifiedSales.data!!.totals)
        sales.stock.value = mapOf(row.id to 100000.toBigInteger())
        val harvest = HarvestDetails(Harvest(randomUUID(), row.id, 100000, today, null, time, time),
            row.cropId, "Рожь", null, null, row.seasonId, "Лето", details.seasonStatus)
        fake.snapshot.value = snapshot.copy(harvestCompletedOn = today, harvests = HarvestList(listOf(harvest)))
        feed.result.value = Result.failure(IOException())
        runCurrent()
        assertTrue(state.verifiedSales.failed)
        assertTrue(state.sellable)
        assertEquals(100000.toBigInteger(), state.balance.data)
        vm.begin(state.source!!)
        val open = dialog
        val failed = state
        feed.result.value = null
        vm.retrySales(failed)
        runCurrent()
        assertTrue(state.sales.loading)
        val sale = Sale(randomUUID(), row.id, 60000, 500, today.minusYears(1), null, time, time)
        feed.send(SaleRecord(SaleVersion(sale, 1), details))
        runCurrent()
        assertSame(open, dialog)
        assertNull(state.balance.data)
        assertEquals(30000.toBigInteger(), state.verifiedSales.data!!.totals.totalKopecks)
        vm.cancel(open)
        assertTrue(state.sellable)
        sales.stock.value = mapOf(row.id to 40000.toBigInteger())
        runCurrent()
        assertEquals(40000.toBigInteger(), state.balance.data)
        assertEquals(today, state.source!!.completedOn)
        assertEquals(1, sales.requests.size)
        vm.load(randomUUID())
        vm.retrySales(failed)
        feed.send()
        runCurrent()
        assertEquals(0, feed.result.subscriptionCount.value)
        assertNull(state.verifiedSales.data)
    }

    @Test fun saleStockIsExactAndTiedToOwnerAndCurrentButton() = runTest(dispatcher) {
        assertNull(state.stock.data)
        assertFalse(state.stock.loading)
        assertFalse(state.sellable)
        val huge = Long.MAX_VALUE.toBigInteger() + 1.toBigInteger()
        sales.stock.value = mapOf(row.id to huge)
        runCurrent()
        val old = state
        assertEquals(huge, old.stock.data)
        assertTrue(vm.canSell(row.id, old))
        vm.begin(state.source!!)
        assertFalse(vm.canSell(row.id, state))
        vm.cancel(dialog)
        assertFalse(vm.canSell(row.id, old))
        sales.stock.value = mapOf(row.id to 0.toBigInteger())
        runCurrent()
        assertFalse(state.sellable)
        sales.stock.value = mapOf(row.id to huge)
        runCurrent()
        assertTrue(state.sellable)
        assertFalse(vm.canSell(row.id, old))
        val other = randomUUID()
        vm.load(other)
        assertTrue(state.stock.loading)
        assertNull(state.stock.data)
        runCurrent()
        assertEquals(setOf(other), sales.requests.last())
        assertFalse(state.sellable)
        assertFalse(vm.canSell(row.id, old))
    }

    @Test fun saleStockFailureAndRetryLeaveCardActive() = runTest(dispatcher) {
        sales.balances = { flow { throw IOException() } }
        vm.retryStock(state)
        runCurrent()
        val failed = state
        assertTrue(failed.stock.failed)
        assertTrue(vm.canNavigate(row.id))
        assertNotNull(failed.source)
        sales.balances = { flowOf(mapOf(row.id to 1.toBigInteger())) }
        vm.retryStock(failed)
        vm.retryStock(failed)
        runCurrent()
        assertEquals(3, sales.requests.size)
        assertTrue(vm.canSell(row.id, state))
        assertFalse(vm.canSell(row.id, failed))
    }

    @Test fun oneSnapshotDeterminesBothTotalAndCompletionEvenWhenDetailsLag() = runTest(dispatcher) {
        assertEquals(0, state.snapshot.data!!.harvests.totalGrams.signum())
        val record = Harvest(randomUUID(), row.id, Long.MAX_VALUE, today, null, time, time)
        val rows = List(2) {
            HarvestDetails(record.copy(id = randomUUID()), row.cropId, "Рожь", null, null,
                row.seasonId, "Лето", SeasonStatus.ACTIVE)
        }
        fake.snapshot.value = snapshot.copy(harvestCompletedOn = today, harvests = HarvestList(rows))
        runCurrent()
        assertNull(state.position.data!!.cycle.harvestCompletedOn)
        assertEquals(today, state.source!!.completedOn)
        assertEquals("18446744073709551614", state.snapshot.data!!.harvests.totalGrams.toString())
        assertEquals(rows, state.snapshot.data!!.harvests.items)
        failRead = true
        fake.snapshot.value = snapshot
        runCurrent()
        assertTrue(state.snapshot.failed)
        assertNull(state.snapshot.data)
        assertNull(state.source)
        failRead = false
        fake.snapshot.value = null
        vm.load(row.id, retry = true)
        runCurrent()
        assertFalse(state.snapshot.failed)
        assertFalse(state.snapshot.loading)
        assertNull(state.snapshot.data)
    }

    @Test fun completeCorrectAndReopenWaitForRepositorySnapshot() = runTest(dispatcher) {
        vm.begin(state.source!!)
        assertEquals(today, dialog.date)
        send()
        assertNull(state.source!!.completedOn)
        fake.snapshot.value = snapshot.copy(harvestCompletedOn = today)
        runCurrent()
        vm.begin(state.source!!)
        vm.changeDate(dialog, today.minusDays(1))
        send()
        fake.snapshot.value = snapshot.copy(harvestCompletedOn = today.minusDays(1))
        runCurrent()
        vm.begin(state.source!!, reopen = true)
        assertNull(dialog.date)
        send()
        assertEquals(today.minusDays(1), state.source!!.completedOn)
        fake.snapshot.value = snapshot
        runCurrent()
        assertNull(state.source!!.completedOn)
        assertEquals(listOf(today, today.minusDays(1), null), writes.map { it.first })
    }

    @Test fun latestSeasonThenZeroRequiresExplicitApprovalAndCancellationResetsBoth() = runTest(dispatcher) {
        val first = SeasonConfirmation(row.seasonId, SeasonStatus.COMPLETED)
        val latest = first.copy(status = SeasonStatus.ARCHIVED)
        val zero = ZeroHarvestConfirmation.Complete(row, today)
        answer = {
            when (writes.size) {
                1 -> HarvestResult.SeasonRequired(first)
                2 -> HarvestResult.SeasonRequired(latest)
                3, 5 -> HarvestResult.ZeroHarvestRequired(zero)
                4 -> HarvestResult.SeasonRequired(latest)
                else -> HarvestResult.Success(row.copy(harvestCompletedOn = today))
            }
        }
        vm.begin(state.source!!)
        send()
        val old = dialog
        send()
        vm.confirm(old)
        runCurrent()
        assertEquals(first, writes.last().second.season)
        send()
        assertEquals(latest, writes.last().second.season)
        val pending = dialog
        vm.cancel(pending)
        vm.confirm(pending)
        runCurrent()
        assertEquals(3, writes.size)
        send()
        assertEquals(HarvestConfirmations(), writes.last().second)
        send()
        send()
        assertEquals(HarvestConfirmations(season = latest, zero = zero), writes.last().second)
        assertNull(state.dialog)
    }

    @Test fun staleDateOwnerAndCompletionCallbacksCannotChangeAnotherState() = runTest(dispatcher) {
        vm.begin(state.source!!)
        val oldDate = dialog
        vm.changeDate(dialog, today.minusDays(1))
        vm.confirm(oldDate)
        assertEquals(today.minusDays(1), dialog.date)
        val pending = dialog
        fake.snapshot.value = snapshot.copy(harvestCompletedOn = today)
        runCurrent()
        vm.confirm(pending)
        assertTrue(state.conflict)
        assertNull(state.dialog)
        vm.begin(state.source!!, reopen = true)
        val oldOwner = dialog
        vm.load(randomUUID())
        runCurrent()
        vm.confirm(oldOwner)
        assertNull(state.dialog)
        assertTrue(writes.isEmpty())
    }

    @Test fun freshReadRejectsConcurrentChangeBeforeWrite() = runTest(dispatcher) {
        vm.begin(state.source!!)
        saved.value = row.copy(harvestCompletedOn = today.minusDays(2))
        send()
        assertTrue(writes.isEmpty())
        assertTrue(state.conflict)
        assertNull(state.dialog)
        assertTrue(vm.canNavigate(row.id))
    }

    @Test fun validationFailureAndCancellationPreserveDateAndUnlock() = runTest(dispatcher) {
        vm.begin(state.source!!)
        answer = { HarvestResult.Invalid(HarvestFieldError.FUTURE_DATE) }
        vm.changeDate(dialog, today.plusDays(2))
        send()
        val future = requireNotNull(dialog.error)
        assertEquals(today.plusDays(2), dialog.date)
        vm.changeDate(dialog, today.minusDays(2))
        answer = { HarvestResult.Invalid(HarvestFieldError.BEFORE_LAST_HARVEST) }
        send()
        assertNotEquals(future, requireNotNull(dialog.error))
        answer = { throw IOException() }
        send()
        assertNotNull(dialog.error)
        answer = { throw CancellationException() }
        send()
        assertEquals(today.minusDays(2), dialog.date)
        assertFalse(state.writing)
        assertNull(dialog.error)
    }

    @Test fun suspendedMutationBlocksNavigationNewActionsAndDoubleSubmit() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        answer = { gate.await(); HarvestResult.Success(row) }
        vm.begin(state.source!!)
        val submitted = dialog
        vm.confirm(submitted)
        runCurrent()
        assertTrue(state.writing)
        assertFalse(vm.canNavigate(row.id))
        vm.load(randomUUID())
        vm.begin(state.source!!)
        vm.confirm(submitted)
        runCurrent()
        assertNull(state.dialog)
        assertEquals(1, writes.size)
        gate.complete(Unit)
        runCurrent()
        assertTrue(vm.canNavigate(row.id))
        assertFalse(state.writing)
    }
}
