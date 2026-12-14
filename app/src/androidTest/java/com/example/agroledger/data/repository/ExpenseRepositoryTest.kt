package com.example.agroledger.data.repository

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.domain.model.ExpenseType.*
import com.example.agroledger.domain.model.SeasonStatus.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.repository.ExpenseFailure.*
import com.example.agroledger.domain.repository.ExpenseResult.*
import com.example.agroledger.domain.validation.ExpenseFieldError.*
import java.math.BigInteger
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.UUID.randomUUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpenseRepositoryTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, AgroLedgerDatabase::class.java,
    ).build()
    private val seasons = SeasonRepositoryImpl(db)
    private val crops = CropRepositoryImpl(db)
    private val varieties = VarietyRepositoryImpl(db)
    private val cycles = ProductionCycleRepositoryImpl(db)
    private val categories = ExpenseCategoryRepositoryImpl(db)
    private val instant = Instant.parse("2026-01-01T21:00:00Z")
    private val zone = ZoneOffset.ofHours(3)
    private var clock = Clock.fixed(instant, zone)
    private val expenses = ExpenseRepositoryImpl(db) { clock }
    private val today = LocalDate.of(2026, 1, 2)
    private val season = randomUUID()
    private val other = randomUUID()
    private val crop = randomUUID()
    private val variety = randomUUID()
    private val cycle = randomUUID()
    private val target = randomUUID()
    private val category = randomUUID()
    private val id = randomUUID()
    private val input = ExpenseInput(id, cycle, category, PRODUCTION, 6000, today)

    @Before
    fun setup() = runBlocking {
        for (key in listOf(season, other)) {
            val result = seasons.create(key, "Сезон", today.minusMonths(5), today.minusMonths(1), null)
            assertTrue(result is SeasonMutationResult.Success)
        }
        assertTrue(crops.create(crop, "Лук") is ProductionResult.Success)
        assertTrue(varieties.create(variety, crop, "А") is ProductionResult.Success)
        assertTrue(cycles.create(cycle, season, crop, variety, 10) is ProductionResult.Success)
        assertTrue(cycles.create(target, other, crop, null, 20) is ProductionResult.Success)
        assertTrue(categories.create(category, "Топливо") is CategoryResult.Success)
    }

    @After
    fun close() = db.close()

    private fun <T> ExpenseResult<T>.value() = (this as Success<T>).value

    @Test
    fun crudReactsToRenamesMovesStatusAndDeletion() = runBlocking {
        withTimeout(15000) {
            val list = expenses.observeBySeason(season).distinctUntilChanged().produceIn(this)
            val detail = expenses.observeDetailsById(id).distinctUntilChanged().produceIn(this)
            try {
                assertTrue(list.receive().items.isEmpty())
                assertNull(detail.receive())
                val created = expenses.create(input.copy(comment = " \n\t ")).value()
                assertNull(created.comment)
                val first = list.receive()
                assertEquals(first.items.single(), detail.receive())
                assertEquals(created, first.items.single().expense)
                assertEquals(BigInteger.valueOf(6000), first.totals.productionKopecks)
                assertEquals(first, expenses.observeByCycle(cycle).first())
                assertTrue(expenses.observeBySeason(other).first().items.isEmpty())
                categories.update(category, "Дизель")
                assertEquals("Дизель", detail.receive()!!.categoryName)
                assertEquals("Дизель", list.receive().items.single().categoryName)
                crops.update(crop, "Лук зелёный")
                assertEquals("Лук зелёный", detail.receive()!!.cropName)
                varieties.update(variety, "Б")
                assertEquals("Б", detail.receive()!!.varietyName)
                seasons.update(season, "Весна", today.minusMonths(5), null, null)
                assertEquals("Весна", detail.receive()!!.seasonName)
                clock = Clock.fixed(instant.plusSeconds(5), zone)
                val comment = "  Ввод\n" + "я".repeat(40000) + " "
                val moved = expenses.update(input.copy(
                    cycleId = target, type = SELLING, amountKopecks = 4000,
                    date = today.minusYears(1), comment = comment,
                )).value()
                assertEquals(created.createdAt, moved.createdAt)
                assertEquals(instant.plusSeconds(5), moved.updatedAt)
                assertEquals(comment, expenses.observeById(id).first()!!.comment)
                val latest = detail.receive()!!
                assertEquals(moved, latest.expense)
                assertEquals(other, latest.seasonId)
                assertNull(latest.varietyName)
                assertNull(latest.varietyId)
                assertTrue(expenses.observeBySeason(season).first().items.isEmpty())
                assertTrue(expenses.observeByCycle(cycle).first().items.isEmpty())
                val destination = expenses.observeBySeason(other).first()
                assertEquals(latest, destination.items.single())
                assertEquals(BigInteger.valueOf(4000), destination.totals.sellingKopecks)
                seasons.complete(other)
                assertEquals(COMPLETED, detail.receive()!!.seasonStatus)
                expenses.delete(id, setOf(SeasonConfirmation(other, COMPLETED))).value()
                assertNull(detail.receive())
                assertNull(expenses.observeById(id).first())
                assertEquals(BigInteger.ZERO, expenses.observeByCycle(target).first().totals.totalKopecks)
                assertEquals(Failure(NOT_FOUND), expenses.delete(id))
            } finally {
                list.cancel()
                detail.cancel()
            }
        }
    }

    @Test
    fun exactTotalsAndStableOrderIncludingFractionalInstants() = runBlocking {
        val max = input.copy(amountKopecks = Long.MAX_VALUE)
        val a = UUID(0, 1)
        val b = UUID(0, 2)
        expenses.create(max).value()
        clock = Clock.fixed(instant.plusNanos(1), zone)
        expenses.create(max.copy(id = b)).value()
        expenses.create(input.copy(id = a, type = SELLING)).value()
        val earlier = randomUUID()
        expenses.create(input.copy(id = earlier, date = today.minusDays(1), type = SELLING)).value()
        val result = expenses.observeBySeason(season).first()
        assertEquals(listOf(a, b, id, earlier), result.items.map { it.expense.id })
        assertEquals(BigInteger("18446744073709551614"), result.totals.productionKopecks)
        assertEquals(BigInteger("18446744073709563614"), result.totals.totalKopecks)
        assertEquals(result, expenses.observeByCycle(cycle).first())
    }

    @Test
    fun replayPrecedesDateAndSeasonChecksAndComparesEveryStoredField() = runBlocking {
        val created = expenses.create(input.copy(comment = "  ")).value()
        seasons.complete(season)
        seasons.archive(season)
        clock = Clock.fixed(instant.minusSeconds(1), zone)
        assertEquals(created, expenses.create(input).value())
        for (changed in listOf(
            input.copy(cycleId = target), input.copy(categoryId = randomUUID()), input.copy(type = SELLING),
            input.copy(amountKopecks = 0), input.copy(date = today.minusDays(1)), input.copy(comment = "x"),
        )) {
            assertEquals(Failure(UUID_CONFLICT), expenses.create(changed))
        }
        assertEquals(created, expenses.observeById(id).first())
        assertEquals(Invalid(FUTURE_DATE), expenses.create(input.copy(id = randomUUID())))
    }

    @Test
    fun validationAndMissingReferencesNeverChangeExistingData() = runBlocking {
        assertEquals(Failure(NOT_FOUND), expenses.update(input))
        val bad = listOf(
            input.copy(amountKopecks = -1) to Invalid(NEGATIVE_AMOUNT),
            input.copy(date = today.plusDays(1)) to Invalid(FUTURE_DATE),
            input.copy(cycleId = randomUUID()) to Failure(CYCLE_NOT_FOUND),
            input.copy(categoryId = randomUUID()) to Failure(CATEGORY_NOT_FOUND),
        )
        for ((request, error) in bad) assertEquals(error, expenses.create(request))
        assertNull(db.expenseDao().findById(id))
        val original = expenses.create(input).value()
        for ((request, error) in bad) {
            assertEquals(error, expenses.update(request))
            assertEquals(original, expenses.observeById(id).first())
        }
    }

    @Test
    fun bothSeasonsRequireCurrentConfirmationBeforeAnyWrite() = runBlocking {
        val done = SeasonConfirmation(season, COMPLETED)
        val archived = SeasonConfirmation(season, ARCHIVED)
        val destination = SeasonConfirmation(other, COMPLETED)
        val move = input.copy(cycleId = target, amountKopecks = 10)
        seasons.complete(season)
        assertEquals(ConfirmationRequired(setOf(done)), expenses.create(input))
        assertNull(db.expenseDao().findById(id))
        val original = expenses.create(input, setOf(done)).value()
        assertEquals(ConfirmationRequired(setOf(done)), expenses.update(input))
        assertEquals(ConfirmationRequired(setOf(done)), expenses.delete(id))
        seasons.complete(other)
        assertEquals(ConfirmationRequired(setOf(done, destination)), expenses.update(move))
        assertEquals(ConfirmationRequired(setOf(destination)), expenses.update(move, setOf(done)))
        seasons.archive(season)
        assertEquals(ConfirmationRequired(setOf(archived)), expenses.update(move, setOf(done, destination)))
        assertEquals(ConfirmationRequired(setOf(archived)), expenses.delete(id, setOf(done)))
        val extra = input.copy(id = randomUUID())
        assertEquals(ConfirmationRequired(setOf(archived)), expenses.create(extra, setOf(done)))
        expenses.create(extra, setOf(archived)).value()
        expenses.delete(extra.id, setOf(archived)).value()
        assertEquals(original, expenses.observeById(id).first())
        assertTrue(expenses.observeByCycle(target).first().items.isEmpty())
        assertEquals(target, expenses.update(move, setOf(archived, destination)).value().cycleId)
        assertEquals(ConfirmationRequired(setOf(destination)), expenses.delete(id, setOf(archived)))
        expenses.delete(id, setOf(destination)).value()
        assertNull(db.expenseDao().findById(id))
    }

    @Test
    fun categoriesAreGlobalNormalizedAndRenameable() = runBlocking {
        val key = randomUUID()
        assertEquals(CategoryResult.NameBlank, categories.create(key, "\t "))
        assertEquals(CategoryResult.Failure(CategoryFailure.NOT_FOUND), categories.update(key, "А"))
        val created = categories.create(key, "  Наём\t  техники ") as CategoryResult.Success
        assertEquals("Наём техники", created.value.name)
        assertEquals(created, categories.create(key, "Наём техники"))
        assertEquals(CategoryResult.Failure(CategoryFailure.UUID_CONFLICT), categories.create(key, "Б"))
        val duplicate = CategoryResult.Failure(CategoryFailure.DUPLICATE_NAME)
        assertEquals(duplicate, categories.create(randomUUID(), "наЕ\u0308м  ТЕХНИКИ"))
        assertEquals(duplicate, categories.update(category, " НАЁМ техники "))
        assertEquals(CategoryResult.NameBlank, categories.update(key, " "))
        assertEquals(created.value, categories.observeById(key).first())
        val renamed = categories.update(key, "Услуги") as CategoryResult.Success
        assertEquals(created.value.createdAt, renamed.value.createdAt)
        assertEquals(renamed.value, categories.observeCategories().first().single { it.id == key })
    }

    private suspend fun <T, R> race(left: suspend () -> T, right: suspend () -> R): Pair<T, R> =
        coroutineScope {
            val start = CompletableDeferred<Unit>()
            val first = async(Dispatchers.IO) {
                start.await()
                left()
            }
            val second = async(Dispatchers.IO) {
                start.await()
                right()
            }
            start.complete(Unit)
            first.await() to second.await()
        }

    @Test
    fun concurrentNamesAndConflictingExpenseIdsHaveOneWinner() = runBlocking {
        val names = race(
            { categories.create(randomUUID(), "Мойка") },
            { categories.create(randomUUID(), " МОЙКА ") },
        ).toList()
        assertEquals(1, names.count { it is CategoryResult.Success })
        assertEquals(1, names.count { it == CategoryResult.Failure(CategoryFailure.DUPLICATE_NAME) })
        val writes = race({ expenses.create(input) }, { expenses.create(input.copy(amountKopecks = 0)) }).toList()
        assertEquals(1, writes.count { it == Failure(UUID_CONFLICT) })
        val winner = writes.single { it is Success }.value()
        assertEquals(winner, expenses.observeBySeason(season).first().items.single().expense)
    }

    @Test
    fun cycleMoveAndExpenseCreationUseTheWinningTransactionsState() = runBlocking {
        seasons.complete(other)
        val confirmation = setOf(SeasonConfirmation(other, COMPLETED))
        val (move, create) = race(
            { cycles.update(cycle, other, crop, variety, 10, confirmation) },
            { expenses.create(input) },
        )
        val saved = db.productionCycleDao().findById(cycle)!!
        if (move is ProductionResult.Success) {
            assertEquals(other, saved.seasonId)
            assertEquals(ConfirmationRequired(confirmation), create)
            assertNull(db.expenseDao().findById(id))
        } else {
            assertEquals(ProductionResult.Failure(ProductionFailure.HAS_EXPENSES), move)
            assertEquals(season, saved.seasonId)
            assertEquals(create.value(), expenses.observeById(id).first())
        }
    }

    @Test
    fun evenZeroLocksLinksUntilTheLastExpenseLeavesButAreaRemainsEditable() = runBlocking {
        val second = randomUUID()
        crops.create(second, "Томат")
        expenses.create(input.copy(amountKopecks = 0)).value()
        val locked = ProductionResult.Failure(ProductionFailure.HAS_EXPENSES)
        assertEquals(locked, cycles.update(cycle, other, crop, variety, 11))
        assertEquals(locked, cycles.update(cycle, season, crop, null, 11))
        assertEquals(locked, cycles.update(cycle, season, second, null, 11))
        assertEquals(10L, db.productionCycleDao().findById(cycle)!!.areaSquareMeters)
        assertTrue(cycles.update(cycle, season, crop, variety, 12) is ProductionResult.Success)
        assertEquals(12L, db.productionCycleDao().findById(cycle)!!.areaSquareMeters)
        val extra = input.copy(id = randomUUID())
        expenses.create(extra).value()
        expenses.delete(id).value()
        assertEquals(locked, cycles.update(cycle, season, crop, null, 11))
        expenses.update(extra.copy(cycleId = target)).value()
        assertTrue(cycles.update(cycle, season, crop, null, 11) is ProductionResult.Success)
        assertEquals(locked, cycles.update(target, other, crop, variety, 20))
        expenses.delete(extra.id).value()
        assertTrue(cycles.update(target, other, crop, variety, 20) is ProductionResult.Success)
    }

    @Test
    fun removingLastExpenseDoesNotReopenHarvest() = runBlocking {
        val dao = db.productionCycleDao()
        dao.update(dao.findById(cycle)!!.copy(harvestCompletedOn = today))
        expenses.create(input).value()
        expenses.delete(id).value()
        assertEquals(
            ProductionResult.Failure(ProductionFailure.HARVEST_COMPLETED),
            cycles.update(cycle, season, crop, null, 10),
        )
        assertEquals(today, dao.findById(cycle)!!.harvestCompletedOn)
    }

    private suspend fun constraint(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected SQLiteConstraintException")
        } catch (_: SQLiteConstraintException) {
            // Expected from SQLite itself.
        }
    }

    @Test
    fun sqliteEnforcesForeignKeysRestrictAndUniqueCategoryKey() = runBlocking {
        expenses.create(input).value()
        val dao = db.expenseDao()
        val original = dao.findById(id)!!
        constraint { dao.insert(original.copy(id = randomUUID(), cycleId = randomUUID())) }
        constraint { dao.insert(original.copy(id = randomUUID(), categoryId = randomUUID())) }
        val catalog = db.expenseCategoryDao()
        constraint { catalog.insert(catalog.findById(category)!!.copy(id = randomUUID())) }
        val sql = db.openHelper.writableDatabase
        for ((table, key) in listOf("production_cycles" to cycle, "expense_categories" to category)) {
            constraint { sql.execSQL("DELETE FROM $table WHERE id = ?", arrayOf(key.toString())) }
            constraint {
                sql.execSQL("UPDATE $table SET id = ? WHERE id = ?", arrayOf(randomUUID().toString(), key.toString()))
            }
        }
        sql.query("SELECT type, date FROM expenses").use {
            assertTrue(it.moveToFirst())
            assertEquals("PRODUCTION", it.getString(0))
            assertEquals(today.toEpochDay(), it.getLong(1))
        }
        assertEquals(original, dao.findById(id))
    }

    @Test
    fun infrastructureFailureAndCancellationPropagateWithoutWrites() = runBlocking {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("""CREATE TRIGGER reject_expense BEFORE INSERT ON expenses
            BEGIN SELECT RAISE(ABORT, 'test rejection'); END""")
        constraint { expenses.create(input) }
        assertNull(db.expenseDao().findById(id))
        val cancelled = ExpenseRepositoryImpl(db) { throw CancellationException("test cancellation") }
        try {
            cancelled.create(input)
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertNull(db.expenseDao().findById(id))
        }
    }
}
