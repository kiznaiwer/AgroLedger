package com.example.agroledger.feature.analytics

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.feature.expense.ExpenseFake
import com.example.agroledger.feature.expense.JournalRow
import com.example.agroledger.feature.harvest.HarvestFake
import com.example.agroledger.feature.productioncycle.money
import com.example.agroledger.feature.productioncycle.recent
import com.example.agroledger.ui.formatting.formatArea
import com.example.agroledger.ui.formatting.formatMass
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.*
import java.util.UUID
import java.util.UUID.randomUUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class AnalyticsTest {
    private val clock = Clock.fixed(Instant.parse("2028-12-01T10:00:00Z"), ZoneOffset.UTC)
    private val t = clock.instant()
    private val start = LocalDate.now(clock).minusMonths(2)
    private val end = start.plusDays(2)
    private val first = Season(randomUUID(), "Весна", start.minusYears(1), start.minusDays(1),
        SeasonStatus.ARCHIVED, null, t, t)
    private val second = first.copy(id = randomUUID(), status = SeasonStatus.ACTIVE, endDate = null)
    private val crop = Crop(randomUUID(), "Картофель", t, t)
    private val other = crop.copy(id = randomUUID(), name = "Морковь")
    private val gala = Variety(randomUUID(), crop.id, "Гала", t, t)
    private val twin = gala.copy(id = randomUUID(), cropId = other.id)
    private fun position(s: Season, area: Long) = ProductionCycleDetails(
        ProductionCycle(randomUUID(), s.id, crop.id, gala.id, area, null, t, t),
        crop.name, gala.name, s.name, s.status)
    private val a = position(first, 1000)
    private val b = position(second, 1500)
    private val extra = position(second, 600).let { it.copy(cycle = it.cycle.copy(varietyId = null), varietyName = null) }
    private fun cost(p: ProductionCycleDetails, amount: Long, date: LocalDate = start,
                     type: ExpenseType = ExpenseType.PRODUCTION) = ExpenseDetails(
        Expense(randomUUID(), p.cycle.id, randomUUID(), type, amount, date, null, t, t),
        "Топливо", crop.id, crop.name, gala.id, gala.name, p.cycle.seasonId, p.seasonName, p.seasonStatus)
    private fun mass(p: ProductionCycleDetails, grams: Long, date: LocalDate = start) = HarvestDetails(
        Harvest(randomUUID(), p.cycle.id, grams, date, null, t, t),
        crop.id, crop.name, gala.id, gala.name, p.cycle.seasonId, p.seasonName, p.seasonStatus)

    private val inputs = listOf(
        SeasonRows(first.id, listOf(a), ExpenseList(listOf(cost(a, 1234), cost(a, 100, start.minusDays(1)))),
            HarvestList(listOf(mass(a, 350000), mass(a, 1000, end.plusDays(1))))),
        SeasonRows(second.id, listOf(b), ExpenseList(listOf(cost(b, 510, end, ExpenseType.SELLING))),
            HarvestList(listOf(mass(b, 150000, end)))),
    )
    private val period = Conditions(all = true, crop = crop.id, variety = gala.id, from = start, to = end)

    @Test fun archivedAndActiveExactControlSampleUsesDatesNotTimestampsOrSeasonBounds() {
        fun verify(c: Conditions, sum: String, grams: String, area: String, rows: List<SeasonRows> = inputs) {
            val f = aggregate(c, ReportMode.Finance, rows)!!
            val p = aggregate(c, ReportMode.Production, rows)!!
            assertEquals(sum, money(f.totals!!.totalKopecks))
            assertEquals(grams, formatMass(p.grams!!))
            assertEquals(area, formatArea(p.area))
            assertNull(f.grams)
            assertNull(p.totals)
        }
        verify(period, "17,44 BYN", "0,5 т", "0,25 га")
        verify(period.copy(from = null, to = null), "18,44 BYN", "0,501 т", "0,25 га")
        verify(period.copy(from = null), "18,44 BYN", "0,5 т", "0,25 га")
        verify(period.copy(to = null), "17,44 BYN", "0,501 т", "0,25 га")
        verify(period.copy(to = start), "12,34 BYN", "0,35 т", "0,25 га")
        verify(period.copy(all = false, season = second.id), "5,10 BYN", "0,15 т", "0,15 га")
        val more = listOf(inputs.first(), inputs.last().copy(positions = listOf(b, extra)))
        verify(period.copy(variety = null), "17,44 BYN", "0,5 т", "0,31 га", more)
        verify(period.copy(variety = null, ungraded = true), "0,00 BYN", "0 т", "0,06 га", more)
    }

    @Test fun sumsWidenBeforeAdditionAndZeroIsAnActualRecord() {
        val max = Long.MAX_VALUE
        val rows = inputs.map { r ->
            val p = r.positions.single().let { it.copy(cycle = it.cycle.copy(areaSquareMeters = max)) }
            r.copy(positions = listOf(p), costs = ExpenseList(listOf(cost(p, max))),
                harvests = HarvestList(listOf(mass(p, max))))
        }
        val twice = max.toBigInteger() * 2.toBigInteger()
        val f = aggregate(period, ReportMode.Finance, rows)!!
        assertEquals(twice, f.totals!!.productionKopecks)
        assertEquals(twice, f.area)
        assertEquals(twice, aggregate(period, ReportMode.Production, rows)!!.grams)
        val zero = listOf(inputs.first().copy(costs = ExpenseList(listOf(cost(a, 0)))))
        val result = aggregate(period, ReportMode.Finance, zero)!!
        assertFalse(result.empty || result.noMatches)
        assertEquals(0.toBigInteger(), result.totals!!.totalKopecks)
        assertTrue(aggregate(period.copy(from = end), ReportMode.Finance, zero)!!.noMatches)
        assertTrue(aggregate(period, ReportMode.Finance, emptyList())!!.empty)
    }

    @Test fun overviewTakesThreeAcrossKindsWithNanosAndSharedId() {
        val id = UUID(0, 1)
        val e = cost(a, 1)
        val h = mass(a, 1)
        val cost = e.copy(expense = e.expense.copy(id = id))
        val earlier = cost.copy(expense = cost.expense.copy(id = UUID(0, 2), createdAt = t.minusNanos(1)))
        val same = h.copy(harvest = h.harvest.copy(id = id))
        val newest = h.copy(harvest = h.harvest.copy(date = end, createdAt = t.minusSeconds(1)))
        assertEquals(listOf(JournalRow.Collection(newest), JournalRow.Cost(cost), JournalRow.Collection(same)),
            recent(ExpenseList(listOf(earlier, cost)), HarvestList(listOf(same, newest))))
        val last = cost.copy(expense = cost.expense.copy(id = UUID(0, 3)))
        assertEquals(listOf(JournalRow.Cost(cost), JournalRow.Cost(last), JournalRow.Cost(earlier)),
            recent(ExpenseList(listOf(last, earlier, cost)), HarvestList(emptyList())))
    }

    private val dispatcher = StandardTestDispatcher()
    private val models = mutableListOf<AnalyticsViewModel>()
    private val selected = MutableStateFlow<Result<UUID?>?>(null)
    private val seasons = MutableStateFlow(listOf(first, second))
    private val names = MutableStateFlow(listOf(crop, other))
    private val sorts = MutableStateFlow(listOf(gala, twin))
    private val costs = ExpenseFake()
    private val masses = MutableStateFlow<HarvestList?>(null)
    private val saved = SavedStateHandle()
    private val owner = Any()

    // All non-observation calls, in particular writes, are test failures.
    private inline fun <reified T> unused() = Proxy.newProxyInstance(T::class.java.classLoader,
        arrayOf(T::class.java)) { _, method, _ -> error(method.name) } as T

    private fun model() = AnalyticsViewModel(
        object : SeasonRepository by unused<SeasonRepository>() {
            override fun observeSeasons() = seasons
        },
        object : SelectedSeasonStore {
            override val selectedSeasonId = selected.filterNotNull().map { it.getOrThrow() }
            override suspend fun selectSeason(id: UUID) = error("write")
        },
        object : CropRepository by unused<CropRepository>() {
            override fun observeCrops() = names
        },
        object : VarietyRepository by unused<VarietyRepository>() {
            override fun observeVarieties(cropId: UUID) = sorts.map { list -> list.filter { it.cropId == cropId } }
        },
        object : ProductionCycleRepository by unused<ProductionCycleRepository>() {
            override fun observeDetails(seasonId: UUID) = flowOf(listOf(a, b, extra).filter { it.cycle.seasonId == seasonId })
        }, costs,
        object : HarvestRepository by HarvestFake() {
            override fun observeBySeason(seasonId: UUID) = masses.filterNotNull().map { list ->
                HarvestList(list.items.filter { it.seasonId == seasonId })
            }
        }, saved,
    ).also { models += it }

    private fun tick() = dispatcher.scheduler.runCurrent()
    @Before fun prepare() {
        Dispatchers.setMain(dispatcher)
        for (row in inputs) costs.list(row.id).value = Result.success(row.costs!!)
    }
    @After fun finish() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    private fun AnalyticsViewModel.commit(c: Conditions) {
        edit(c)
        tick()
        assertTrue(apply(draft.value!!))
        tick()
    }

    @Test fun lazyDelayedChoiceRetryR07AndRestorationNeverFollowGlobalChanges() {
        val vm = model()
        tick()
        assertEquals(0, selected.subscriptionCount.value)
        vm.enter(owner)
        tick()
        assertTrue(vm.state.value.catalog.loading)
        selected.value = Result.failure(IOException())
        tick()
        assertTrue(vm.state.value.catalog.failed)
        selected.value = Result.success(null)
        vm.load()
        tick()
        assertFalse(vm.state.value.applied.hasScope)
        selected.value = Result.success(first.id)
        tick()
        assertFalse(vm.state.value.applied.hasScope)
        assertEquals(0, selected.subscriptionCount.value)
        vm.commit(period)
        assertEquals(1744.toBigInteger(), vm.state.value.result.data!!.totals!!.totalKopecks)
        vm.load(ReportMode.Production)
        tick()
        assertTrue(vm.state.value.result.loading)
        assertEquals(0, costs.list(first.id).subscriptionCount.value)
        masses.value = HarvestList(inputs.flatMap { it.harvests!!.items })
        tick()
        vm.leave(owner)
        val next = model()
        next.enter(Any())
        tick()
        assertEquals(period, next.state.value.applied)
        assertEquals(ReportMode.Production, next.state.value.mode)
        assertEquals(500000.toBigInteger(), next.state.value.result.data!!.grams)
        assertEquals(2, masses.subscriptionCount.value)
    }

    @Test fun appliedScopeSurvivesRenamesLossAndReappearanceWithSameNamedVarieties() {
        val vm = model()
        vm.enter(owner)
        tick()
        selected.value = Result.success(first.id)
        tick()
        assertEquals(Conditions(season = first.id), vm.state.value.applied)
        selected.value = Result.success(second.id)
        tick()
        assertEquals(first.id, vm.state.value.applied.season)
        vm.commit(period)
        vm.edit(period.withCrop(other.id))
        tick()
        val old = vm.draft.value!!
        assertNull(old.value.variety)
        assertEquals(listOf(twin), old.varieties.data)
        vm.edit(old.value.copy(variety = gala.id))
        assertFalse(vm.apply(vm.draft.value!!))
        vm.edit(period.copy(from = end, to = start))
        tick()
        assertFalse(vm.apply(old))
        assertFalse(vm.apply(vm.draft.value!!))
        vm.cancel()
        assertEquals(period, vm.state.value.applied)
        sorts.value = listOf(gala.copy(name = "Новое"), twin)
        tick()
        assertEquals("Новое", vm.state.value.catalog.data!!.varieties.single().name)
        sorts.value = listOf(twin)
        tick()
        assertTrue(vm.state.value.missing)
        assertNull(vm.state.value.result.data)
        sorts.value = listOf(gala)
        seasons.value = listOf(second)
        tick()
        assertEquals(510.toBigInteger(), vm.state.value.result.data!!.totals!!.totalKopecks)
        seasons.value = listOf(first, second)
        tick()
        assertEquals(1744.toBigInteger(), vm.state.value.result.data!!.totals!!.totalKopecks)
        vm.commit(Conditions(season = first.id))
        seasons.value = listOf(second)
        tick()
        assertTrue(vm.state.value.missing)
        assertEquals(first.id, vm.state.value.applied.season)
    }

    @Test fun overlappingTransfersWithholdSumAndRetryCancelsFailedSources() {
        val vm = model()
        selected.value = Result.success(second.id)
        vm.enter(owner)
        tick()
        vm.commit(period)
        val e = inputs.first().costs!!.items.first()
        val updated = cost(b, 1500).let { it.copy(expense = it.expense.copy(id = e.expense.id)) }
        costs.list(second.id).value = Result.success(ExpenseList(listOf(updated)))
        tick()
        assertTrue(vm.state.value.conflict)
        assertNull(vm.state.value.result.data)
        costs.list(first.id).value = Result.success(ExpenseList(emptyList()))
        tick()
        assertEquals(1500.toBigInteger(), vm.state.value.result.data!!.totals!!.totalKopecks)
        costs.list(first.id).value = Result.failure(IOException())
        tick()
        assertTrue(vm.state.value.result.failed)
        assertNull(vm.state.value.result.data)
        assertEquals(0, costs.list(second.id).subscriptionCount.value)
        costs.list(first.id).value = Result.success(ExpenseList(emptyList()))
        vm.load()
        tick()
        assertEquals(1, costs.list(second.id).subscriptionCount.value)
        costs.list(second.id).value = Result.success(ExpenseList(emptyList()))
        tick()
        assertTrue(vm.state.value.result.data!!.empty)
        vm.leave(owner)
        tick()
        assertEquals(0, costs.list(first.id).subscriptionCount.value)
    }
}
