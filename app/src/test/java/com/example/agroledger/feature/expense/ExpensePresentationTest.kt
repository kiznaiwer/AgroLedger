package com.example.agroledger.feature.expense

import com.example.agroledger.feature.operation.OperationOutcome
import com.example.agroledger.feature.navigation.SaveNotice
import com.example.agroledger.feature.productioncycle.Read
import com.example.agroledger.feature.sale.SaleOperation
import com.example.agroledger.feature.sale.SaleOutcome
import com.example.agroledger.feature.sale.base
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.feature.harvest.HarvestFake
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.MoneyError
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.math.BigInteger
import java.time.*
import java.util.UUID
import java.util.UUID.randomUUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class ExpensePresentationTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = mutableListOf<ViewModel>()
    private val clock = Clock.fixed(Instant.EPOCH, ZoneOffset.ofHours(-5))
    private val now = clock.instant()
    private val today = LocalDate.now(clock)
    private val a = Season(randomUUID(), "Весна", today, null, SeasonStatus.ACTIVE, null, now, now)
    private val b = a.copy(id = randomUUID(), name = "Лето")
    private val all = MutableStateFlow(listOf(a, b))
    private val selected = MutableStateFlow<UUID?>(a.id)
    private val first = ProductionCycle(randomUUID(), a.id, randomUUID(), null, 0, null, now, now)
    private val second = first.copy(id = randomUUID(), seasonId = b.id)
    private val rows = MutableStateFlow(listOf(first, second))
    private val category = ExpenseCategory(randomUUID(), "Услуги", now, now)
    private val names = MutableStateFlow(listOf(category))
    private val item = Expense(randomUUID(), first.id, category.id, ExpenseType.PRODUCTION, 123, today, "А", now, now)
    private val row = ExpenseDetails(item, category.name, first.cropId, "Лук", null, null, a.id, a.name, a.status)
    private val expenses = ExpenseFake().apply { record.value = row }
    private val store = object : SelectedSeasonStore {
        override val selectedSeasonId = selected
        override suspend fun selectSeason(id: UUID) = error("Unexpected selection")
    }
    private val seasons = object : SeasonRepository {
        override fun observeSeasons() = all
        override fun observeSeasonById(id: UUID) = all.map { list -> list.find { it.id == id } }
        override suspend fun complete(id: UUID) = error("unexpected")
        override suspend fun archive(id: UUID) = error("unexpected")
        override suspend fun create(id: UUID, name: String, startDate: LocalDate, endDate: LocalDate?,
                                    description: String?) = error("unexpected")
        override suspend fun update(id: UUID, name: String, startDate: LocalDate, endDate: LocalDate?,
                                    description: String?) = error("unexpected")
    }
    private val cycles = object : ProductionCycleRepository {
        override suspend fun setHarvestCompletedOn(
            id: UUID, date: LocalDate?, confirmations: HarvestConfirmations,
        ) = error("unexpected")
        override fun observeProductionCycles(seasonId: UUID) = rows.map { list -> list.filter { it.seasonId == seasonId } }
        override fun observeProductionCycleById(id: UUID) = rows.map { list -> list.find { it.id == id } }
        override fun observeDetails(seasonId: UUID) = observeProductionCycles(seasonId).map { list ->
            list.map { ProductionCycleDetails(it, "Лук", null, "Сезон", a.status) }
        }
        override fun observeDetailsById(id: UUID) = error("unexpected")
        override suspend fun create(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
            areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>) = error("unexpected")
        override suspend fun update(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
            areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>) = error("unexpected")
    }
    private var gate: CompletableDeferred<Unit>? = null
    private var attempts = 0
    private val categories = object : ExpenseCategoryRepository {
        override fun observeCategories() = names
        override fun observeById(id: UUID) = names.map { list -> list.find { it.id == id } }
        override suspend fun create(id: UUID, name: String): CategoryResult {
            attempts++
            gate?.await()
            val created = category.copy(id = id, name = name)
            names.value += created
            return CategoryResult.Success(created)
        }
        override suspend fun update(id: UUID, name: String) = error("unexpected")
    }

    @Before fun init() = Dispatchers.setMain(dispatcher)
    @After fun reset() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    private fun form(mode: ExpenseMode = ExpenseMode.SEASON, handle: SavedStateHandle = SavedStateHandle()) =
        ExpenseFormViewModel(expenses, categories, seasons, cycles, { clock }, handle).also {
            models += it
            it.start(mode, when (mode) {
                ExpenseMode.SEASON -> a.id
                ExpenseMode.CYCLE -> first.id
                ExpenseMode.EDIT -> item.id
            })
            dispatcher.scheduler.runCurrent()
        }

    private val harvest = HarvestDetails(
        Harvest(item.id, first.id, Long.MAX_VALUE, today, "А", now, now),
        first.cropId, row.cropName, null, null, a.id, a.name, a.status,
    )
    private val harvests = HarvestFake()
    private val sales = JournalSalesFake()

    private fun operations(handle: SavedStateHandle = SavedStateHandle(), repository: HarvestRepository = harvests) =
        JournalViewModel(seasons, store, cycles, categories, expenses, repository, sales, handle).also { models += it }

    private fun journal() = operations().also { it.select(JournalMode.EXPENSES) }

    private fun sold(
        position: ProductionCycle = first, id: UUID = item.id, date: LocalDate = today,
        grams: Long = 125, price: Long = 260, comment: String? = null, revision: Long = 1,
    ) = SaleRecord(SaleVersion(Sale(id, position.id, grams, price, date, comment, now, now), revision),
        ProductionCycleDetails(position, "Лук", "Белый ранний", all.value.single { it.id == position.seasonId }.name, a.status))

    private fun history(position: ProductionCycle): HistoryViewModel {
        val directory = object : ProductionCycleRepository by cycles {
            override fun observeDetailsById(id: UUID) = flowOf(sold(position).source.takeIf { it.cycle.id == id })
        }
        return HistoryViewModel(directory, categories, expenses, harvests, sales, SavedStateHandle()).also {
            models += it
            it.localize(labels)
            it.load(position.id)
        }
    }

    private fun saleNotice(record: SaleRecord): SaveNotice {
        val base = record.base()
        return SaveNotice(Any(), OperationOutcome.SaleSaved(SaleOutcome.Completed(
            SaleOperation.UPDATED, record.entry.sale.id, base.source, record.source.seasonName, base)))
    }

    @Test fun saleNoticeUsesInclusivePeriodBeforeSearchAndOnlyAppliedConditions() = runTest(dispatcher) {
        val vm = operations()
        vm.localize(labels)
        runCurrent()
        val date = today.minusYears(1)
        val record = sold(date = date, comment = "я".repeat(200) + " Оптовая\n партия")
        val notice = saleNotice(record)
        val filter = ExpenseFilter(a.id, first.id, category.id, item.type)
        val s = vm.state.value.copy(filter = filter, editing = filter.copy(cycle = randomUUID(), from = today))
        assertTrue(s.ready)
        assertFalse(notice.needsRow(a.id, s.copy(query = "   ")))
        assertNull(notice.reason(a.id, s))
        val row = JournalRow.Sold(record)
        for (term in listOf("", " ", " лУк ", "белый   ранНИЙ", "продАжа", "ОПТОВАЯ партия")) {
            assertNull(notice.rowReason(s.copy(query = term), labels, row))
        }
        val missing = s.copy(query = "рынок")
        assertTrue(notice.needsRow(a.id, missing))
        val saved = (notice.saved as OperationOutcome.SaleSaved).sale
        val legacy = SaveNotice(Any(), OperationOutcome.SaleSaved(saved.copy(base = null)))
        assertFalse(legacy.needsRow(a.id, missing))
        assertNull(legacy.rowReason(missing, labels, row))
        assertFalse(notice.needsRow(null, missing))
        assertFalse(notice.needsRow(b.id, missing))
        assertFalse(notice.needsRow(a.id, missing.copy(season = b)))
        assertFalse(notice.needsRow(a.id, missing.copy(filter = filter.copy(season = b.id))))
        assertFalse(notice.needsRow(a.id, missing.copy(sales = Read())))
        assertFalse(notice.needsRow(a.id, missing.copy(sales = Read(loading = false, failed = true))))
        val before = date.minusDays(1)
        val after = date.plusDays(1)
        for (period in listOf(filter.copy(from = date), filter.copy(to = date), filter.copy(from = date, to = date),
            filter.copy(from = before, to = date), filter.copy(from = date, to = after))) {
            assertTrue(notice.needsRow(a.id, s.copy(filter = period)))
            assertNull(notice.rowReason(s.copy(filter = period), labels, row))
            assertEquals(R.string.journal_outside_search, notice.rowReason(missing.copy(filter = period), labels, row))
        }
        for (period in listOf(filter.copy(from = after), filter.copy(to = before),
            filter.copy(from = after, to = today), filter.copy(from = before, to = before))) {
            val outside = missing.copy(filter = period)
            assertNull(notice.reason(a.id, outside))
            assertNull(notice.rowReason(outside, labels, null))
            assertEquals(R.string.op_filtered, notice.rowReason(outside, labels, row))
        }
    }

    @Test fun saleNoticeWithdrawsReasonOnMismatchDeletionOrReadErrorInEitherScope() = runTest(dispatcher) {
        val record = sold(comment = "партия", revision = 4)
        val notice = saleNotice(record)
        val log = operations().also { it.localize(labels) }
        val history = history(first)
        runCurrent()
        for (model in listOf(log, history)) {
            model.search("рынок")
            val state = model.state.value
            assertTrue(notice.needsRow(a.id, state))
            assertTrue(state.rows.isEmpty())
            val stream = MutableSharedFlow<Result<SaleRecord?>>()
            val reads = mutableListOf<UUID>()
            sales.byId = { id -> reads += id; stream.map { it.getOrThrow() } }
            val reasons = mutableListOf<Int?>()
            val job = launch {
                model.savedRow(notice.saved).collect { reasons += notice.rowReason(state, labels, it) }
            }
            runCurrent()
            assertEquals(listOf(item.id), reads)
            assertTrue(reasons.isEmpty())
            suspend fun checkEmission(value: SaleRecord?, expected: Int?) {
                val count = reasons.size
                stream.emit(Result.success(value))
                runCurrent()
                assertEquals(count + 1, reasons.size)
                assertEquals(expected, reasons.last())
            }
            checkEmission(null, null)
            val different = listOf(
                record.copy(entry = record.entry.copy(sale = record.entry.sale.copy(id = randomUUID()))),
                record.copy(source = record.source.copy(cycle = first.copy(cropId = randomUUID()))),
                record.copy(source = record.source.copy(cycle = first.copy(seasonId = b.id))),
                record.copy(entry = record.entry.copy(sale = record.entry.sale.copy(cycleId = second.id))),
                record.copy(entry = record.entry.copy(revision = 5)),
                record.copy(entry = record.entry.copy(sale = record.entry.sale.copy(comment = "замена"))),
                null,
            )
            for (other in different) {
                checkEmission(record, R.string.journal_outside_search)
                checkEmission(other, null)
            }
            checkEmission(record, R.string.journal_outside_search)
            checkEmission(record.copy(source = record.source.copy(cropName = "Рынок")), null)
            checkEmission(record, R.string.journal_outside_search)
            checkEmission(record.copy(source = record.source.copy(varietyName = "Рынок")), null)
            checkEmission(record, R.string.journal_outside_search)
            stream.emit(Result.failure(IOException()))
            runCurrent()
            assertTrue(job.isCompleted)
            assertNull(reasons.last())
            assertEquals(0, stream.subscriptionCount.value)
            assertEquals(listOf(item.id), reads)
        }
    }

    @Test fun replacingSaleNoticeCancelsPendingReadEvenForSameIdAndVersion() = runTest(dispatcher) {
        val record = sold()
        val old = saleNotice(record)
        val next = saleNotice(record)
        assertEquals(old.saved, next.saved)
        assertNotSame(old, next)
        val model = operations().also { it.localize(labels) }
        runCurrent()
        model.search("другое")
        val pending = CompletableDeferred<SaleRecord>()
        val current = CompletableDeferred<SaleRecord>()
        val requests = ArrayDeque(listOf(pending, current))
        val stopped = mutableListOf<Throwable?>()
        sales.byId = { flow { emit(requests.removeFirst().await()) }.onCompletion { stopped += it } }
        val reasons = mutableListOf<Int?>()
        fun collect(notice: SaveNotice) = launch {
            model.savedRow(notice.saved).collect { reasons += notice.rowReason(model.state.value, labels, it) }
        }
        val firstRead = collect(old)
        runCurrent()
        firstRead.cancelAndJoin()
        assertTrue(stopped.single() is CancellationException)
        val secondRead = collect(next)
        pending.complete(record)
        runCurrent()
        assertTrue(reasons.isEmpty())
        current.complete(record)
        secondRead.join()
        assertEquals(listOf(R.string.journal_outside_search), reasons)
        sales.byId = { flow { throw CancellationException() } }
        val cancelled = collect(next)
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertEquals(1, reasons.size)
    }

    @Test fun equalIdsAcrossFourModesRejectForeignAndInconsistentSales() = runTest(dispatcher) {
        val third = first.copy(id = randomUUID())
        rows.value += third
        val valid = sold()
        val foreign = sold(second, randomUUID())
        val wrongSeason = valid.copy(source = valid.source.copy(cycle = first.copy(seasonId = b.id)))
        val mismatch = valid.copy(source = sold(third).source)
        val missing = sold(first.copy(id = randomUUID()), randomUUID())
        expenses.list(a.id).value = Result.success(ExpenseList(listOf(row)))
        harvests.bySeason.value = HarvestList(listOf(harvest))
        sales.season(a.id).send(foreign, wrongSeason, mismatch, missing, valid)
        sales.cycle(first.id).send(foreign, wrongSeason, mismatch, sold(third), valid)
        val vm = operations()
        val history = history(first)
        runCurrent()
        val expected = listOf(JournalRow.Cost(row), JournalRow.Collection(harvest), JournalRow.Sold(valid))
        assertEquals(expected, vm.state.value.rows)
        assertEquals(listOf("expense:${item.id}", "harvest:${item.id}", "sale:${item.id}"),
            vm.state.value.rows.map { it.key })
        assertEquals(listOf(JournalRow.Sold(valid)), history.state.value.rows)
        for ((index, mode) in listOf(JournalMode.EXPENSES, JournalMode.HARVEST, JournalMode.SALES).withIndex()) {
            vm.select(mode)
            assertEquals(listOf(expected[index]), vm.state.value.rows)
        }
        sales.season(a.id).send(foreign, mismatch, wrongSeason, missing)
        sales.cycle(first.id).send(sold(third), foreign, mismatch, wrongSeason)
        runCurrent()
        for (model in listOf(vm, history)) {
            assertTrue(model.state.value.empty)
            assertTrue(model.state.value.rows.isEmpty())
            assertEquals(BigInteger.ZERO, model.state.value.sales.data!!.totals.totalGrams)
        }
    }

    @Test fun salesSearchDatesPositionAndHiddenFiltersSurviveRecreation() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val other = first.copy(id = randomUUID())
        rows.value += other
        val tail = "я".repeat(200) + " Оптовая\n партия"
        val target = sold(comment = tail)
        val earlier = sold(id = randomUUID(), date = today.minusDays(1), comment = tail)
        val later = sold(id = randomUUID(), date = today.plusDays(1), comment = tail)
        sales.season(a.id).send(target, earlier, later, sold(other, randomUUID(), comment = tail), sold(id = randomUUID()))
        val vm = operations(handle)
        vm.localize(labels)
        runCurrent()
        vm.select(JournalMode.EXPENSES)
        val filter = ExpenseFilter(a.id, first.id, category.id, item.type, today, today)
        vm.edit()
        vm.change(filter)
        vm.apply()
        vm.select(JournalMode.SALES)
        for (term in listOf(" лУк ", "белый   ранНИЙ", "продАжа")) {
            vm.search(term)
            assertEquals(2, vm.state.value.rows.size)
        }
        for (term in listOf("125", "260", "32", item.id.toString(), first.id.toString(), a.name, "нет")) {
            vm.search(term)
            assertTrue(vm.state.value.rows.isEmpty())
            assertFalse(vm.state.value.empty)
            assertEquals(SaleTotals(BigInteger.ZERO, BigInteger.ZERO), vm.state.value.sales.data!!.totals)
        }
        vm.search("ОПТОВАЯ партия")
        assertEquals(listOf(JournalRow.Sold(target)), vm.state.value.rows)
        val restored = operations(SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        runCurrent()
        assertTrue(restored.state.value.loading)
        restored.localize(labels)
        assertEquals(JournalMode.SALES, restored.state.value.mode)
        assertEquals("ОПТОВАЯ партия", restored.state.value.query)
        assertEquals(listOf(JournalRow.Sold(target)), restored.state.value.rows)
        restored.edit()
        restored.resetDraft()
        restored.cancel()
        assertEquals(filter, restored.state.value.filter)
        val both = restored.state.value
        restored.remove(both, both.applied.copy(from = null))
        assertEquals(listOf(JournalRow.Sold(target), JournalRow.Sold(earlier)), restored.state.value.rows)
        restored.remove(both, both.applied.copy(to = null))
        assertEquals(today, restored.state.value.applied.to)
        restored.edit()
        restored.change(both.applied.copy(to = null))
        restored.apply()
        assertEquals(listOf(JournalRow.Sold(later), JournalRow.Sold(target)), restored.state.value.rows)
        restored.reset()
        assertEquals(4, restored.state.value.rows.size)
        restored.select(JournalMode.EXPENSES)
        assertEquals(ExpenseFilter(a.id, category = category.id, type = item.type), restored.state.value.applied)
        restored.select(JournalMode.SALES)
        sales.season(a.id).send()
        runCurrent()
        assertTrue(restored.state.value.empty)
    }

    @Test fun salesSumRoundedTransactionsAndExceedLongIndependentlyOfCosts() = runTest(dispatcher) {
        val target = sold(comment = "партия")
        val other = sold(id = randomUUID())
        assertEquals(listOf(32L, 32L), listOf(target, other).map { it.entry.sale.amountKopecks })
        sales.season(a.id).send(target, other)
        expenses.list(a.id).value = Result.success(ExpenseList(listOf(row)))
        val vm = operations()
        vm.localize(labels)
        runCurrent()
        assertEquals(123.toBigInteger(), vm.state.value.expenses.data!!.totals.totalKopecks)
        assertEquals(SaleTotals(250.toBigInteger(), 64.toBigInteger()), vm.state.value.sales.data!!.totals)
        vm.search("партия")
        assertEquals(listOf(JournalRow.Sold(target)), vm.state.value.rows)
        assertEquals(SaleTotals(125.toBigInteger(), 32.toBigInteger()), vm.state.value.sales.data!!.totals)
        assertEquals(BigInteger.ZERO, vm.state.value.expenses.data!!.totals.totalKopecks)
        vm.search("")
        vm.select(JournalMode.SALES)
        val grams = 6_000_000_000_000_000_000L
        sales.season(a.id).send(sold(grams = grams, price = 1200), sold(id = randomUUID(), grams = grams, price = 1200))
        runCurrent()
        assertEquals(SaleTotals(BigInteger("12000000000000000000"), BigInteger("14400000000000000000")),
            vm.state.value.sales.data!!.totals)
        assertNull(vm.state.value.expenses.data)
    }

    @Test fun saleUpdateMoveAndLastDeletionRefreshBothScopesIndependently() = runTest(dispatcher) {
        val root = operations()
        val origin = history(first)
        val target = history(second)
        fun publish(record: SaleRecord?) {
            for (position in listOf(first, second)) {
                val records = listOfNotNull(record?.takeIf { it.entry.sale.cycleId == position.id }).toTypedArray()
                sales.season(position.seasonId).send(*records)
                sales.cycle(position.id).send(*records)
            }
        }
        fun checkScope(model: JournalModel, record: SaleRecord?) {
            val state = model.state.value
            assertTrue(state.ready)
            assertEquals(record == null, state.empty)
            assertEquals(listOfNotNull(record?.let(JournalRow::Sold)), state.rows)
            assertEquals(SaleTotals.calculate(listOfNotNull(record?.entry?.sale)), state.sales.data!!.totals)
        }
        publish(sold())
        runCurrent()
        origin.select(JournalMode.SALES)
        origin.search("Лук")
        checkScope(origin, sold())
        checkScope(root, sold())
        checkScope(target, null)
        val updated = sold(grams = 2000, revision = 2)
        publish(updated)
        runCurrent()
        checkScope(root, updated)
        checkScope(origin, updated)
        val moved = sold(second, grams = 2000, revision = 3)
        publish(moved)
        runCurrent()
        checkScope(root, null)
        checkScope(origin, null)
        checkScope(target, moved)
        assertEquals(a, root.state.value.season)
        assertEquals(JournalMode.ALL, root.state.value.mode)
        assertEquals("", root.state.value.query)
        selected.value = b.id
        runCurrent()
        checkScope(root, moved)
        checkScope(origin, null)
        assertEquals(first.id, origin.state.value.fixed!!.cycle.id)
        assertEquals("Лук", origin.state.value.query)
        publish(null)
        runCurrent()
        checkScope(root, null)
        checkScope(target, null)
    }

    @Test fun journalSortsDateThenInstantThenKindAndUuidWithDistinctKeys() = runTest(dispatcher) {
        val older = harvest.copy(harvest = harvest.harvest.copy(id = randomUUID(),
            date = today.minusDays(1), createdAt = now.plusSeconds(5)))
        val newer = harvest.copy(harvest = harvest.harvest.copy(id = randomUUID(), createdAt = now.plusNanos(1)))
        val low = harvest.copy(harvest = harvest.harvest.copy(id = UUID(0, 0)))
        val high = harvest.copy(harvest = harvest.harvest.copy(id = UUID(-1, -1)))
        harvests.bySeason.value = HarvestList(listOf(older, harvest, high, newer, low))
        expenses.list(a.id).value = Result.success(ExpenseList(listOf(row)))
        val vm = operations()
        runCurrent()
        val state = vm.state.value
        assertEquals(JournalMode.ALL, state.mode)
        assertEquals(listOf(JournalRow.Collection(newer), JournalRow.Cost(row), JournalRow.Collection(low),
            JournalRow.Collection(harvest), JournalRow.Collection(high), JournalRow.Collection(older)), state.rows)
        assertEquals(6, state.rows.distinctBy { it.key }.size)
    }

    @Test fun sharedFiltersKeepExactTotalsAndRestoreModeWithoutApplyingHiddenExpenseSettings() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val other = first.copy(id = randomUUID())
        rows.value += other
        val start = today.minusDays(1)
        val selling = row.copy(expense = item.copy(id = randomUUID(), date = start, type = ExpenseType.SELLING,
            categoryId = randomUUID(), amountKopecks = Long.MAX_VALUE))
        val production = row.copy(expense = item.copy(amountKopecks = Long.MAX_VALUE))
        val excluded = row.copy(expense = item.copy(id = randomUUID(), date = start.minusDays(1)))
        expenses.list(a.id).value = Result.success(ExpenseList(listOf(production, selling, excluded)))
        val earlier = harvest.copy(harvest = harvest.harvest.copy(id = randomUUID(), date = start))
        val outside = harvest.copy(harvest = harvest.harvest.copy(id = randomUUID(), date = today.plusDays(1)))
        val different = harvest.copy(harvest = harvest.harvest.copy(id = randomUUID(), cycleId = other.id))
        harvests.bySeason.value = HarvestList(listOf(outside, different, harvest, earlier))
        val vm = operations(handle)
        runCurrent()
        vm.select(JournalMode.EXPENSES)
        vm.edit()
        val filter = ExpenseFilter(a.id, first.id, category.id, item.type, start, today)
        vm.change(filter)
        vm.apply()
        assertEquals(listOf(JournalRow.Cost(production)), vm.state.value.rows)
        vm.select(JournalMode.ALL)
        val total = BigInteger("18446744073709551614")
        assertEquals(total, vm.state.value.expenses.data!!.totals.totalKopecks)
        assertEquals(total, vm.state.value.harvests.data!!.totalGrams)
        assertEquals(4, vm.state.value.rows.size)
        vm.select(JournalMode.HARVEST)
        val restored = operations(SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        runCurrent()
        assertEquals(JournalMode.HARVEST, restored.state.value.mode)
        assertEquals(listOf(JournalRow.Collection(harvest), JournalRow.Collection(earlier)), restored.state.value.rows)
        restored.edit()
        assertEquals(filter.copy(category = null, type = null), restored.state.value.editing)
        restored.resetDraft()
        restored.cancel()
        assertEquals(total, restored.state.value.harvests.data!!.totalGrams)
        restored.edit()
        restored.resetDraft()
        restored.apply()
        assertEquals(4, restored.state.value.rows.size)
        assertFalse(restored.state.value.applied.active)
        restored.select(JournalMode.ALL)
        assertEquals(7, restored.state.value.rows.size)
        restored.select(JournalMode.EXPENSES)
        assertEquals(filter.copy(cycle = null, from = null, to = null), restored.state.value.applied)
        restored.reset()
        assertFalse(restored.state.value.filter.active)
        assertEquals(3, restored.state.value.rows.size)
    }

    private fun assertWithheld(state: JournalState) {
        assertFalse(state.ready)
        assertFalse(state.empty)
        assertTrue(state.rows.isEmpty())
        assertNull(state.expenses.data)
        assertNull(state.harvests.data)
        assertNull(state.sales.data)
    }

    @Test fun saleDelayErrorAndRetryNeverPublishPartialResultsInAllOrSales() = runTest(dispatcher) {
        expenses.list(a.id).value = Result.success(ExpenseList(listOf(row)))
        harvests.bySeason.value = HarvestList(listOf(harvest))
        val source = sales.season(a.id)
        source.result.value = null
        val vm = operations()
        val seen = mutableListOf<JournalState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.toList(seen) }
        runCurrent()
        for (mode in listOf(JournalMode.ALL, JournalMode.SALES)) {
            vm.select(mode)
            assertTrue(vm.state.value.loading)
            assertWithheld(vm.state.value)
            vm.select(JournalMode.EXPENSES)
            assertEquals(listOf(JournalRow.Cost(row)), vm.state.value.rows)
            vm.select(mode)
            source.result.value = Result.failure(IOException())
            runCurrent()
            assertTrue(vm.state.value.failed)
            assertWithheld(vm.state.value)
            vm.select(JournalMode.HARVEST)
            assertEquals(listOf(JournalRow.Collection(harvest)), vm.state.value.rows)
            vm.select(mode)
            source.result.value = null
            vm.retry()
            assertWithheld(vm.state.value)
            runCurrent()
            assertTrue(vm.state.value.loading)
            assertEquals(1, source.result.subscriptionCount.value)
            source.send(sold())
            runCurrent()
            assertEquals(if (mode == JournalMode.ALL) 3 else 1, vm.state.value.rows.size)
            assertEquals(32.toBigInteger(), vm.state.value.sales.data!!.totals.totalKopecks)
            source.result.value = null
            vm.retry()
            runCurrent()
        }
        seen.filterNot { it.ready }.forEach(::assertWithheld)
        seen.filter { it.ready && it.mode.sales }.forEach {
            assertEquals(listOf(sold()), it.sales.data!!.items)
            assertEquals(if (it.mode == JournalMode.ALL) 3 else 1, it.rows.size)
        }
    }

    @Test fun seasonSwitchWhileWaitingDiscardsLateSalesAndEarlierTotals() = runTest(dispatcher) {
        sales.season(a.id).send(sold())
        sales.season(b.id).result.value = null
        val vm = operations()
        runCurrent()
        assertEquals(1, vm.state.value.rows.size)
        selected.value = b.id
        runCurrent()
        assertEquals(b, vm.state.value.season)
        assertWithheld(vm.state.value)
        sales.season(a.id).result.value = null
        selected.value = a.id
        runCurrent()
        assertEquals(0, sales.season(b.id).result.subscriptionCount.value)
        sales.season(b.id).send(sold(second))
        runCurrent()
        assertEquals(a, vm.state.value.season)
        assertTrue(vm.state.value.loading)
        assertWithheld(vm.state.value)
        sales.season(a.id).send(sold(grams = 500))
        runCurrent()
        assertEquals(500.toBigInteger(), vm.state.value.sales.data!!.totals.totalGrams)
    }

    @Test fun salesIgnoreDelayedAndFailedExpensesCategoriesAndHarvests() = runTest(dispatcher) {
        sales.season(a.id).send(sold())
        val costs = MutableStateFlow<Result<ExpenseList>?>(null)
        val kinds = MutableStateFlow<Result<List<ExpenseCategory>>?>(null)
        val collections = MutableStateFlow<Result<HarvestList>?>(null)
        val vm = JournalViewModel(seasons, store, cycles,
            object : ExpenseCategoryRepository by categories {
                override fun observeCategories() = kinds.filterNotNull().map { it.getOrThrow() }
            },
            object : ExpenseRepository by expenses {
                override fun observeBySeason(seasonId: UUID) = costs.filterNotNull().map { it.getOrThrow() }
            },
            object : HarvestRepository by harvests {
                override fun observeBySeason(seasonId: UUID) = collections.filterNotNull().map { it.getOrThrow() }
            }, sales, SavedStateHandle())
        models += vm
        runCurrent()
        for (failure in listOf(false, true)) {
            if (failure) {
                costs.value = Result.failure(IOException())
                collections.value = Result.failure(IOException())
                kinds.value = Result.failure(IOException())
                runCurrent()
            }
            for (mode in listOf(JournalMode.ALL, JournalMode.EXPENSES, JournalMode.HARVEST)) {
                vm.select(mode)
                assertWithheld(vm.state.value)
                assertEquals(failure, vm.state.value.failed)
                assertEquals(!failure, vm.state.value.loading)
            }
            vm.select(JournalMode.SALES)
            assertEquals(listOf(JournalRow.Sold(sold())), vm.state.value.rows)
            assertEquals(32.toBigInteger(), vm.state.value.sales.data!!.totals.totalKopecks)
        }
        costs.value = Result.success(ExpenseList(listOf(row)))
        collections.value = Result.success(HarvestList(listOf(harvest)))
        vm.retry()
        runCurrent()
        vm.select(JournalMode.ALL)
        assertEquals(3, vm.state.value.rows.size)
        vm.select(JournalMode.EXPENSES)
        assertTrue(vm.state.value.failed)
        assertWithheld(vm.state.value)
        vm.select(JournalMode.SALES)
        assertTrue(vm.state.value.ready)
    }

    @Test fun failedHarvestStreamOnSwitchCannotLeakOldSeasonOrPublishPartialTotals() = runTest(dispatcher) {
        val next = MutableStateFlow<Result<HarvestList>>(Result.failure(IOException()))
        val repository = object : HarvestRepository by harvests {
            override fun observeBySeason(seasonId: UUID) =
                if (seasonId == a.id) harvests.bySeason else next.map { it.getOrThrow() }
        }
        harvests.bySeason.value = HarvestList(listOf(harvest))
        val other = row.copy(expense = item.copy(id = randomUUID(), cycleId = second.id), seasonId = b.id)
        expenses.list(b.id).value = Result.success(ExpenseList(listOf(other)))
        val vm = operations(repository = repository)
        val seen = mutableListOf<JournalState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.toList(seen) }
        runCurrent()
        assertEquals(listOf(JournalRow.Collection(harvest)), vm.state.value.rows)
        vm.edit()
        vm.change(ExpenseFilter(a.id, first.id))
        vm.apply()
        selected.value = b.id
        runCurrent()
        assertEquals(0, harvests.bySeason.subscriptionCount.value)
        assertNull(vm.state.value.filter.cycle)
        assertTrue(vm.state.value.failed)
        assertNull(vm.state.value.expenses.data)
        assertNull(vm.state.value.harvests.data)
        assertFalse(seen.any { it.season == b && it.rows.isNotEmpty() })
        vm.select(JournalMode.EXPENSES)
        assertEquals(listOf(JournalRow.Cost(other)), vm.state.value.rows)
        vm.select(JournalMode.ALL)
        assertTrue(vm.state.value.failed)
        next.value = Result.success(HarvestList(emptyList()))
        vm.retry()
        runCurrent()
        assertEquals(listOf(JournalRow.Cost(other)), vm.state.value.rows)
        assertEquals(BigInteger.ZERO, vm.state.value.harvests.data!!.totalGrams)
        expenses.list(b.id).value = Result.failure(IOException())
        runCurrent()
        assertTrue(vm.state.value.failed)
        assertNull(vm.state.value.harvests.data)
        vm.select(JournalMode.HARVEST)
        assertTrue(vm.state.value.empty)
        assertFalse(vm.state.value.failed)
    }

    @Test fun journalSwitchCancelsAndClearsPositionEvenWhenNewSeasonFails() = runTest(dispatcher) {
        expenses.list(a.id).value = Result.success(ExpenseList(listOf(row)))
        val vm = journal()
        assertTrue(vm.state.value.expenses.loading)
        val seen = mutableListOf<JournalState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.toList(seen) }
        runCurrent()
        assertEquals(row, vm.state.value.expenses.data!!.items.single())
        vm.edit()
        vm.change(vm.state.value.filter.copy(cycle = first.id, category = category.id))
        vm.apply()
        expenses.list(b.id).value = Result.failure(IOException())
        selected.value = b.id
        runCurrent()
        assertEquals(0, expenses.list(a.id).subscriptionCount.value)
        assertTrue(vm.state.value.expenses.failed)
        assertNull(vm.state.value.expenses.data)
        assertNull(vm.state.value.filter.cycle)
        assertEquals(category.id, vm.state.value.filter.category)
        expenses.list(b.id).value = Result.success(ExpenseList(emptyList()))
        vm.retry()
        runCurrent()
        assertTrue(vm.state.value.empty)
        assertEquals(1, expenses.list(b.id).subscriptionCount.value)
        assertFalse(seen.any { it.season == b && it.expenses.data?.items?.contains(row) == true })
        selected.value = randomUUID()
        runCurrent()
        assertEquals(R.string.stale, vm.state.value.message)
        selected.value = null
        runCurrent()
        assertEquals(R.string.season_no_selection, vm.state.value.message)
        all.value = emptyList()
        runCurrent()
        assertEquals(R.string.season_empty, vm.state.value.message)
    }

    @Test fun combinedInclusiveFiltersRejectReversedDatesWithoutChangingBigIntegerTotals() = runTest(dispatcher) {
        val high = item.copy(amountKopecks = Long.MAX_VALUE)
        val start = high.copy(id = randomUUID(), date = today.minusDays(1))
        val data = listOf(high, start, item.copy(date = today.minusDays(2)), item.copy(date = today.plusDays(1)),
            item.copy(cycleId = randomUUID()), item.copy(categoryId = randomUUID()), item.copy(type = ExpenseType.SELLING))
        expenses.list(a.id).value = Result.success(ExpenseList(data.map { row.copy(expense = it) }))
        val vm = journal()
        runCurrent()
        val filter = ExpenseFilter(a.id, first.id, category.id, item.type, start.date, today)
        vm.edit()
        vm.change(filter)
        vm.apply()
        val list = vm.state.value.expenses.data!!
        assertEquals(listOf(high, start), list.items.map { it.expense })
        assertEquals(BigInteger("18446744073709551614"), list.totals.totalKopecks)
        assertEquals(BigInteger.ZERO, list.totals.sellingKopecks)
        vm.edit()
        vm.change(filter.copy(from = today.plusDays(1)))
        vm.apply()
        assertTrue(vm.state.value.invalidPeriod)
        assertEquals(filter, vm.state.value.filter)
        assertEquals(list, vm.state.value.expenses.data)
        vm.reset()
        assertEquals(7, vm.state.value.expenses.data!!.items.size)
    }

    @Test fun requiredFieldsMoneyAndRetryRetainIdentityAcrossRecreation() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(handle = handle)
        val initial = vm.state.value.draft!!
        assertEquals(today, initial.date)
        selected.value = b.id
        vm.save()
        assertEquals(R.string.choose_position, vm.state.value.error)
        vm.cycle(first.id)
        vm.save()
        assertEquals(R.string.choose_type, vm.state.value.error)
        vm.type(item.type)
        vm.save()
        assertEquals(R.string.choose_category, vm.state.value.error)
        vm.category(category.id)
        for ((text, expected) in listOf("" to MoneyError.EMPTY, "-1" to MoneyError.NEGATIVE,
            "1,234" to MoneyError.PRECISION, "x" to MoneyError.FORMAT, "9".repeat(22) to MoneyError.OVERFLOW)) {
            vm.amount(text)
            vm.save()
            assertEquals(expected, vm.state.value.moneyError)
        }
        vm.amount("0")
        vm.comment("текст")
        vm.date(today.plusDays(2))
        expenses.answer = { throw IOException() }
        vm.save()
        runCurrent()
        assertNotNull(vm.state.value.error)
        val restored = form(handle = handle)
        assertEquals(vm.state.value.draft, restored.state.value.draft)
        assertEquals(initial.id, restored.state.value.draft!!.id)
        assertEquals(a.id, restored.state.value.draft!!.season)
        assertEquals(1, expenses.writes.size)
        expenses.answer = { ExpenseResult.Failure(ExpenseFailure.UUID_CONFLICT) }
        restored.save()
        runCurrent()
        assertEquals(R.string.conflict, restored.state.value.error)
        assertEquals(expenses.writes.first(), expenses.writes.last())
        restored.leave()
        assertTrue(restored.state.value.discard)
        restored.cancel()
        assertEquals("текст", restored.state.value.draft!!.comment)
    }

    @Test fun staleDraftCannotOverwriteUneditedAmountWithSameTimestamp() = runTest(dispatcher) {
        val vm = form(ExpenseMode.EDIT)
        vm.comment("Ввод")
        expenses.record.value = row.copy(expense = item.copy(amountKopecks = 456))
        runCurrent()
        assertEquals(456L, vm.state.value.choices.data!!.existing!!.expense.amountKopecks)
        vm.save()
        runCurrent()
        assertTrue("Unexpected update: ${expenses.writes}", expenses.writes.isEmpty())
        assertEquals("Ввод", vm.state.value.draft!!.comment)
        assertEquals("1,23", vm.state.value.draft!!.amount)
    }

    @Test fun reloadUsesLatestSeasonPositionsAndDiscardsOnlyAfterConfirmation() = runTest(dispatcher) {
        val vm = form(ExpenseMode.EDIT)
        vm.comment("Ввод")
        expenses.record.value = row.copy(expense = item.copy(comment = "Изменение"))
        runCurrent()
        assertTrue(vm.state.value.conflict)
        assertEquals("Ввод", vm.state.value.draft!!.comment)
        vm.requestReload()
        assertTrue(vm.state.value.reloadRequested)
        vm.cancel()
        vm.confirmReload()
        vm.retry()
        runCurrent()
        assertTrue(vm.state.value.conflict)
        assertEquals("Ввод", vm.state.value.draft!!.comment)
        vm.requestReload()
        expenses.record.value = row.copy(seasonId = b.id, seasonName = b.name,
            expense = item.copy(cycleId = second.id, amountKopecks = 456, comment = "Новый текст"))
        vm.confirmReload()
        runCurrent()
        val state = vm.state.value
        assertFalse(state.conflict)
        assertFalse(state.reloadRequested)
        assertFalse(state.draft!!.changed)
        assertEquals(b.id, state.draft.season)
        assertEquals(second, state.positions.data!!.single().cycle)
        assertEquals("Новый текст", state.draft.comment)
        assertEquals("4,56", state.draft.amount)
        assertNull(state.pending)
        assertTrue(expenses.writes.isEmpty())
        vm.comment("После обновления")
        vm.save()
        runCurrent()
        val input = expenses.writes.single().first!!
        assertEquals(second.id, input.cycleId)
        assertEquals(456L, input.amountKopecks)
        assertEquals("После обновления", input.comment)
        assertTrue(vm.state.value.finished)
    }

    @Test fun serializedDraftRetainsOriginalVersionWithoutCopyingLargeComment() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        expenses.record.value = row.copy(expense = item.copy(comment = "Я".repeat(70000)))
        val vm = form(ExpenseMode.EDIT, handle)
        vm.comment("Короткий черновик")
        val bytes = ByteArrayOutputStream()
        ObjectOutputStream(bytes).use { it.writeObject(handle.get<ExpenseDraft>("expense")!!) }
        assertTrue(bytes.size() < 4096)
        val snapshot = ObjectInputStream(bytes.toByteArray().inputStream()).use { it.readObject() as ExpenseDraft }
        val unchanged = form(ExpenseMode.EDIT, SavedStateHandle(mapOf("expense" to snapshot)))
        assertFalse(unchanged.state.value.conflict)
        expenses.record.value = row.copy(expense = item.copy(comment = "Я".repeat(69999) + "Б"))
        runCurrent()
        assertTrue(vm.state.value.conflict)
        val restored = form(ExpenseMode.EDIT, SavedStateHandle(mapOf("expense" to snapshot)))
        assertTrue(restored.state.value.conflict)
        assertEquals("Короткий черновик", restored.state.value.draft!!.comment)
        restored.save()
        runCurrent()
        assertTrue(expenses.writes.isEmpty())
    }

    @Test fun namesAndSeasonStatusAreOutsideExpenseVersion() = runTest(dispatcher) {
        val vm = form(ExpenseMode.EDIT)
        vm.comment("Ввод")
        expenses.record.value = row.copy(categoryName = "Новое имя", cropName = "Перец",
            varietyName = "Новый сорт", seasonStatus = SeasonStatus.COMPLETED)
        runCurrent()
        assertFalse(vm.state.value.conflict)
        assertEquals("Ввод", vm.state.value.draft!!.comment)
        vm.save()
        runCurrent()
        assertEquals("Ввод", expenses.writes.single().first!!.comment)
        assertTrue(vm.state.value.finished)
    }

    @Test fun expenseChangeCancelsPendingUpdateAndInvalidatesLateConfirmation() = runTest(dispatcher) {
        val vm = form(ExpenseMode.EDIT)
        vm.comment("Ввод")
        val source = SeasonConfirmation(a.id, SeasonStatus.COMPLETED)
        expenses.answer = { ExpenseResult.ConfirmationRequired(setOf(source)) }
        vm.save()
        runCurrent()
        val pending = vm.state.value.pending!!
        expenses.record.value = row.copy(expense = item.copy(type = ExpenseType.SELLING))
        runCurrent()
        assertNull(vm.state.value.pending)
        assertTrue(vm.state.value.conflict)
        vm.confirm(pending)
        vm.save()
        runCurrent()
        assertEquals(1, expenses.writes.size)
        assertEquals("Ввод", vm.state.value.draft!!.comment)
        vm.requestReload()
        vm.confirmReload()
        runCurrent()
        vm.confirm(pending)
        vm.save()
        runCurrent()
        assertEquals(2, expenses.writes.size)
        assertTrue(expenses.writes.last().second.isEmpty())
        assertEquals(ExpenseType.SELLING, expenses.writes.last().first!!.type)
    }

    @Test fun finalReadStopsUpdateBeforeDetailsObserverCatchesUp() = runTest(dispatcher) {
        val vm = form(ExpenseMode.EDIT)
        vm.amount("2")
        vm.save()
        expenses.record.value = row.copy(expense = item.copy(date = today.minusDays(1)))
        runCurrent()
        assertTrue(expenses.writes.isEmpty())
        assertTrue(vm.state.value.conflict)
        assertEquals("2", vm.state.value.draft!!.amount)
    }

    @Test fun eachFilterCanBeRemovedWithoutChangingTheOthers() = runTest(dispatcher) {
        val filter = ExpenseFilter(a.id, first.id, category.id, item.type, today, today)
        val other = first.copy(id = randomUUID())
        rows.value += other
        val alternatives = listOf(
            filter.copy(cycle = null) to item.copy(cycleId = other.id),
            filter.copy(category = null) to item.copy(categoryId = randomUUID()),
            filter.copy(type = null) to item.copy(type = ExpenseType.SELLING),
            filter.copy(from = null) to item.copy(date = today.minusDays(1)),
            filter.copy(to = null) to item.copy(date = today.plusDays(1)),
        )
        val items = alternatives.map { it.second.copy(id = randomUUID()) }
        expenses.list(a.id).value = Result.success(ExpenseList((listOf(item) + items).map { row.copy(expense = it) }))
        val vm = journal()
        runCurrent()
        for ((index, option) in alternatives.withIndex()) {
            vm.edit()
            vm.change(filter)
            vm.apply()
            vm.edit()
            vm.change(option.first)
            assertEquals(filter, vm.state.value.filter)
            assertEquals(BigInteger.valueOf(123), vm.state.value.expenses.data!!.totals.totalKopecks)
            vm.apply()
            assertEquals(option.first, vm.state.value.filter)
            val list = vm.state.value.expenses.data!!
            assertEquals(listOf(item, items[index]), list.items.map { it.expense })
            assertEquals(BigInteger.valueOf(246), list.totals.totalKopecks)
        }
    }

    @Test fun resetInDialogCanBeCancelledOrAppliedWithoutChangingTotalsPrematurely() = runTest(dispatcher) {
        val selling = row.copy(expense = item.copy(id = randomUUID(), type = ExpenseType.SELLING, amountKopecks = 7))
        val full = ExpenseList(listOf(row, selling))
        expenses.list(a.id).value = Result.success(full)
        val vm = journal()
        runCurrent()
        val filter = ExpenseFilter(a.id, first.id, category.id, item.type, today, today)
        vm.edit()
        vm.change(filter)
        vm.apply()
        val applied = vm.state.value
        vm.edit()
        vm.change(filter.copy(from = today.plusDays(1)))
        vm.apply()
        assertTrue(vm.state.value.invalidPeriod)
        vm.resetDraft()
        assertFalse(vm.state.value.invalidPeriod)
        assertEquals(ExpenseFilter(a.id), vm.state.value.editing)
        assertEquals(filter, vm.state.value.filter)
        assertEquals(applied.expenses.data!!.totals, vm.state.value.expenses.data!!.totals)
        vm.cancel()
        assertEquals(applied, vm.state.value)
        vm.edit()
        vm.resetDraft()
        vm.apply()
        assertFalse(vm.state.value.filter.active)
        assertEquals(full, vm.state.value.expenses.data)
        assertEquals(BigInteger.valueOf(130), vm.state.value.expenses.data!!.totals.totalKopecks)
    }

    @Test fun transferReplacesOldStatusAndKeepsSourcePermissionOnlyForSameSnapshot() = runTest(dispatcher) {
        val vm = form(ExpenseMode.EDIT)
        assertEquals("1,23", vm.state.value.draft!!.amount)
        vm.comment("Ввод")
        assertEquals("Ввод", vm.state.value.draft!!.comment)
        vm.season(b.id)
        assertNull(vm.state.value.draft!!.cycle)
        runCurrent()
        vm.cycle(second.id)
        val source = SeasonConfirmation(a.id, SeasonStatus.COMPLETED)
        val target = SeasonConfirmation(b.id, SeasonStatus.COMPLETED)
        val archived = target.copy(status = SeasonStatus.ARCHIVED)
        expenses.answer = { ExpenseResult.ConfirmationRequired(setOf(source, target)) }
        vm.save()
        runCurrent()
        val pending = vm.state.value.pending!!
        vm.cancel()
        vm.confirm(pending)
        vm.save()
        runCurrent()
        vm.amount("4")
        assertNull(vm.state.value.pending)
        vm.save()
        runCurrent()
        assertTrue(expenses.writes.all { it.second.isEmpty() })
        assertEquals(3, expenses.writes.size)
        expenses.answer = { ExpenseResult.ConfirmationRequired(setOf(archived)) }
        vm.confirm(vm.state.value.pending!!)
        runCurrent()
        assertEquals(setOf(source, target), expenses.writes.last().second)
        expenses.answer = { ExpenseResult.Success(item) }
        vm.confirm(vm.state.value.pending!!)
        runCurrent()
        assertEquals(setOf(source, archived), expenses.writes.last().second)
        assertEquals(second.id, expenses.writes.last().first!!.cycleId)
        assertEquals(a.id, selected.value)
        assertTrue(vm.state.value.finished)
    }

    @Test fun deleteNeedsIntentThenSeasonAndInvalidatesOnObservedChangeOrProcessDeath() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(ExpenseMode.EDIT, handle)
        val required = SeasonConfirmation(a.id, SeasonStatus.COMPLETED)
        expenses.deletion = { ExpenseResult.ConfirmationRequired(setOf(required)) }
        vm.requestDelete()
        val intent = vm.state.value.pending!!
        vm.cancel()
        vm.confirm(intent)
        runCurrent()
        assertTrue(expenses.writes.isEmpty())
        vm.requestDelete()
        vm.confirm(vm.state.value.pending!!)
        runCurrent()
        val status = vm.state.value.pending!!
        assertTrue(status.action is ExpenseAction.Delete)
        assertEquals(setOf(required), status.missing)
        val restored = form(ExpenseMode.EDIT, handle)
        assertNull(restored.state.value.pending)
        expenses.record.value = row.copy(expense = item.copy(amountKopecks = 55))
        runCurrent()
        assertNull(vm.state.value.pending)
        vm.confirm(status)
        runCurrent()
        assertEquals(1, expenses.writes.size)
        assertFalse(vm.state.value.finished)
    }

    @Test fun inlineCategoryAndWriteGatesKeepDraftAndCompletionMarker() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val initial = form(ExpenseMode.CYCLE, handle)
        initial.type(item.type)
        initial.amount("12.34")
        initial.addCategory()
        initial.editor.change("Новое")
        val vm = form(ExpenseMode.CYCLE, handle)
        assertEquals(initial.editor.state.value.draft, vm.editor.state.value.draft)
        val pause = CompletableDeferred<Unit>()
        gate = pause
        vm.editor.save()
        vm.editor.save()
        vm.editor.close(true)
        vm.leave()
        runCurrent()
        assertEquals(1, attempts)
        assertTrue(vm.editor.state.value.writing)
        pause.complete(Unit)
        runCurrent()
        assertEquals(names.value.last().id, vm.state.value.draft!!.category)
        val save = CompletableDeferred<Unit>()
        expenses.answer = { save.await(); ExpenseResult.Success(item) }
        vm.save()
        vm.save()
        vm.amount("99")
        vm.leave(true)
        runCurrent()
        assertEquals(1, expenses.writes.size)
        assertEquals(1234L, expenses.writes.single().first!!.amountKopecks)
        assertTrue(vm.state.value.writing)
        assertFalse(vm.state.value.finished)
        save.complete(Unit)
        runCurrent()
        val restored = form(ExpenseMode.CYCLE, SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        assertTrue(restored.state.value.finished)
        assertNull(restored.state.value.draft)
        restored.save()
        runCurrent()
        assertEquals(1, expenses.writes.size)
    }

    @Test fun missingOriginNeverCreatesAndLargeDraftKeepsIdOnly() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(ExpenseMode.CYCLE, handle)
        vm.comment("я".repeat(32769))
        assertTrue(vm.state.value.draft!!.large)
        assertNull(handle.get<ExpenseDraft>("expense"))
        val restored = form(ExpenseMode.CYCLE, handle)
        assertEquals(vm.state.value.draft!!.id, restored.state.value.draft!!.id)
        rows.value = emptyList()
        runCurrent()
        restored.amount("0")
        restored.type(item.type)
        restored.category(category.id)
        restored.save()
        runCurrent()
        assertTrue(expenses.writes.isEmpty())
        assertNull(form(ExpenseMode.CYCLE).state.value.draft)
    }

    @Test fun delayedDeleteRejectsConcurrentActionsAndFailureNeedsFreshIntent() = runTest(dispatcher) {
        val vm = form(ExpenseMode.EDIT)
        val pause = CompletableDeferred<Unit>()
        expenses.deletion = {
            pause.await()
            ExpenseResult.Failure(ExpenseFailure.NOT_FOUND)
        }
        vm.requestDelete()
        val pending = vm.state.value.pending!!
        vm.confirm(pending)
        vm.confirm(pending)
        vm.save()
        vm.requestDelete()
        vm.comment("unexpected")
        vm.leave()
        runCurrent()
        assertTrue(vm.state.value.writing)
        assertEquals(1, expenses.writes.size)
        assertEquals(item.comment, vm.state.value.draft!!.comment)
        pause.complete(Unit)
        runCurrent()
        assertEquals(R.string.missing, vm.state.value.error)
        assertFalse(vm.state.value.finished)
        assertFalse(vm.state.value.writing)
        vm.confirm(pending)
        runCurrent()
        assertEquals(1, expenses.writes.size)
        vm.requestDelete()
        assertNotNull(vm.state.value.pending)
        assertTrue(vm.state.value.pending!!.accepted.isEmpty())
    }

    @Test fun idempotentRetryDelegatesDateAndCancellationDoesNotFinish() = runTest(dispatcher) {
        val vm = form(ExpenseMode.CYCLE)
        vm.amount("0")
        vm.category(category.id)
        vm.type(ExpenseType.SELLING)
        vm.date(today.plusDays(1))
        expenses.answer = { ExpenseResult.Invalid(com.example.agroledger.domain.validation.ExpenseFieldError.FUTURE_DATE) }
        vm.save()
        runCurrent()
        assertEquals(R.string.future_date, vm.state.value.error)
        expenses.answer = { throw CancellationException() }
        vm.save()
        runCurrent()
        assertFalse(vm.state.value.writing)
        assertFalse(vm.state.value.finished)
        expenses.answer = { ExpenseResult.Success(item.copy(id = vm.state.value.draft!!.id)) }
        vm.save()
        runCurrent()
        assertEquals(3, expenses.writes.size)
        assertEquals(1, expenses.writes.distinct().size)
        assertTrue(vm.state.value.finished)
    }

    @Test fun explicitCycleChangeZeroAndMaximumPreserveOutcomeWithoutInheritingFields() = runTest(dispatcher) {
        val other = first.copy(id = randomUUID(), varietyId = randomUUID())
        rows.value += other
        for (amount in listOf(0L, Long.MAX_VALUE)) {
            val handle = SavedStateHandle()
            val vm = form(ExpenseMode.CYCLE, handle)
            val draft = vm.state.value.draft!!
            assertEquals(first.id, draft.cycle)
            assertEquals(today, draft.date)
            assertNull(draft.type)
            assertNull(draft.category)
            assertEquals("", draft.amount)
            assertEquals("", draft.comment)
            vm.cycle(other.id)
            vm.amount(com.example.agroledger.domain.validation.Byn.format(amount))
            vm.type(ExpenseType.SELLING)
            vm.category(category.id)
            vm.save()
            runCurrent()
            val input = expenses.writes.last().first!!
            assertEquals(amount, input.amountKopecks)
            assertEquals(other.id, input.cycleId)
            val restored = form(ExpenseMode.CYCLE, handle)
            assertEquals(OperationOutcome.Saved(a.id, input), restored.state.value.outcome)
            restored.save()
            runCurrent()
        }
        assertEquals(2, expenses.writes.size)
        assertNotEquals(expenses.writes.first().first!!.id, expenses.writes.last().first!!.id)
    }

    @Test fun savedFactsExplainFiltersWithoutGuessingFromDelayedRows() = runTest(dispatcher) {
        val saved = OperationOutcome.Saved(item.id, a.id, first.id, today, OperationOutcome.Kind.Expense,
            category.id, item.type)
        val message = com.example.agroledger.feature.navigation.SaveNotice(Any(), saved)
        val journal = JournalState(season = a, mode = JournalMode.EXPENSES)
        assertNull(message.reason(a.id, journal))
        assertEquals(R.string.op_other_season, message.reason(b.id))
        assertEquals(R.string.op_other_cycle, message.reason(a.id, cycle = second.id))
        assertEquals(R.string.op_mode, message.reason(a.id, journal.copy(mode = JournalMode.HARVEST)))
        for (filter in listOf(ExpenseFilter(type = ExpenseType.SELLING), ExpenseFilter(category = randomUUID()),
            ExpenseFilter(cycle = second.id), ExpenseFilter(from = today.plusDays(1)),
            ExpenseFilter(to = today.minusDays(1)))) {
            assertEquals(R.string.op_filtered, message.reason(a.id, journal.copy(filter = filter)))
        }
        assertNull(message.reason(a.id, journal.copy(mode = JournalMode.ALL,
            filter = ExpenseFilter(type = ExpenseType.SELLING, from = today, to = today))))
    }

    private val labels = JournalLabels("Расход", "Урожай", "Производственный", "Реализационный", "Продажа")

    @Test fun journalSearchUsesEachWholeFieldAndLatestNamesWithoutNumericMetadata() = runTest(dispatcher) {
        val cost = row.copy(varietyName = "Белый ранний", expense = item.copy(comment = "а".repeat(900) + " Сухая\n земля"))
        val collection = harvest.copy(harvest = harvest.harvest.copy(comment = "После дождя"))
        expenses.list(a.id).value = Result.success(ExpenseList(listOf(cost)))
        harvests.bySeason.value = HarvestList(listOf(collection))
        val vm = operations()
        vm.localize(labels)
        runCurrent()
        fun expect(text: String, n: Int, kopecks: Long, grams: Long) {
            vm.search(text)
            val s = vm.state.value
            assertEquals(text, n, s.rows.size)
            assertEquals(text, kopecks.toBigInteger(), s.expenses.data!!.totals.totalKopecks)
            assertEquals(text, grams.toBigInteger(), s.harvests.data!!.totalGrams)
        }
        for (text in listOf("  лУК ", "\n\t", "")) expect(text, 2, 123, Long.MAX_VALUE)
        for (text in listOf("БЕЛЫЙ\u00a0  ран", "слуГ", "расХОД", "Производственный", "сухая земля")) {
            expect(text, 1, 123, 0)
        }
        for (text in listOf("урОЖай", "ПОСЛЕ дождЯ")) expect(text, 1, 0, Long.MAX_VALUE)
        for (text in listOf("123", "1,23", Long.MAX_VALUE.toString(), today.toString(), item.id.toString(),
            "PRODUCTION", "лук белый", a.name)) expect(text, 0, 0, 0)
        expect("новое", 0, 0, 0)
        expenses.list(a.id).value = Result.success(ExpenseList(listOf(cost.copy(categoryName = "Новое"))))
        runCurrent()
        expect("новое", 1, 123, 0)
        expenses.list(a.id).value = Result.success(ExpenseList(emptyList()))
        runCurrent()
        expect("новое", 0, 0, 0)
        assertFalse(vm.state.value.empty)
        vm.select(JournalMode.EXPENSES)
        assertTrue(vm.state.value.empty)
    }

    @Test fun exactFilteredSearchChipsRestorationAndSeasonRoundTripRejectStaleEvents() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val max = item.copy(amountKopecks = Long.MAX_VALUE, comment = "семена")
        val data = listOf(max, max.copy(id = randomUUID()), max.copy(id = randomUUID(), comment = "навоз"),
            max.copy(id = randomUUID(), date = today.minusDays(1)), max.copy(id = randomUUID(), categoryId = randomUUID()),
            max.copy(id = randomUUID(), cycleId = randomUUID()), max.copy(id = randomUUID(), type = ExpenseType.SELLING))
        expenses.list(a.id).value = Result.success(ExpenseList(data.map { row.copy(expense = it) }))
        val vm = operations(handle)
        vm.localize(labels)
        runCurrent()
        vm.select(JournalMode.EXPENSES)
        vm.search("СЕМЕНА")
        vm.edit()
        val f = ExpenseFilter(a.id, first.id, category.id, item.type, today, today)
        vm.change(f)
        vm.apply()
        vm.expand()
        val before = vm.state.value
        assertEquals(2, before.rows.size)
        assertEquals(BigInteger("18446744073709551614"), before.expenses.data!!.totals.totalKopecks)
        vm.remove(before, f.copy(from = null))
        assertEquals(3, vm.state.value.rows.size)
        vm.edit()
        vm.change(f)
        vm.apply()
        vm.remove(before, f.copy(to = null))
        assertEquals(f, vm.state.value.filter)
        val restored = operations(SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        restored.localize(labels)
        runCurrent()
        assertTrue(restored.state.value.expanded)
        assertEquals(before.rows, restored.state.value.rows)
        assertEquals(before.query, restored.state.value.query)
        vm.edit()
        vm.resetDraft()
        vm.cancel()
        assertEquals(f, vm.state.value.filter)
        val old = vm.state.value
        selected.value = b.id
        runCurrent()
        selected.value = a.id
        runCurrent()
        assertNotSame(old.inputOwner, vm.state.value.inputOwner)
        assertEquals(f.copy(cycle = null), vm.state.value.filter)
        vm.select(JournalMode.ALL)
        vm.reset()
        assertEquals(ExpenseFilter(a.id, category = category.id, type = item.type), vm.state.value.filter)
        assertEquals(6, vm.state.value.rows.size)
        vm.search("X".repeat(32769))
        assertTrue(vm.state.value.oversized)
        assertEquals(32769, vm.state.value.query.length)
        assertNull(handle.get<String>("query"))
    }

    @Test fun historyRejectsForeignRowsSurvivesSelectionAndCancelsOnMissingOrFailedPosition() = runTest(dispatcher) {
        val position = ProductionCycleDetails(first, "Лук", null, a.name, a.status)
        val source = MutableStateFlow<Result<ProductionCycleDetails?>>(Result.success(position))
        val directory = object : ProductionCycleRepository by cycles {
            override fun observeDetailsById(id: UUID) = source.map { it.getOrThrow() }
        }
        val foreign = row.copy(expense = item.copy(cycleId = second.id))
        expenses.list(first.id).value = Result.success(ExpenseList(listOf(row, foreign, row.copy(seasonId = b.id))))
        harvests.byCycle.value = HarvestList(listOf(harvest, harvest.copy(seasonId = b.id),
            harvest.copy(harvest = harvest.harvest.copy(cycleId = second.id))))
        val root = operations()
        val vm = HistoryViewModel(directory, categories, expenses, harvests, sales, SavedStateHandle())
        models += vm
        vm.load(first.id)
        vm.localize(labels)
        runCurrent()
        assertEquals(listOf(JournalRow.Cost(row), JournalRow.Collection(harvest)), vm.state.value.rows)
        vm.select(JournalMode.EXPENSES)
        vm.search("услуги")
        vm.edit()
        vm.change(ExpenseFilter(a.id, first.id))
        assertNull(vm.state.value.editing!!.cycle)
        vm.cancel()
        selected.value = b.id
        runCurrent()
        assertEquals(1, vm.state.value.rows.size)
        assertEquals(b, root.state.value.season)
        assertEquals("", root.state.value.query)
        assertEquals(JournalMode.ALL, root.state.value.mode)
        source.value = Result.success(null)
        runCurrent()
        assertEquals(R.string.missing, vm.state.value.message)
        assertNull(vm.state.value.expenses.data)
        assertEquals(0, expenses.list(first.id).subscriptionCount.value)
        source.value = Result.failure(IOException())
        runCurrent()
        assertTrue(vm.state.value.failed)
        source.value = Result.success(position)
        vm.retry()
        runCurrent()
        assertEquals(1, source.subscriptionCount.value)
        assertEquals(1, expenses.list(first.id).subscriptionCount.value)
        assertEquals("услуги", vm.state.value.query)
        assertEquals(1, vm.state.value.rows.size)
        vm.select(JournalMode.ALL)
        expenses.list(first.id).value = Result.failure(IOException())
        runCurrent()
        assertTrue(vm.state.value.failed)
        assertNull(vm.state.value.harvests.data)
        vm.select(JournalMode.HARVEST)
        assertFalse(vm.state.value.failed)
        assertEquals(BigInteger.ZERO, vm.state.value.harvests.data!!.totalGrams)
    }

    @Test fun categoryFailureOnlyBlocksExpensesAndRetryKeepsZeroAndSearch() = runTest(dispatcher) {
        var fail = true
        val directory = object : ExpenseCategoryRepository by categories {
            override fun observeCategories() = flow {
                if (fail) throw IOException()
                emit(listOf(category))
            }
        }
        val zero = row.copy(expense = item.copy(type = ExpenseType.SELLING, amountKopecks = 0))
        expenses.list(a.id).value = Result.success(ExpenseList(listOf(zero)))
        harvests.bySeason.value = HarvestList(listOf(harvest))
        val vm = JournalViewModel(seasons, store, cycles, directory, expenses, harvests, sales, SavedStateHandle())
        models += vm
        vm.localize(labels)
        runCurrent()
        assertEquals(2, vm.state.value.rows.size)
        vm.select(JournalMode.HARVEST)
        assertEquals(1, vm.state.value.rows.size)
        vm.search("реализационный")
        vm.select(JournalMode.EXPENSES)
        assertTrue(vm.state.value.failed)
        assertNull(vm.state.value.expenses.data)
        fail = false
        vm.retry()
        runCurrent()
        assertEquals(1, expenses.list(a.id).subscriptionCount.value)
        assertEquals("реализационный", vm.state.value.query)
        assertEquals(listOf(JournalRow.Cost(zero)), vm.state.value.rows)
        assertEquals(BigInteger.ZERO, vm.state.value.expenses.data!!.totals.totalKopecks)
    }

    @Test fun noticeSearchRequiresExactCommittedPayloadAndKindEvenForEqualIds() {
        val saved = OperationOutcome.Saved(a.id, ExpenseInput(item.id, first.id, category.id, item.type,
            item.amountKopecks, today, "Свежая запись"))
        val notice = com.example.agroledger.feature.navigation.SaveNotice(Any(), saved)
        val fresh = row.copy(expense = item.copy(comment = "Свежая запись"))
        assertNull(notice.searchReason("нет", labels, null))
        assertNull(notice.searchReason("нет", labels, JournalRow.Collection(harvest)))
        assertNull(notice.searchReason("нет", labels, JournalRow.Cost(row)))
        assertNull(notice.searchReason("нет", labels, JournalRow.Cost(fresh.copy(
            expense = fresh.expense.copy(amountKopecks = 0)))))
        assertNull(notice.searchReason("  свежАЯ  запись", labels, JournalRow.Cost(fresh)))
        assertEquals(R.string.journal_outside_search, notice.searchReason("нет", labels, JournalRow.Cost(fresh)))
        val collection = OperationOutcome.Saved(a.id, HarvestInput(item.id, first.id, Long.MAX_VALUE, today, "А"))
        val other = com.example.agroledger.feature.navigation.SaveNotice(Any(), collection)
        assertEquals(R.string.journal_outside_search, other.searchReason("нет", labels, JournalRow.Collection(harvest)))
        assertNull(other.searchReason("урожай", labels, JournalRow.Collection(harvest)))
    }
}
