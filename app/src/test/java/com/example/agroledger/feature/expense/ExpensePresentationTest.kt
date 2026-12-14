package com.example.agroledger.feature.expense

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.MoneyError
import java.io.IOException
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

    private fun journal() = JournalViewModel(seasons, store, cycles, categories, expenses, SavedStateHandle())
        .also { models += it }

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

    @Test fun transferReplacesOldStatusAndKeepsSourcePermissionOnlyForSameSnapshot() = runTest(dispatcher) {
        val vm = form(ExpenseMode.EDIT)
        assertEquals("1,23", vm.state.value.draft!!.amount)
        vm.comment("Ввод")
        expenses.record.value = row.copy(expense = item.copy(comment = "Изменение"))
        runCurrent()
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
}
