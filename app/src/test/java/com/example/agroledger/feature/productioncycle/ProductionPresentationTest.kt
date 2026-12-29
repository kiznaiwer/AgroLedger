package com.example.agroledger.feature.productioncycle

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import com.example.agroledger.feature.crop.*
import com.example.agroledger.feature.harvest.HarvestFake
import com.example.agroledger.feature.expense.*
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.UUID.randomUUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class ProductionPresentationTest {
    private val records = JournalSalesFake()
    private val balances = MutableStateFlow<Result<Map<UUID, java.math.BigInteger>>?>(null)
    private val requests = mutableListOf<Set<UUID>>()
    private val sales = object : SaleRepository by records {
        override fun observeStock(cycleIds: Set<UUID>): Flow<Map<UUID, java.math.BigInteger>> {
            requests += cycleIds
            return balances.filterNotNull().map { it.getOrThrow() }
        }
    }
    private val expenses = com.example.agroledger.feature.expense.ExpenseFake()
    private val dispatcher = StandardTestDispatcher()
    private val models = mutableListOf<ViewModel>()
    private val time = Instant.EPOCH
    private val first = Season(randomUUID(), "Весна", LocalDate.now(), null, SeasonStatus.ACTIVE, null, time, time)
    private val second = first.copy(id = randomUUID(), name = "Осень")
    private val seasons = MutableStateFlow(Result.success(listOf(first, second)))
    private val selected = MutableStateFlow(Result.success<UUID?>(null))
    private val crop = Crop(randomUUID(), "Лук", time, time)
    private val other = crop.copy(id = randomUUID(), name = "Овёс")
    private val variety = Variety(randomUUID(), crop.id, "А", time, time)
    private val row = ProductionCycle(randomUUID(), first.id, crop.id, variety.id, 1525, null, time, time)
    private val existing = MutableStateFlow(row)
    private val empty = CycleHarvestSnapshot(row.id, null, HarvestList(emptyList()))
    private val collected = empty.copy(harvests = HarvestList(listOf(HarvestDetails(
        Harvest(randomUUID(), row.id, 1000, LocalDate.now(), null, time, time),
        crop.id, crop.name, variety.id, variety.name, first.id, first.name, first.status,
    ))))
    private val snapshots = MutableStateFlow<Result<CycleHarvestSnapshot?>?>(Result.success(empty))
    private val harvests = object : HarvestRepository by HarvestFake() {
        override fun observeCycleSnapshot(cycleId: UUID): Flow<CycleHarvestSnapshot?> {
            check(cycleId == row.id)
            return snapshots.filterNotNull().map { it.getOrThrow() }
        }
    }
    private val writes = mutableListOf<Pair<ProductionCycle, Set<SeasonConfirmation>>>()
    private var answer: suspend () -> ProductionResult<ProductionCycle> = {
        ProductionResult.Success(writes.last().first)
    }
    private val rows = MutableStateFlow(Result.success(listOf(
        ProductionCycleDetails(row, crop.name, variety.name, first.name, first.status))))
    private val store = object : SelectedSeasonStore {
        override val selectedSeasonId = selected.map { it.getOrThrow() }
        override suspend fun selectSeason(id: UUID) = error("No automatic selection")
    }
    private val repository = object : SeasonRepository {
        override fun observeSeasons() = seasons.map { it.getOrThrow() }
        override fun observeSeasonById(id: UUID) = observeSeasons().map { list -> list.find { it.id == id } }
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
        override fun observeProductionCycles(seasonId: UUID) = observeDetails(seasonId).map { list -> list.map { it.cycle } }
        override fun observeProductionCycleById(id: UUID) = existing.map { it.takeIf { it.id == id } }
        override fun observeDetails(seasonId: UUID) = rows.map {
            it.getOrThrow().filter { item -> item.cycle.seasonId == seasonId }
        }
        override fun observeDetailsById(id: UUID) = rows.map { it.getOrThrow().find { item -> item.cycle.id == id } }
        override suspend fun create(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
                                    areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>): ProductionResult<ProductionCycle> {
            assertNotEquals(row.id, id)
            writes += ProductionCycle(id, seasonId, cropId, varietyId, areaSquareMeters, null, time, time) to confirmations
            return answer()
        }
        override suspend fun update(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
                                    areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>): ProductionResult<ProductionCycle> {
            assertEquals(row.id, id)
            writes += existing.value.copy(seasonId = seasonId, cropId = cropId, varietyId = varietyId,
                areaSquareMeters = areaSquareMeters) to confirmations
            return answer()
        }
    }
    private val names = MutableStateFlow(listOf(crop, other))
    private val sorts = MutableStateFlow(listOf(variety))
    private var reject = false
    private val crops = object : CropRepository {
        override fun observeCrops() = names
        override fun observeCropById(id: UUID) = names.map { list -> list.find { it.id == id } }
        override suspend fun create(id: UUID, name: String): ProductionResult<Crop> {
            if (reject) throw IOException()
            if (names.value.any { it.name == name }) return ProductionResult.Failure(ProductionFailure.DUPLICATE_NAME)
            val added = Crop(id, name, time, time)
            names.value += added
            return ProductionResult.Success(added)
        }
        override suspend fun update(id: UUID, name: String): ProductionResult<Crop> {
            val changed = names.value.single { it.id == id }.copy(name = name)
            names.value = names.value.map { if (it.id == id) changed else it }
            return ProductionResult.Success(changed)
        }
    }
    private val varieties = object : VarietyRepository {
        override fun observeVarieties(cropId: UUID) = sorts.map { list -> list.filter { it.cropId == cropId } }
        override fun observeVarietyById(id: UUID) = sorts.map { list -> list.find { it.id == id } }
        override suspend fun create(id: UUID, cropId: UUID, name: String): ProductionResult<Variety> {
            val added = Variety(id, cropId, name, time, time)
            sorts.value += added
            return ProductionResult.Success(added)
        }
        override suspend fun update(id: UUID, name: String): ProductionResult<Variety> {
            val renamed = sorts.value.single { it.id == id }.copy(name = name)
            sorts.value = sorts.value.map { if (it.id == id) renamed else it }
            return ProductionResult.Success(renamed)
        }
    }

    @Before fun init() = Dispatchers.setMain(dispatcher)
    @After fun reset() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    private fun form(handle: SavedStateHandle = SavedStateHandle(), edit: Boolean = false) =
        CycleFormViewModel(cycles, repository, crops, varieties, expenses, harvests, handle).also {
            models += it
            if (edit) it.start(Mode.EDIT, row.id) else it.start(Mode.CREATE, first.id)
            dispatcher.scheduler.runCurrent()
        }

    private val mass = HarvestFake()
    private val position = rows.value.getOrThrow().single()
    private val date = LocalDate.EPOCH
    private fun sale(grams: Long, price: Long = 500, target: ProductionCycleDetails = position,
                     id: UUID = randomUUID()) = SaleRecord(SaleVersion(
        Sale(id, target.cycle.id, grams, price, date, null, time, time), 1), target)

    private fun harvest(grams: Long, target: ProductionCycleDetails = position, id: UUID = randomUUID()) =
        collected.harvests.items.single().copy(harvest = Harvest(id, target.cycle.id, grams, date, null, time, time),
            seasonId = target.cycle.seasonId)

    private fun overview(): OverviewViewModel {
        selected.value = Result.success(first.id)
        return OverviewViewModel(repository, store, cycles, expenses, mass, sales).also { models += it }
    }

    @Test fun exactSeasonFiguresMatchJournalThroughLastDeletionAndOverflow() = runTest(dispatcher) {
        val vm = overview()
        val feed = records.season(first.id)
        fun check(h: List<Long>, sold: List<SaleRecord>, q: String, revenue: String) {
            mass.bySeason.value = HarvestList(h.map { harvest(it) })
            feed.send(*sold.toTypedArray())
            balances.value = Result.success(mapOf(row.id to q.toBigInteger()))
            dispatcher.scheduler.runCurrent()
            val s = vm.state.value
            assertEquals(q.toBigInteger(), s.balance.data)
            val totals = s.sales.data!!.totals
            assertEquals(revenue.toBigInteger(), totals.totalKopecks)
            assertEquals(s.harvests.data!!.totalGrams - s.balance.data!!, totals.totalGrams)
            val journal = JournalSource(season = first, positions = s.positions, expenses = s.expenses,
                harvests = s.harvests, sales = s.sales).render(JournalState(), null)
            assertEquals(totals, journal.sales.data!!.totals)
            assertEquals(s.harvests.data!!.totalGrams, journal.harvests.data!!.totalGrams)
        }
        check(emptyList(), emptyList(), "0", "0")
        check(listOf(100000), emptyList(), "100000", "0")
        check(listOf(100000), listOf(sale(60000)), "40000", "30000")
        check(listOf(100000), listOf(sale(100000)), "0", "50000")
        check(listOf(100000), emptyList(), "100000", "0")
        check(listOf(251), listOf(sale(125, 260), sale(125, 260)), "1", "64")
        check(listOf(1), listOf(sale(1, 1000)), "0", "1")
        check(List(2) { Long.MAX_VALUE }, List(2) { sale(Long.MAX_VALUE, 1000) }, "0", "18446744073709551614")
        assertEquals(listOf(setOf(row.id)), requests)
    }

    @Test fun stockFollowsExactPositionsAcrossTransfersAndSeasonSwitch() = runTest(dispatcher) {
        val to = position.copy(cycle = row.copy(id = randomUUID(), harvestCompletedOn = date))
        val archived = to.copy(cycle = row.copy(id = randomUUID(), seasonId = second.id),
            seasonStatus = SeasonStatus.ARCHIVED)
        seasons.value = Result.success(listOf(first, second.copy(status = SeasonStatus.ARCHIVED)))
        rows.value = Result.success(listOf(position, to, archived))
        val vm = overview()
        val feed = records.season(first.id)
        val original = sale(60)
        val id = original.entry.sale.id
        mass.bySeason.value = HarvestList(listOf(harvest(100), harvest(100, to)))
        feed.send(original)
        runCurrent()
        assertTrue(vm.state.value.balance.loading)
        fun stock(a: Int, b: Int) {
            balances.value = Result.success(mapOf(row.id to a.toBigInteger(), to.cycle.id to b.toBigInteger()))
            dispatcher.scheduler.runCurrent()
        }
        stock(40, 100)
        assertEquals(140.toBigInteger(), vm.state.value.balance.data)
        feed.send(sale(60, target = to, id = id))
        runCurrent()
        assertTrue(vm.state.value.balance.failed)
        assertNull(vm.state.value.balance.data)
        assertNotNull(vm.state.value.latest)
        stock(100, 40)
        assertEquals(140.toBigInteger(), vm.state.value.balance.data)
        feed.send(sale(60, 1000, to, id))
        runCurrent()
        assertEquals(60.toBigInteger(), vm.state.value.sales.data!!.totals.totalKopecks)
        feed.send(sale(70, 1000, to, id))
        mass.bySeason.value = HarvestList(listOf(harvest(120), harvest(100, to)))
        stock(120, 30)
        assertEquals(150.toBigInteger(), vm.state.value.balance.data)
        feed.send(original.copy(source = to))
        runCurrent()
        assertNull(vm.state.value.latest)
        assertTrue(vm.state.value.sales.failed)
        feed.send(sale(70, target = archived, id = id))
        runCurrent()
        assertNull(vm.state.value.sales.data)
        feed.send()
        rows.value = Result.success(listOf(position.copy(cropName = "Новое"), to, archived))
        seasons.value = Result.success(seasons.value.getOrThrow().map { it.copy(name = "Сезон") })
        stock(120, 100)
        assertEquals(220.toBigInteger(), vm.state.value.balance.data)
        assertEquals(listOf(setOf(row.id, to.cycle.id)), requests)
        rows.value = Result.success(listOf(position, archived))
        mass.bySeason.value = HarvestList(listOf(harvest(120)))
        runCurrent()
        assertNull(vm.state.value.balance.data)
        assertEquals(setOf(row.id), requests.last())
        records.season(second.id).send(sale(70, target = archived, id = id))
        selected.value = Result.success(second.id)
        mass.bySeason.value = HarvestList(listOf(harvest(100, archived)))
        balances.value = Result.success(mapOf(archived.cycle.id to 30.toBigInteger()))
        runCurrent()
        feed.send(original)
        vm.retryMetrics(first.id)
        runCurrent()
        assertEquals(0, feed.result.subscriptionCount.value)
        assertEquals(1, balances.subscriptionCount.value)
        assertEquals(3, requests.size)
        assertEquals(30.toBigInteger(), vm.state.value.balance.data)
        assertEquals(70.toBigInteger(), vm.state.value.sales.data!!.totals.totalGrams)
    }

    @Test fun mixedRecentRequiresAllListsButSurvivesStockFailure() = runTest(dispatcher) {
        val id = randomUUID()
        val cost = Expense(id, row.id, randomUUID(), ExpenseType.PRODUCTION, 100, date, null, time, time)
        val details = ExpenseDetails(cost, "Услуги", crop.id, crop.name, variety.id, variety.name,
            first.id, first.name, first.status)
        expenses.list(first.id).value = Result.success(ExpenseList(listOf(details)))
        val collected = harvest(1000, id = id)
        mass.bySeason.value = HarvestList(listOf(collected))
        val feed = records.season(first.id)
        feed.result.value = null
        val vm = overview()
        runCurrent()
        assertTrue(vm.state.value.sales.loading)
        assertNull(vm.state.value.latest)
        feed.result.value = Result.failure(IOException())
        runCurrent()
        assertTrue(vm.state.value.sales.failed)
        assertNull(vm.state.value.latest)
        val sold = sale(125, id = id)
        val last = sale(100)
        val older = last.copy(entry = last.entry.copy(sale = last.entry.sale.copy(date = date.minusDays(1))))
        feed.send(older, sold)
        vm.retryMetrics(first.id)
        runCurrent()
        val expected = listOf(JournalRow.Cost(details), JournalRow.Collection(collected), JournalRow.Sold(sold))
        assertEquals(expected, vm.state.value.latest)
        assertEquals(listOf("expense:$id", "harvest:$id", "sale:$id"), expected.map { it.key })
        balances.value = Result.success(emptyMap())
        runCurrent()
        assertTrue(vm.state.value.balance.failed)
        balances.value = Result.failure(IOException())
        runCurrent()
        assertEquals(expected, vm.state.value.latest)
        assertEquals(0, balances.subscriptionCount.value)
        balances.value = Result.success(mapOf(row.id to 775.toBigInteger()))
        vm.retryMetrics(second.id)
        runCurrent()
        assertEquals(1, requests.size)
        vm.retryMetrics(first.id)
        runCurrent()
        assertEquals(775.toBigInteger(), vm.state.value.balance.data)
        assertEquals(2, requests.size)
        assertEquals(1, feed.result.subscriptionCount.value)
        val edited = last.copy(entry = last.entry.copy(sale = last.entry.sale.copy(date = date.plusDays(1))))
        feed.send(sold, edited)
        runCurrent()
        assertEquals(listOf(JournalRow.Sold(edited)) + expected.take(2), vm.state.value.latest)
        feed.send(sold)
        runCurrent()
        assertEquals(expected, vm.state.value.latest)
    }

    @Test fun overviewNeverSelectsOrMixesSeasons() = runTest(dispatcher) {
        seasons.value = Result.success(emptyList())
        val vm = OverviewViewModel(repository, store, cycles, expenses, harvests, sales)
        models += vm
        runCurrent()
        assertTrue(vm.state.value.seasons.data!!.isEmpty())
        seasons.value = Result.success(listOf(first, second))
        runCurrent()
        assertNull(vm.state.value.selection.data)
        selected.value = Result.success(randomUUID())
        runCurrent()
        assertNull(vm.state.value.season)
        assertNotNull(vm.state.value.selection.data)
        selected.value = Result.success(first.id)
        runCurrent()
        assertEquals(row, vm.state.value.positions.data!!.single().cycle)
        val item = rows.value.getOrThrow().first()
        rows.value = Result.success(List(2) { item.copy(cycle = row.copy(id = randomUUID(), areaSquareMeters = Long.MAX_VALUE)) })
        runCurrent()
        assertEquals("18446744073709551614", vm.state.value.total.toString())
        selected.value = Result.success(second.id)
        runCurrent()
        assertEquals(second, vm.state.value.season)
        assertTrue(vm.state.value.positions.data!!.isEmpty())
        assertEquals(1, rows.subscriptionCount.value)
    }

    @Test fun retryEachSourceWithoutDuplicateCollectors() = runTest(dispatcher) {
        val vm = OverviewViewModel(repository, store, cycles, expenses, harvests, sales)
        models += vm
        selected.value = Result.failure(IOException())
        runCurrent()
        assertTrue(vm.state.value.selection.failed)
        selected.value = Result.success(first.id)
        seasons.value = Result.failure(IOException())
        vm.retry()
        runCurrent()
        assertTrue(vm.state.value.seasons.failed)
        seasons.value = Result.success(listOf(first))
        rows.value = Result.failure(IOException())
        vm.retry()
        runCurrent()
        assertTrue(vm.state.value.positions.failed)
        rows.value = Result.success(emptyList())
        vm.retry()
        runCurrent()
        assertEquals(emptyList<ProductionCycleDetails>(), vm.state.value.positions.data)
        assertEquals(1, selected.subscriptionCount.value)
        assertEquals(1, seasons.subscriptionCount.value)
    }

    @Test fun unitsValidationAndFixedSeason() = runTest(dispatcher) {
        val vm = form()
        vm.crop(crop.id)
        vm.season(second.id)
        selected.value = Result.success(second.id)
        for ((input, error) in listOf("" to AreaError.EMPTY, "-1" to AreaError.NEGATIVE,
            "1," to AreaError.FORMAT, "1.001" to AreaError.PRECISION, "9".repeat(25) to AreaError.OVERFLOW)) {
            vm.area(input)
            vm.save()
            assertEquals(error, vm.state.value.areaError)
        }
        vm.unit(AreaUnit.HECTARE)
        assertEquals(AreaUnit.ARE, vm.state.value.draft!!.unit)
        vm.area("15,25")
        vm.unit(AreaUnit.SQUARE_METER)
        assertEquals("1525", vm.state.value.draft!!.area)
        vm.unit(AreaUnit.HECTARE)
        assertEquals("0.1525", vm.state.value.draft!!.area)
        vm.save()
        vm.save()
        runCurrent()
        assertEquals(1525L, writes.single().first.areaSquareMeters)
        assertEquals(first.id, writes.single().first.seasonId)
        assertTrue(vm.state.value.finished)
    }

    @Test fun editSurvivesEmissionsAndResetsVariety() = runTest(dispatcher) {
        val vm = form(edit = true)
        vm.area("0")
        existing.value = row.copy(areaSquareMeters = 35)
        runCurrent()
        assertEquals("0", vm.state.value.draft!!.area)
        vm.crop(other.id)
        assertNull(vm.state.value.draft!!.variety)
        assertNull(vm.state.value.varieties.data)
        vm.crop(crop.id)
        runCurrent()
        assertNull(vm.state.value.draft!!.variety)
        vm.save()
        runCurrent()
        assertEquals(row.id, writes.single().first.id)
        assertEquals(0L, writes.single().first.areaSquareMeters)
    }

    @Test fun lockedHarvestOnlyAllowsArea() = runTest(dispatcher) {
        existing.value = row.copy(harvestCompletedOn = LocalDate.now())
        val vm = form(edit = true)
        vm.season(second.id)
        vm.crop(other.id)
        vm.variety(null)
        vm.area("0,01")
        vm.save()
        runCurrent()
        assertEquals(existing.value.copy(areaSquareMeters = 100), writes.single().first)
    }

    @Test fun failedCreateRestoresIdAndCancellationUnlocks() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(handle)
        vm.crop(crop.id)
        vm.area("2,1")
        answer = { throw IOException() }
        vm.save()
        runCurrent()
        assertNotNull(vm.state.value.error)
        val restored = form(handle)
        assertEquals(vm.state.value.draft, restored.state.value.draft)
        assertEquals(1, writes.size)
        answer = { throw CancellationException() }
        restored.save()
        runCurrent()
        assertFalse(restored.state.value.writing)
        assertEquals(writes.first(), writes.last())
        restored.leave()
        assertTrue(restored.state.value.discard)
        restored.leave(true)
        assertFalse(handle.contains("cycle"))
    }

    @Test fun movingBetweenClosedSeasonsRechecksStatus() = runTest(dispatcher) {
        val vm = form(edit = true)
        val source = SeasonConfirmation(first.id, SeasonStatus.COMPLETED)
        val target = SeasonConfirmation(second.id, SeasonStatus.COMPLETED)
        val archived = target.copy(status = SeasonStatus.ARCHIVED)
        vm.season(second.id)
        answer = { ProductionResult.ConfirmationRequired(setOf(source, target)) }
        vm.save()
        runCurrent()
        answer = { ProductionResult.ConfirmationRequired(setOf(archived)) }
        vm.save(true)
        runCurrent()
        assertEquals(setOf(source, target), writes.last().second)
        assertEquals(setOf(archived), vm.state.value.pending!!.missing)
        answer = { ProductionResult.Success(writes.last().first) }
        vm.save(true)
        runCurrent()
        assertEquals(setOf(source, archived), writes.last().second)
        assertEquals(1, writes.map { it.first }.distinct().size)
        assertTrue(vm.state.value.finished)
    }

    @Test fun cancellationChangesAndRestorationInvalidatePermission() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(handle)
        vm.crop(crop.id)
        vm.area("0")
        answer = { ProductionResult.ConfirmationRequired(setOf(SeasonConfirmation(first.id, SeasonStatus.ARCHIVED))) }
        vm.save()
        runCurrent()
        vm.cancelConfirmation()
        vm.save(true)
        runCurrent()
        assertEquals(1, writes.size)
        vm.save()
        runCurrent()
        vm.area("1")
        assertNull(vm.state.value.pending)
        vm.save()
        runCurrent()
        val restored = form(handle)
        assertNull(restored.state.value.pending)
        assertEquals(3, writes.size)
        assertTrue(writes.all { it.second.isEmpty() })
        assertNull(form(handle, edit = true).state.value.draft?.takeIf { it.mode == Mode.CREATE })
    }

    @Test fun inlineCatalogUsesCreatedIdsAndKeepsNamesOnCancel() = runTest(dispatcher) {
        val vm = form()
        vm.addName(null)
        vm.editor.change("  Мята   полевая ")
        vm.editor.save()
        runCurrent()
        val added = names.value.last()
        assertEquals("Мята полевая", added.name)
        assertEquals(added.id, vm.state.value.draft!!.crop)
        vm.addName(added.id)
        vm.editor.change("Б")
        vm.editor.save()
        runCurrent()
        assertEquals(sorts.value.last().id, vm.state.value.draft!!.variety)
        vm.leave(true)
        assertEquals(added.id, sorts.value.last().cropId)
        assertTrue(writes.isEmpty())
    }

    @Test fun successfulSaveRestoredBeforePopFinishesWithoutNewDraftOrWrite() = runTest(dispatcher) {
        for (edit in listOf(false, true)) {
            val handle = SavedStateHandle()
            val vm = form(handle, edit)
            vm.crop(crop.id)
            vm.area(if (edit) "0,025" else "2,5")
            val before = writes.size
            vm.save()
            runCurrent()
            assertTrue(vm.state.value.finished)
            assertEquals(250L, writes.last().first.areaSquareMeters)
            assertFalse(handle.contains("cycle"))
            assertEquals(before + 1, writes.size)

            val snapshot = handle.keys().associateWith { handle.get<Any?>(it) }
            val restored = form(SavedStateHandle(snapshot), edit)
            assertTrue(restored.state.value.finished)
            assertNull(restored.state.value.draft)
            restored.retry()
            restored.save()
            runCurrent()
            assertEquals(before + 1, writes.size)
            assertFalse(form(SavedStateHandle(snapshot), !edit).state.value.finished)
        }
    }

    @Test fun renameVarietyPreservesIdentityAndParentAndRefreshesCatalog() = runTest(dispatcher) {
        val vm = CatalogViewModel(crops, varieties, SavedStateHandle())
        models += vm
        vm.load(crop.id)
        runCurrent()
        val (id, name) = vm.state.value.data!!.rows.single()
        vm.editor.open(NameDraft(crop.id, id, editing = true, name = name))
        vm.editor.change("  Белыи\u0306   ранний  ")
        vm.editor.save()
        runCurrent()

        assertEquals(variety.copy(name = "Белый ранний"), sorts.value.single())
        assertEquals(crop.id, vm.state.value.data!!.parent!!.id)
        assertEquals(listOf(variety.id to "Белый ранний"), vm.state.value.data!!.rows)
        assertNull(vm.editor.state.value.draft)
        assertFalse(vm.editor.state.value.writing)
        assertNull(vm.editor.state.value.error)
    }

    @Test fun directoryErrorsRestorationAndRename() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        fun editor() = CatalogViewModel(crops, varieties, handle).also {
            models += it
            it.load(null)
        }.editor
        val e = editor()
        e.open(NameDraft(null))
        e.save()
        assertEquals(R.string.blank_name, e.state.value.error)
        e.change(crop.name)
        e.save()
        runCurrent()
        assertEquals(R.string.duplicate_name, e.state.value.error)
        e.change("Рис")
        reject = true
        e.save()
        runCurrent()
        val restored = editor()
        assertEquals(e.state.value.draft, restored.state.value.draft)
        val id = restored.state.value.draft!!.id
        reject = false
        restored.save()
        runCurrent()
        restored.open(NameDraft(null, id, true, "Рис"))
        restored.change("Рис новый")
        restored.save()
        runCurrent()
        assertEquals("Рис новый", names.value.single { it.id == id }.name)
        assertNull(restored.state.value.draft)
    }

    @Test fun harvestLockCancelsPendingAndRestoresLinksWithoutLosingArea() = runTest(dispatcher) {
        val vm = form(edit = true)
        vm.crop(other.id)
        vm.season(second.id)
        vm.area("0,021")
        answer = { ProductionResult.ConfirmationRequired(setOf(SeasonConfirmation(second.id, SeasonStatus.ARCHIVED))) }
        vm.save()
        runCurrent()
        assertNotNull(vm.state.value.pending)

        snapshots.value = Result.success(collected)
        runCurrent()
        assertNull(vm.state.value.pending)
        assertTrue(vm.state.value.restoreRequired)
        vm.save(true)
        vm.save()
        runCurrent()
        assertEquals(1, writes.size)
        vm.restoreLinks()
        vm.season(second.id)
        vm.crop(other.id)
        vm.variety(null)
        assertFalse(vm.state.value.restoreRequired)
        assertEquals("0,021", vm.state.value.draft!!.area)
        answer = { ProductionResult.Success(writes.last().first) }
        vm.save()
        runCurrent()
        assertEquals(row.copy(areaSquareMeters = 210), writes.last().first)
        assertTrue(writes.last().second.isEmpty())
        assertTrue(vm.state.value.finished)
    }

    @Test fun lastHarvestUnlocksLinksOnlyAfterAllReasonsDisappear() = runTest(dispatcher) {
        val vm = form(edit = true)
        snapshots.value = Result.success(collected)
        runCurrent()
        assertTrue(vm.state.value.locked)
        snapshots.value = Result.success(empty)
        runCurrent()
        assertFalse(vm.state.value.locked)
        val completed = empty.copy(harvestCompletedOn = LocalDate.now())
        snapshots.value = Result.success(completed)
        runCurrent()
        assertTrue(vm.state.value.locked)
        snapshots.value = Result.success(collected)
        runCurrent()
        assertTrue(vm.state.value.locked)

        val item = Expense(randomUUID(), row.id, randomUUID(), ExpenseType.PRODUCTION, 0,
            LocalDate.now(), null, time, time)
        val data = expenses.list(row.id)
        data.value = Result.success(ExpenseList(listOf(ExpenseDetails(item, "Тест", crop.id, crop.name,
            variety.id, variety.name, first.id, first.name, first.status))))
        runCurrent()
        snapshots.value = Result.success(empty)
        runCurrent()
        assertTrue(vm.state.value.locked)
        data.value = Result.success(ExpenseList(emptyList()))
        runCurrent()
        assertFalse(vm.state.value.locked)
        vm.crop(other.id)
        assertEquals(other.id, vm.state.value.draft!!.crop)
    }

    @Test fun unknownAndFailedHarvestReadsBlockLinksUntilRetry() = runTest(dispatcher) {
        snapshots.value = null
        val vm = form(edit = true)
        assertTrue(vm.state.value.harvest.loading)
        vm.crop(other.id)
        assertEquals(crop.id, vm.state.value.draft!!.crop)
        snapshots.value = Result.failure(IOException())
        runCurrent()
        assertTrue(vm.state.value.harvest.failed)
        vm.variety(null)
        vm.area("0,21")
        assertEquals(variety.id, vm.state.value.draft!!.variety)
        snapshots.value = Result.success(empty)
        vm.retry()
        assertTrue(vm.state.value.locked)
        runCurrent()
        assertFalse(vm.state.value.locked)
        assertEquals("0,21", vm.state.value.draft!!.area)
        assertEquals(1, snapshots.subscriptionCount.value)
    }

    @Test fun completionDuringSaveInvalidatesLateLinkConfirmation() = runTest(dispatcher) {
        val vm = form(edit = true)
        val response = CompletableDeferred<ProductionResult<ProductionCycle>>()
        answer = { response.await() }
        vm.season(second.id)
        vm.save()
        runCurrent()
        existing.value = row.copy(harvestCompletedOn = LocalDate.now())
        runCurrent()
        response.complete(ProductionResult.ConfirmationRequired(setOf(SeasonConfirmation(first.id, SeasonStatus.ARCHIVED))))
        runCurrent()
        assertTrue(vm.state.value.restoreRequired)
        assertNull(vm.state.value.pending)
        assertFalse(vm.state.value.writing)
    }

    @Test fun expenseLockIsReactiveAndRestoringLinksPreservesArea() = runTest(dispatcher) {
        val vm = form(edit = true)
        vm.crop(other.id)
        vm.area("0,12")
        val item = Expense(randomUUID(), row.id, randomUUID(), ExpenseType.PRODUCTION, 0,
            LocalDate.now(), null, time, time)
        val data = expenses.list(row.id)
        data.value = Result.success(ExpenseList(listOf(ExpenseDetails(item, "Тест", crop.id, crop.name,
            variety.id, variety.name, first.id, first.name, first.status))))
        runCurrent()
        assertTrue(vm.state.value.restoreRequired)
        vm.save()
        runCurrent()
        assertTrue(writes.isEmpty())
        assertEquals(other.id, vm.state.value.draft!!.crop)
        vm.restoreLinks()
        vm.season(second.id)
        vm.variety(null)
        assertEquals("0,12", vm.state.value.draft!!.area)
        assertEquals(variety.id, vm.state.value.draft!!.variety)
        assertEquals(first.id, vm.state.value.draft!!.season)
        data.value = Result.failure(IOException())
        runCurrent()
        assertTrue(vm.state.value.hasExpenses.failed)
        assertTrue(vm.state.value.locked)
        data.value = Result.success(ExpenseList(emptyList()))
        vm.retry()
        runCurrent()
        assertFalse(vm.state.value.locked)
        vm.crop(other.id)
        assertEquals(other.id, vm.state.value.draft!!.crop)
    }

    @Test fun cultureSearchAndIndependentExactTotals() {
        val detail = rows.value.getOrThrow().single()
        assertTrue(detail.matchesCulture("  ЛУ "))
        assertTrue(detail.matchesCulture("а"))
        assertTrue(detail.matchesCulture(""))
        assertFalse(detail.copy(varietyName = null).matchesCulture("а"))
        assertFalse(detail.matchesCulture("1525"))
        val h = collected.harvests.items.single()
        val secondId = randomUUID()
        val grams = HarvestList(listOf(row.id, secondId, row.id).map { id ->
            h.copy(harvest = h.harvest.copy(id = randomUUID(), cycleId = id,
                weightGrams = if (id == secondId) 1 else Long.MAX_VALUE))
        }).gramsByCycle()
        assertEquals("18446744073709551614", grams[row.id].toString())
        assertEquals("1", grams[secondId].toString())
        val costs = ExpenseList(listOf(row.id, secondId, row.id).mapIndexed { i, id ->
            ExpenseDetails(Expense(randomUUID(), id, randomUUID(), if (i == 0) ExpenseType.SELLING
                else ExpenseType.PRODUCTION, if (i == 1) 0 else Long.MAX_VALUE, LocalDate.now(), null, time, time),
                "Тест", crop.id, crop.name, variety.id, variety.name, first.id, first.name, first.status)
        }).costsByCycle()
        assertEquals(grams[row.id], costs[row.id])
        assertEquals("0", costs[secondId].toString())
        assertEquals("184\u00a0467\u00a0440\u00a0737\u00a0095\u00a0516,14 BYN", money(costs.getValue(row.id)))
    }

    @Test fun metricsRetryAndSwitchCancelOldCollectors() = runTest(dispatcher) {
        val old = MutableStateFlow<Result<HarvestList>?>(null)
        val next = MutableStateFlow<Result<HarvestList>?>(null)
        val source = object : HarvestRepository by harvests {
            override fun observeBySeason(seasonId: UUID) =
                (if (seasonId == first.id) old else next).filterNotNull().map { it.getOrThrow() }
        }
        selected.value = Result.success(first.id)
        val costs = expenses.list(first.id)
        costs.value = Result.failure(IOException())
        val vm = OverviewViewModel(repository, store, cycles, expenses, source, sales)
        models += vm
        runCurrent()
        assertTrue(vm.state.value.grams.loading)
        assertTrue(vm.state.value.costs.failed)
        assertNull(vm.state.value.costs.amount(row.id))
        assertEquals(row, vm.state.value.positions.data!!.single().cycle)
        costs.value = Result.success(ExpenseList(emptyList()))
        vm.retryMetrics(first.id)
        runCurrent()
        old.value = Result.failure(IOException())
        runCurrent()
        assertTrue(vm.state.value.grams.failed)
        assertEquals("0", vm.state.value.costs.amount(row.id).toString())
        old.value = Result.success(collected.harvests)
        vm.retryMetrics(first.id)
        runCurrent()
        assertEquals("1000", vm.state.value.grams.amount(row.id).toString())
        assertEquals(1, old.subscriptionCount.value)
        assertEquals(1, costs.subscriptionCount.value)
        costs.value = Result.failure(IOException())
        runCurrent()
        selected.value = Result.success(second.id)
        runCurrent()
        vm.retryMetrics(first.id)
        old.value = Result.success(empty.harvests)
        runCurrent()
        assertTrue(vm.state.value.grams.loading)
        assertNull(vm.state.value.grams.amount(row.id))
        assertEquals(0, old.subscriptionCount.value)
        assertEquals(0, costs.subscriptionCount.value)
        assertEquals(1, next.subscriptionCount.value)
        assertEquals(1, expenses.list(second.id).subscriptionCount.value)
        assertEquals(1, rows.subscriptionCount.value)
    }

    @Test fun duplicateRequiresExactFreshTargetAndOneUseConsent() = runTest(dispatcher) {
        answer = { ProductionResult.Failure(ProductionFailure.DUPLICATE_CYCLE) }
        val vm = form()
        vm.crop(crop.id)
        vm.variety(variety.id)
        vm.area("1")
        val item = rows.value.getOrThrow().single()
        vm.save()
        runCurrent()
        val offer = vm.state.value.duplicate!!
        assertEquals(row.id, offer.target)
        vm.duplicateAction(offer)
        val old = vm.state.value.duplicate!!
        vm.duplicateAction(old, cancel = true)
        vm.duplicateAction(old)
        assertEquals("1", vm.state.value.draft!!.area)
        vm.duplicateAction(vm.state.value.duplicate!!)
        rows.value = Result.success(listOf(item.copy(cycle = row.copy(id = randomUUID()))))
        vm.duplicateAction(vm.state.value.duplicate!!)
        runCurrent()
        assertFalse(vm.state.value.finished)
        assertNull(vm.state.value.duplicate!!.target)
        rows.value = Result.failure(IOException())
        vm.duplicateAction(vm.state.value.duplicate!!)
        runCurrent()
        assertNull(vm.state.value.duplicate!!.target)
        rows.value = Result.success(emptyList())
        vm.duplicateAction(vm.state.value.duplicate!!)
        runCurrent()
        assertNull(vm.state.value.duplicate!!.target)
        rows.value = Result.success(listOf(item))
        vm.duplicateAction(vm.state.value.duplicate!!)
        runCurrent()
        vm.duplicateAction(vm.state.value.duplicate!!)
        vm.duplicateAction(vm.state.value.duplicate!!)
        runCurrent()
        assertEquals(row.id, vm.state.value.opening)
        assertTrue(vm.state.value.finished)
        assertEquals(1, writes.size)
    }

    @Test fun editDuplicateWithoutVarietyExcludesSelfAndExpiresAfterChange() = runTest(dispatcher) {
        val item = rows.value.getOrThrow().single()
        val target = row.copy(id = randomUUID(), varietyId = null)
        rows.value = Result.success(listOf(item.copy(cycle = target.copy(id = row.id)),
            item.copy(cycle = target.copy(seasonId = second.id)), item.copy(cycle = target)))
        answer = { ProductionResult.Failure(ProductionFailure.DUPLICATE_CYCLE) }
        val vm = form(edit = true)
        assertEquals(AreaUnit.HECTARE, vm.state.value.draft!!.unit)
        assertEquals("0.1525", vm.state.value.draft!!.area)
        vm.variety(null)
        vm.save()
        runCurrent()
        val offer = vm.state.value.duplicate!!
        assertEquals(target.id, offer.target)
        vm.area("0")
        vm.duplicateAction(offer)
        assertNull(vm.state.value.duplicate)
        assertFalse(vm.state.value.finished)
        assertEquals(1, writes.size)
    }

    @Test fun oversizedAreaStaysEditableAndResumesSavingSameIdWhenShortened() {
        val handle = SavedStateHandle()
        val vm = form(handle)
        val id = vm.state.value.draft!!.id
        vm.area("1".repeat(32768))
        assertEquals(id, handle.get<Draft>("cycle")!!.id)
        vm.area("1".repeat(32769))
        assertNull(handle.get<Draft>("cycle"))
        assertEquals(32769, vm.state.value.draft!!.area.length)
        vm.leave()
        assertTrue(vm.state.value.discard)
        vm.keep()
        vm.area("1")
        assertEquals(id, handle.get<Draft>("cycle")!!.id)
    }
}
