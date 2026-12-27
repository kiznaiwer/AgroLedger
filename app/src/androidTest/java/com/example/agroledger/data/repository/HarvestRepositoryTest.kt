package com.example.agroledger.data.repository

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.mapper.toEntity
import com.example.agroledger.domain.model.ExpenseType
import com.example.agroledger.domain.model.SeasonStatus.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.repository.HarvestFailure.*
import com.example.agroledger.domain.repository.HarvestResult.*
import com.example.agroledger.domain.validation.HarvestFieldError.*
import java.math.BigInteger
import java.time.*
import java.util.UUID
import java.util.UUID.randomUUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HarvestRepositoryTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, AgroLedgerDatabase::class.java,
    ).build()
    private val instant = Instant.parse("2026-01-01T21:00:00Z")
    private val zone = ZoneOffset.ofHours(3)
    private var clock = Clock.fixed(instant, zone)
    private val today = LocalDate.now(clock)
    private val yesterday = today.minusDays(1)
    private val early = today.minusDays(2)
    private val seasons = SeasonRepositoryImpl(db)
    private val crops = CropRepositoryImpl(db)
    private val varieties = VarietyRepositoryImpl(db)
    private val cycles = ProductionCycleRepositoryImpl(db) { clock }
    private val repo = HarvestRepositoryImpl(db) { clock }
    private val season = randomUUID()
    private val other = randomUUID()
    private val crop = randomUUID()
    private val variety = randomUUID()
    private val cycle = randomUUID()
    private val target = randomUUID()
    private val foreign = randomUUID()
    private val id = randomUUID()
    private val input = HarvestInput(id, cycle, 1000, today)
    private val first = input.copy(date = early)
    private val done = SeasonConfirmation(season, COMPLETED)
    private val archived = SeasonConfirmation(season, ARCHIVED)

    @Before
    fun setup() = runBlocking {
        for (key in listOf(season, other)) {
            assertTrue(seasons.create(key, "Лето", today.minusMonths(5), today.minusMonths(1), null)
                is SeasonMutationResult.Success)
        }
        assertTrue(crops.create(crop, "Лук") is ProductionResult.Success)
        assertTrue(varieties.create(variety, crop, "А") is ProductionResult.Success)
        assertTrue(cycles.create(cycle, season, crop, variety, 10) is ProductionResult.Success)
        assertTrue(cycles.create(target, season, crop, null, 20) is ProductionResult.Success)
        assertTrue(cycles.create(foreign, other, crop, null, 30) is ProductionResult.Success)
    }

    @After
    fun close() = db.close()

    private fun <T> HarvestResult<T>.value() = (this as Success<T>).value
    private suspend fun position() = cycles.observeProductionCycleById(cycle).first()!!
    private suspend fun historical(row: HarvestInput) {
        db.harvestDao().insert(row.toEntity(instant, instant))
    }
    private suspend fun finish(date: LocalDate?, approvals: HarvestConfirmations = HarvestConfirmations()) =
        cycles.setHarvestCompletedOn(cycle, date, approvals)

    @Test
    fun reactiveCrudAndJoinsPreserveCommentAndCreationTime() = runBlocking {
        withTimeout(15000) {
            val list = repo.observeBySeason(season).distinctUntilChanged().produceIn(this)
            val detail = repo.observeDetailsById(id).distinctUntilChanged().produceIn(this)
            try {
                assertTrue(list.receive().items.isEmpty())
                assertNull(detail.receive())
                val created = repo.create(input.copy(comment = " \t\n")).value()
                assertNull(created.comment)
                val row = list.receive().items.single()
                assertEquals(row, detail.receive())
                assertEquals(created, row.harvest)
                assertEquals(crop, row.cropId)
                assertEquals(variety, row.varietyId)
                assertEquals(season, row.seasonId)
                crops.update(crop, "Лук зелёный")
                assertEquals("Лук зелёный", detail.receive()!!.cropName)
                varieties.update(variety, "Б")
                assertEquals("Б", detail.receive()!!.varietyName)
                seasons.update(season, "Весна", early, null, null)
                assertEquals("Весна", detail.receive()!!.seasonName)
                clock = Clock.fixed(instant.plusSeconds(5), zone)
                assertEquals(created, repo.update(input).value())
                val comment = "  Ввод\n" + "я".repeat(40000) + " "
                val edit = input.copy(weightGrams = 2000, comment = comment, date = yesterday)
                val changed = repo.update(edit).value()
                assertEquals(created.copy(weightGrams = 2000, comment = comment, date = yesterday,
                    updatedAt = clock.instant()), changed)
                assertEquals(changed, detail.receive()!!.harvest)
                assertEquals(BigInteger.valueOf(2000), repo.observeByCycle(cycle).first().totalGrams)
                assertEquals(Success(Unit), repo.delete(id))
                assertNull(detail.receive())
                assertNull(repo.observeById(id).first())
                assertTrue(repo.observeBySeason(season).first().items.isEmpty())
            } finally {
                list.cancel()
                detail.cancel()
            }
        }
        Unit
    }

    @Test
    fun identicalHarvestsHaveExactTotalsStableOrderAndNoExpenseMultiplication() = runBlocking {
        val category = randomUUID()
        assertTrue(ExpenseCategoryRepositoryImpl(db).create(category, "Топливо") is CategoryResult.Success)
        repeat(2) {
            val expense = ExpenseInput(randomUUID(), cycle, category, ExpenseType.PRODUCTION, 15, today)
            assertTrue(ExpenseRepositoryImpl(db) { clock }.create(expense) is ExpenseResult.Success)
        }
        val a = input.copy(id = UUID(0, 1), weightGrams = Long.MAX_VALUE)
        val b = a.copy(id = UUID(0, 2))
        historical(b)
        historical(a)
        clock = Clock.fixed(instant.plusNanos(1), zone)
        val c = input.copy(cycleId = target)
        repo.create(c).value()
        val d = first.copy(id = randomUUID(), cycleId = target)
        repo.create(d).value()
        val distant = input.copy(id = randomUUID(), cycleId = foreign)
        repo.create(distant).value()
        val list = repo.observeBySeason(season).first()
        assertEquals(listOf(c.id, a.id, b.id, d.id), list.items.map { it.harvest.id })
        assertNull(list.items.first().varietyId)
        assertNull(list.items.first().varietyName)
        assertEquals(BigInteger("18446744073709553614"), list.totalGrams)
        assertEquals(BigInteger("18446744073709551614"), repo.observeByCycle(cycle).first().totalGrams)
        assertEquals(distant.id, repo.observeBySeason(other).first().items.single().harvest.id)
    }

    @Test
    fun missingOperationsAndCyclesReturnTypedFailures() = runBlocking {
        val missing = randomUUID()
        assertNull(repo.observeCycleSnapshot(missing).first())
        assertEquals(Failure(NOT_FOUND), repo.update(input))
        assertEquals(Failure(NOT_FOUND), repo.delete(id))
        assertEquals(Failure(CYCLE_NOT_FOUND), cycles.setHarvestCompletedOn(missing, today))
        assertEquals(Failure(CYCLE_NOT_FOUND), repo.create(input.copy(cycleId = missing)))
        val saved = repo.create(input).value()
        assertEquals(Failure(CYCLE_NOT_FOUND), repo.update(input.copy(cycleId = missing)))
        assertEquals(saved, repo.observeById(id).first())
    }

    @Test
    fun validatesRawGramsAndLocalDayAtWriteTimeOutsideSeason() = runBlocking {
        for (grams in listOf(0L, -1L)) {
            assertEquals(Invalid(NON_POSITIVE_WEIGHT), repo.create(input.copy(weightGrams = grams)))
        }
        clock = clock.withZone(ZoneOffset.UTC)
        assertEquals(Invalid(FUTURE_DATE), repo.create(input))
        assertEquals(Invalid(FUTURE_DATE), finish(today))
        clock = clock.withZone(zone)
        val gram = input.copy(weightGrams = 1)
        historical(gram)
        val saved = repo.create(gram).value()
        assertEquals(1L, saved.weightGrams)
        assertEquals(Invalid(FUTURE_DATE), repo.update(input.copy(date = today.plusDays(1))))
        assertEquals(Invalid(NON_POSITIVE_WEIGHT), repo.update(input.copy(weightGrams = 0)))
        assertEquals(saved, repo.observeById(id).first())
        assertEquals(today.minusYears(1), repo.update(gram.copy(date = today.minusYears(1))).value().date)
    }

    @Test
    fun idempotencyAndConflictsPrecedeDateAndSeasonChecks() = runBlocking {
        val saved = repo.create(input.copy(comment = "  ")).value()
        seasons.complete(season)
        clock = clock.withZone(ZoneOffset.UTC)
        assertEquals(saved, repo.create(input).value())
        for (different in listOf(input.copy(cycleId = target), input.copy(weightGrams = 1),
            input.copy(date = early), input.copy(comment = " x "))) {
            assertEquals(Failure(UUID_CONFLICT), repo.create(different))
        }
        assertEquals(saved, repo.observeById(id).first())
    }

    @Test
    fun completionUsesLatestDateAndChangesOnlyCycleState() = runBlocking {
        repo.create(input.copy(date = yesterday)).value()
        repo.create(first.copy(id = randomUUID())).value()
        val before = position()
        assertEquals(Invalid(BEFORE_LAST_HARVEST), finish(early))
        assertEquals(Invalid(FUTURE_DATE), finish(today.plusDays(1)))
        assertEquals(before, position())
        clock = Clock.fixed(instant.plusSeconds(5), zone)
        val closed = finish(yesterday).value()
        assertEquals(before.copy(harvestCompletedOn = yesterday, updatedAt = clock.instant()), closed)
        assertEquals(today, finish(today).value().harvestCompletedOn)
        assertEquals(Invalid(BEFORE_LAST_HARVEST), finish(early))
        assertEquals(today, position().harvestCompletedOn)
        assertNull(finish(null).value().harvestCompletedOn)
        assertEquals(ACTIVE, db.seasonDao().findById(season)!!.status)
    }

    @Test
    fun zeroYieldNeedsSpecificConfirmationAndCreatesNoOperations() = runBlocking {
        val request = finish(yesterday) as ZeroHarvestRequired
        assertNull(position().harvestCompletedOn)
        val approved = HarvestConfirmations(zero = request.required)
        assertTrue(finish(today, approved) is ZeroHarvestRequired)
        assertTrue(cycles.setHarvestCompletedOn(target, yesterday, approved) is ZeroHarvestRequired)
        val closed = finish(yesterday, approved).value()
        val snapshot = repo.observeCycleSnapshot(cycle).first()!!
        assertEquals(yesterday, snapshot.harvestCompletedOn)
        assertEquals(BigInteger.ZERO, snapshot.harvests.totalGrams)
        assertFalse(db.expenseDao().existsForCycle(cycle))
        assertEquals(closed, finish(yesterday).value())
        assertNull(finish(null).value().harvestCompletedOn)
    }

    @Test
    fun historyThroughCompletionDateIsAllowedButLaterEditRequiresExplicitReopening() = runBlocking {
        repo.create(first).value()
        val closed = finish(yesterday).value()
        repo.create(first.copy(id = randomUUID(), date = yesterday)).value()
        val saved = repo.update(first.copy(date = yesterday)).value()
        assertEquals(Failure(AFTER_COMPLETION), repo.update(input))
        assertEquals(saved, repo.observeById(id).first())
        assertEquals(closed, position())
        finish(null).value()
        assertEquals(today, repo.update(input).value().date)
    }

    @Test
    fun lateCreationRequiresFreshCycleAndInputAndPublishesOneConsistentSnapshot() = runBlocking {
        repo.create(first).value()
        finish(early).value()
        val late = input.copy(id = randomUUID())
        val stale = (repo.create(late) as ReopenRequired).required
        finish(yesterday).value()
        val request = repo.create(late, HarvestConfirmations(reopen = stale)) as ReopenRequired
        assertEquals(yesterday, request.required.cycle.harvestCompletedOn)
        assertTrue(repo.create(late.copy(weightGrams = 2000), HarvestConfirmations(reopen = request.required))
            is ReopenRequired)
        assertNull(repo.observeById(late.id).first())
        withTimeout(15000) {
            val snapshots = repo.observeCycleSnapshot(cycle).distinctUntilChanged().produceIn(this)
            try {
                val before = snapshots.receive()!!
                assertEquals(yesterday, before.harvestCompletedOn)
                assertEquals(1, before.harvests.items.size)
                val saved = repo.create(late, HarvestConfirmations(reopen = request.required)).value()
                val after = snapshots.receive()!!
                assertNull(after.harvestCompletedOn)
                assertEquals(saved, after.harvests.items.first().harvest)
                assertEquals(BigInteger.valueOf(2000), after.harvests.totalGrams)
                val closedAgain = finish(today).value()
                seasons.complete(season)
                clock = clock.withZone(ZoneOffset.UTC)
                assertEquals(saved, repo.create(late).value())
                assertEquals(closedAgain, position())
            } finally {
                snapshots.cancel()
            }
        }
        Unit
    }

    @Test
    fun failedInsertRollsBackReopeningAndPropagatesError() = runBlocking {
        repo.create(first).value()
        val closed = finish(yesterday).value()
        val late = input.copy(id = randomUUID())
        val request = repo.create(late) as ReopenRequired
        db.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER reject_late BEFORE INSERT ON harvests
                WHEN (SELECT harvestCompletedOn FROM production_cycles WHERE id = NEW.cycleId) IS NULL
                BEGIN SELECT RAISE(ABORT, 'reopened then failed'); END""",
        )
        clock = Clock.fixed(instant.plusSeconds(10), zone)
        try {
            repo.create(late, HarvestConfirmations(reopen = request.required))
            fail("Insert failure was swallowed")
        } catch (error: SQLiteConstraintException) {
            assertTrue(error.message.orEmpty().contains("reopened then failed"))
        }
        assertEquals(closed, position())
        assertNull(repo.observeById(late.id).first())
        assertEquals(id, repo.observeByCycle(cycle).first().items.single().harvest.id)
    }

    @Test
    fun transferPreservesIdentityAndChecksBothPositionsEvenWithApprovals() = runBlocking {
        val saved = repo.create(input).value()
        val otherInput = first.copy(cycleId = target, id = randomUUID())
        repo.create(otherInput).value()
        cycles.setHarvestCompletedOn(target, yesterday).value()
        val moved = input.copy(cycleId = target)
        val approval = (repo.create(moved.copy(id = randomUUID())) as ReopenRequired).required
        assertEquals(Failure(AFTER_COMPLETION), repo.update(moved, HarvestConfirmations(reopen = approval)))
        seasons.complete(other)
        val unrelated = HarvestConfirmations(SeasonConfirmation(other, COMPLETED), approval)
        assertEquals(Failure(CROSS_SEASON_MOVE), repo.update(input.copy(cycleId = foreign), unrelated))
        assertEquals(saved, repo.observeById(id).first())
        clock = Clock.fixed(instant.plusSeconds(2), zone)
        val result = repo.update(moved.copy(date = yesterday)).value()
        assertEquals(saved.copy(cycleId = target, date = yesterday, updatedAt = clock.instant()), result)
        assertEquals(yesterday, repo.observeCycleSnapshot(target).first()!!.harvestCompletedOn)
        assertTrue(repo.observeByCycle(cycle).first().items.isEmpty())
    }

    @Test
    fun lastRemovalApprovalIsScopedToDeleteOrTransferAndRetainsCompletion() = runBlocking {
        val saved = repo.create(first).value()
        val extra = first.copy(id = randomUUID())
        repo.create(extra).value()
        val closed = finish(today).value()
        repo.delete(extra.id).value()
        val delete = repo.delete(id) as ZeroHarvestRequired
        val move = first.copy(cycleId = target)
        val transfer = repo.update(move, HarvestConfirmations(zero = delete.required)) as ZeroHarvestRequired
        assertEquals(saved, repo.observeById(id).first())
        repo.update(move, HarvestConfirmations(zero = transfer.required)).value()
        assertEquals(closed, position())
        assertTrue(repo.observeByCycle(cycle).first().items.isEmpty())
        repo.update(first).value()
        val pending = repo.delete(id) as ZeroHarvestRequired
        val changed = db.harvestDao().findById(id)!!.copy(weightGrams = 5)
        assertEquals(1, db.harvestDao().update(changed))
        assertEquals(5L, repo.observeById(id).first()!!.weightGrams)
        val fresh = repo.delete(id, HarvestConfirmations(zero = pending.required)) as ZeroHarvestRequired
        repo.delete(id, HarvestConfirmations(zero = fresh.required)).value()
        assertNull(repo.observeById(id).first())
        assertEquals(closed, position())
        assertFalse(db.expenseDao().existsForCycle(cycle))
    }

    @Test
    fun closedSeasonChecksEveryOperationAndRefreshesStatusBeforeReopening() = runBlocking {
        seasons.complete(season)
        val approved = HarvestConfirmations(done)
        assertEquals(SeasonRequired(done), repo.create(first))
        val saved = repo.create(first, approved).value()
        assertEquals(SeasonRequired(done), repo.update(first))
        assertEquals(SeasonRequired(done), repo.delete(id))
        assertEquals(SeasonRequired(done), finish(early))
        val closed = finish(early, approved).value()
        assertEquals(SeasonRequired(done), finish(yesterday))
        assertEquals(SeasonRequired(done), finish(null))
        val late = input.copy(id = randomUUID())
        val pending = (repo.create(late, approved) as ReopenRequired).required
        seasons.archive(season)
        val stale = approved.copy(reopen = pending)
        val expected = SeasonRequired(archived)
        assertEquals(expected, repo.create(late, stale))
        assertEquals(expected, repo.update(first.copy(cycleId = target), stale))
        assertEquals(expected, repo.delete(id, stale))
        assertEquals(expected, finish(yesterday, stale))
        assertEquals(expected, finish(null, stale))
        assertEquals(closed, position())
        assertEquals(saved, repo.observeById(id).first())
        assertNull(repo.observeById(late.id).first())
        val fresh = stale.copy(season = archived)
        repo.create(late, fresh).value()
        assertNull(position().harvestCompletedOn)
        repo.delete(late.id, fresh).value()
        val historical = first.copy(weightGrams = 42)
        assertEquals(1, db.harvestDao().update(historical.toEntity(instant, instant)))
        assertEquals(42L, repo.update(historical.copy(comment = "Архив"), fresh).value().weightGrams)
        finish(early, fresh).value()
        finish(today, fresh).value()
        finish(null, fresh).value()
        assertEquals(ARCHIVED, repo.observeDetailsById(id).first()!!.seasonStatus)
    }

    @Test
    fun linksStayLockedUntilAllReasonsDisappearButAreaRemainsEditable() = runBlocking {
        val alternate = randomUUID()
        crops.create(alternate, "Свёкла")
        repo.create(input).value()
        val locked = ProductionResult.Failure(ProductionFailure.HAS_HARVESTS)
        assertEquals(locked, cycles.update(cycle, other, crop, variety, 10))
        assertEquals(locked, cycles.update(cycle, season, alternate, null, 10))
        assertEquals(locked, cycles.update(cycle, season, crop, null, 10))
        assertTrue(cycles.update(cycle, season, crop, variety, 42) is ProductionResult.Success)
        assertEquals(42L, position().areaSquareMeters)
        repo.update(input.copy(cycleId = target)).value()
        assertTrue(cycles.update(cycle, other, crop, variety, 42) is ProductionResult.Success)
        assertEquals(locked, cycles.update(target, season, alternate, null, 20))
        cycles.setHarvestCompletedOn(target, today).value()
        assertTrue(cycles.update(target, season, crop, null, 21) is ProductionResult.Success)
        val zero = (repo.delete(id) as ZeroHarvestRequired).required
        repo.delete(id, HarvestConfirmations(zero = zero)).value()
        assertEquals(ProductionResult.Failure(ProductionFailure.HARVEST_COMPLETED),
            cycles.update(target, season, alternate, null, 21))
        cycles.setHarvestCompletedOn(target, null).value()
        assertTrue(cycles.update(target, season, alternate, null, 21) is ProductionResult.Success)
        repo.create(input.copy(cycleId = target)).value()
        repo.delete(id).value()
        assertTrue(cycles.update(target, season, crop, null, 21) is ProductionResult.Success)
    }

    private suspend fun <T, R> race(left: suspend () -> T, right: suspend () -> R) = coroutineScope {
        val start = CompletableDeferred<Unit>()
        val a = async(Dispatchers.IO) { start.await(); left() }
        val b = async(Dispatchers.IO) { start.await(); right() }
        start.complete(Unit)
        a.await() to b.await()
    }

    @Test
    fun concurrentCompletionAndLaterCreationCannotLeaveInconsistentDates() = runBlocking {
        repo.create(first).value()
        val late = input.copy(id = randomUUID())
        val (close, add) = race({ finish(yesterday) }, { repo.create(late) })
        val snapshot = repo.observeCycleSnapshot(cycle).first()!!
        if (close is Success) {
            assertTrue(add is ReopenRequired)
            assertEquals(yesterday, snapshot.harvestCompletedOn)
            assertEquals(id, snapshot.harvests.items.single().harvest.id)
        } else {
            assertEquals(Invalid(BEFORE_LAST_HARVEST), close)
            assertNull(snapshot.harvestCompletedOn)
            assertEquals(add.value(), snapshot.harvests.items.first().harvest)
        }
    }

    @Test
    fun concurrentCycleMoveAndCreationCheckTheWinningState() = runBlocking {
        seasons.complete(other)
        val approval = SeasonConfirmation(other, COMPLETED)
        val (move, add) = race(
            { cycles.update(cycle, other, crop, variety, 10, setOf(approval)) },
            { repo.create(input) },
        )
        if (move is ProductionResult.Success) {
            assertEquals(other, position().seasonId)
            assertEquals(SeasonRequired(approval), add)
            assertNull(repo.observeById(id).first())
        } else {
            assertEquals(ProductionResult.Failure(ProductionFailure.HAS_HARVESTS), move)
            assertEquals(season, position().seasonId)
            assertEquals(add.value(), repo.observeById(id).first())
        }
    }

    private suspend fun constraint(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected a foreign key violation")
        } catch (_: SQLiteConstraintException) {
            // Expected from SQLite, independently of repository checks.
        }
    }

    @Test
    fun restrictsCycleDeleteAndRekeyAndRejectsOrphans() = runBlocking {
        val saved = repo.create(input).value()
        val raw = db.harvestDao().findById(id)!!
        constraint { db.harvestDao().insert(raw.copy(id = randomUUID(), cycleId = randomUUID())) }
        val sql = db.openHelper.writableDatabase
        constraint { sql.execSQL("DELETE FROM production_cycles WHERE id = ?", arrayOf(cycle.toString())) }
        constraint {
            sql.execSQL("UPDATE production_cycles SET id = ? WHERE id = ?",
                arrayOf(randomUUID().toString(), cycle.toString()))
        }
        sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        assertEquals(saved, repo.observeById(id).first())
    }

    @Test
    fun cancellationIsPropagatedByBothWriters() = runBlocking {
        val cancelled = HarvestRepositoryImpl(db) { throw CancellationException("cancelled") }
        val interrupted = ProductionCycleRepositoryImpl(db) { throw CancellationException("cancelled") }
        try {
            cancelled.create(input)
            fail("Creation swallowed cancellation")
        } catch (_: CancellationException) {
            assertNull(repo.observeById(id).first())
        }
        try {
            interrupted.setHarvestCompletedOn(cycle, today)
            fail("Completion swallowed cancellation")
        } catch (_: CancellationException) {
            assertNull(position().harvestCompletedOn)
        }
    }
}
