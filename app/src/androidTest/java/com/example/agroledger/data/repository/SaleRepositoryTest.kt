package com.example.agroledger.data.repository

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.CropEntity
import com.example.agroledger.data.local.HarvestEntity
import com.example.agroledger.data.local.ProductionCycleEntity
import com.example.agroledger.data.local.SaleDataException
import com.example.agroledger.data.local.SaleEntity
import com.example.agroledger.data.local.SeasonEntity
import com.example.agroledger.domain.model.SaleAmount
import com.example.agroledger.domain.model.SeasonStatus
import com.example.agroledger.domain.model.SeasonStatus.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.repository.SaleResult.*
import com.example.agroledger.domain.validation.*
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
class SaleRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = "sale-write-${randomUUID()}.db"
    private fun open() = Room.databaseBuilder(context, AgroLedgerDatabase::class.java, file).build()
    private var db = open()
    private val now = Instant.parse("2026-03-10T12:00:00Z")
    private var clock = Clock.fixed(now, ZoneOffset.UTC)
    private val day = LocalDate.now(clock)
    private val repo: SaleRepository = SaleRepositoryImpl(db) { clock }
    private val harvests = HarvestRepositoryImpl(db) { clock }
    private val cycles = ProductionCycleRepositoryImpl(db) { clock }
    private val season = randomUUID()
    private val other = randomUUID()
    private val crop = randomUUID()
    private val a = randomUUID()
    private val b = randomUUID()
    private val c = randomUUID()
    private val input = SaleInput(randomUUID(), a, Manual(60_000), 100, day, "  оплата  ")
    private val harvest = HarvestInput(randomUUID(), a, 100_000, day)

    @Before fun setup() = runBlocking {
        for (s in listOf(season, other)) {
            db.seasonDao().insert(SeasonEntity(s, "Сезон", day.minusDays(1), null, ACTIVE, null, now, now))
        }
        for (id in listOf(a, b, c)) {
            val key = if (id == b) randomUUID() else crop
            if (id != c) db.cropDao().insert(CropEntity(key, key.toString(), now, now, key.toString()))
            db.productionCycleDao().insert(
                ProductionCycleEntity(id, if (id == c) other else season, key, null, 10, null, now, now),
            )
        }
    }

    @After fun close() {
        db.close()
        context.deleteDatabase(file)
    }

    private suspend fun seed(id: UUID = a, grams: Long = 100_000): UUID {
        val row = HarvestEntity(randomUUID(), id, grams, day, null, now, now)
        db.harvestDao().insert(row)
        return row.id
    }

    private suspend fun status(id: UUID, status: SeasonStatus) {
        db.seasonDao().update(db.seasonDao().findById(id)!!.copy(status = status))
    }

    private suspend fun row() = db.saleDao().findById(input.id)
    private suspend fun stock(id: UUID = a) = repo.observeStock(setOf(id)).first().getValue(id)
    private fun SaleResult<SaleVersion>.saved() = (this as Success).value
    private fun SaleResult<*>.request() = (this as SeasonRequired).consent
    private fun SaleResult<*>.shortage() = (this as Invalid).reason as SaleDecision.InsufficientStock

    @Test fun crudAndReopen() = runBlocking {
        seed()
        assertTrue(repo.create(input.copy(mass = KeepOriginal)) is Invalid)
        assertEquals(Invalid(SaleDecision.FutureDate), repo.create(input.copy(date = day.plusDays(1))))
        val saved = repo.create(input).saved()
        assertEquals(1L, saved.revision)
        assertEquals(6000L, saved.sale.amountKopecks)
        assertEquals(input.comment, row()!!.comment)
        assertEquals(saved, repo.observeById(input.id).first()!!.entry)
        assertEquals(40_000.toBigInteger(), stock())
        clock = Clock.fixed(now.plusSeconds(5), ZoneOffset.UTC)
        assertEquals(saved, repo.update(input, 1).saved())
        val edit = input.copy(date = day.minusYears(1), priceKopecksPerKg = 200, comment = "  ")
        val changed = repo.update(edit, 1).saved()
        assertEquals(now, changed.sale.createdAt)
        assertEquals(clock.instant(), changed.sale.updatedAt)
        assertEquals(2L, row()!!.revision)
        assertNull(row()!!.comment)
        assertEquals(12_000L, changed.sale.amountKopecks)
        assertEquals(edit.date.toEpochDay(), row()!!.date)
        status(season, ARCHIVED)
        val confirm = (repo.delete(input.id, 2) as DeleteRequired).deletion
        val consent = repo.delete(input.id, 2, confirm).request()
        assertEquals(setOf(SeasonConfirmation(season, ARCHIVED)), consent.required)
        assertTrue(repo.delete(input.id, 2, consent = consent) is DeleteRequired)
        assertEquals(Success(Unit), repo.delete(input.id, 2, confirm, consent))
        assertEquals(Failure(SaleFailure.NOT_FOUND), repo.update(input, 2))
        assertEquals(Failure(SaleFailure.NOT_FOUND), repo.delete(input.id, 2, confirm))
        assertEquals(100_000.toBigInteger(), stock())
        db.close()
        db = open()
        assertNull(row())
        assertFalse(db.saleDao().existsForCycle(a))
    }

    @Test fun sameCycleAndDistinctIds() = runBlocking {
        seed()
        repo.create(input).saved()
        assertEquals(1000.toBigInteger(), repo.update(input.copy(mass = Manual(101_000)), 1).shortage().missingGrams)
        assertEquals(60_000L, row()!!.weightGrams)
        repo.update(input.copy(mass = Manual(100_000)), 1).saved()
        assertEquals(BigInteger.ZERO, stock())
        seed()
        val second = input.copy(id = randomUUID(), mass = Manual(100_000))
        repo.create(second).saved()
        assertEquals(2, db.saleDao().salesForStock(listOf(a)).size)
        assertEquals(BigInteger.ZERO, stock())
    }

    @Test fun fractionalTransferAndRetry() = runBlocking {
        seed(a, 500)
        seed(b, 10_000)
        seed(c, 400)
        val all = input.copy(mass = AllAvailable())
        val quote = (repo.create(all) as Reconfirm).quote
        val accepted = all.copy(mass = AllAvailable(quote))
        val first = repo.create(accepted).saved()
        assertEquals(500L, first.sale.weightGrams)
        assertEquals(BigInteger.ZERO, stock())
        assertEquals(first, repo.create(accepted).saved())
        assertEquals(Failure(SaleFailure.UUID_CONFLICT), repo.create(accepted.copy(comment = null)))
        assertEquals(1, db.saleDao().salesForStock(listOf(a)).size)
        val move = input.copy(cycleId = c, mass = KeepOriginal)
        assertEquals(100.toBigInteger(), repo.update(move, 1).shortage().missingGrams)
        assertEquals(a.toString(), row()!!.cycleId)
        assertEquals(400.toBigInteger(), stock(c))
        repo.update(move.copy(cycleId = b), 1).saved()
        assertEquals(500.toBigInteger(), stock())
        assertEquals(9500.toBigInteger(), stock(b))
        assertEquals(b.toString(), row()!!.cycleId)
    }

    @Test fun transferConsentTracksBothSeasons() = runBlocking {
        for (id in listOf(a, b, c)) seed(id)
        repo.create(input).saved()
        status(season, COMPLETED)
        val move = input.copy(cycleId = c)
        val one = repo.update(move, 1).request()
        assertEquals(setOf(SeasonConfirmation(season, COMPLETED)), one.required)
        val within = repo.update(move.copy(cycleId = b), 1, one).request()
        assertEquals(one.required, within.required)
        status(other, ARCHIVED)
        val both = repo.update(move, 1, one).request()
        assertEquals(one.required + SeasonConfirmation(other, ARCHIVED), both.required)
        assertTrue(repo.update(move.copy(comment = "x"), 1, both) is SeasonRequired)
        status(season, ARCHIVED)
        val fresh = repo.update(move, 1, both).request()
        assertEquals(1L, row()!!.revision)
        repo.update(move, 1, fresh).saved()
        assertEquals(c.toString(), row()!!.cycleId)
        assertEquals(100_000.toBigInteger(), stock())
        assertEquals(40_000.toBigInteger(), stock(c))
    }

    @Test fun changedQuoteInvalidatesConsent() = runBlocking {
        val key = seed(a, 1000)
        status(season, COMPLETED)
        val all = input.copy(mass = AllAvailable(), priceKopecksPerKg = 1)
        val first = (repo.create(all) as Reconfirm).quote
        val accepted = all.copy(mass = AllAvailable(first))
        val consent = repo.create(accepted).request()
        val extra = seed(a, 1)
        val next = (repo.create(accepted, consent) as Reconfirm).quote
        assertEquals(first.copy(weightGrams = 1001), next)
        val updated = all.copy(mass = AllAvailable(next))
        val fresh = repo.create(updated, consent).request()
        db.harvestDao().delete(db.harvestDao().findById(extra)!!)
        db.harvestDao().delete(db.harvestDao().findById(key)!!)
        assertTrue((repo.create(updated, fresh) as Invalid).reason is SaleDecision.NoStock)
        seed(a, 500)
        assertEquals(Invalid(SaleDecision.InvalidAmount(SaleAmount.Error.ZeroAmount)), repo.create(updated, fresh))
        assertNull(row())
    }

    private suspend fun <T, R> race(left: suspend () -> T, right: suspend () -> R) = withTimeout(15_000) {
        val start = CompletableDeferred<Unit>()
        val first = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { start.await(); left() }
        val second = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { start.await(); right() }
        start.complete(Unit)
        first.await() to second.await()
    }

    @Test fun competingSales() = runBlocking {
        seed()
        val second = input.copy(id = randomUUID())
        val pair = race({ repo.create(input) }, { repo.create(second) })
        val results = pair.toList()
        val winner = results.single { it is Success }.saved()
        assertEquals(20_000.toBigInteger(), results.single { it is Invalid }.shortage().missingGrams)
        val actual = db.saleDao().salesForStock(listOf(a)).single()
        assertEquals(winner.sale.id.toString(), actual.id)
        assertEquals(60_000L, actual.weightGrams)
        assertEquals(40_000.toBigInteger(), stock())
    }

    @Test fun fixedClockAndStaleEditors() = runBlocking {
        seed()
        val first = repo.create(input).saved()
        val changed = input.copy(comment = "Б")
        repo.update(changed, 1).saved()
        assertEquals(first.copy(revision = 3), repo.update(input, 2).saved())
        val stale = Failure(SaleFailure.STALE_REVISION)
        assertEquals(stale, repo.update(input, 1))
        assertEquals(stale, repo.update(changed, 1))
        assertEquals(stale, repo.delete(input.id, 1, SaleDeletion(input.id, 1)))
        assertEquals(3L, row()!!.revision)
        db.openHelper.writableDatabase.execSQL("UPDATE sales SET revision = 9223372036854775807")
        val before = row()
        assertEquals(Failure(SaleFailure.REVISION_LIMIT), repo.update(changed, Long.MAX_VALUE))
        assertEquals(before, row())
    }

    @Test fun harvestFloorAndLastRemoval() = runBlocking {
        assertTrue(harvests.create(harvest) is HarvestResult.Success)
        repo.create(input).saved()
        assertTrue(cycles.setHarvestCompletedOn(a, day) is HarvestResult.Success)
        val floor = harvest.copy(weightGrams = 60_000)
        assertTrue(harvests.update(floor) is HarvestResult.Success)
        val before = db.harvestDao().findById(harvest.id)
        val denied = HarvestResult.Failure(HarvestFailure.STOCK_SHORTAGE)
        assertEquals(denied, harvests.update(harvest.copy(weightGrams = 59_000)))
        assertEquals(denied, harvests.update(floor.copy(cycleId = b)))
        assertEquals(denied, harvests.delete(harvest.id))
        assertEquals(before, db.harvestDao().findById(harvest.id))
        assertFalse(db.harvestDao().existsForCycle(b))
        assertEquals(BigInteger.ZERO, stock())
        assertEquals(BigInteger.ZERO, stock(b))
    }

    @Test fun historicalHarvestPrecision() = runBlocking {
        val old = harvest.copy(id = seed(a, 500), weightGrams = 500, date = day.minusDays(2))
        assertTrue(harvests.update(old) is HarvestResult.Success)
        assertEquals(500L, db.harvestDao().findById(old.id)!!.weightGrams)
        assertEquals(old.date, db.harvestDao().findById(old.id)!!.date)
        val denied = HarvestResult.Failure(HarvestFailure.WHOLE_KG_REQUIRED)
        assertEquals(denied, harvests.create(old.copy(id = randomUUID())))
        assertEquals(denied, harvests.update(old.copy(weightGrams = 501)))
        assertTrue(harvests.update(old.copy(weightGrams = 1000)) is HarvestResult.Success)
        assertEquals(1000L, db.harvestDao().findById(old.id)!!.weightGrams)
    }

    @Test fun harvestAgainstSale() = runBlocking {
        assertTrue(harvests.create(harvest) is HarvestResult.Success)
        val (edit, sale) = race({ harvests.update(harvest.copy(weightGrams = 50_000)) }, { repo.create(input) })
        val grams = db.harvestDao().findById(harvest.id)!!.weightGrams
        if (sale is Success) {
            assertEquals(HarvestResult.Failure(HarvestFailure.STOCK_SHORTAGE), edit)
            assertEquals(100_000L, grams)
            assertEquals(60_000L, row()!!.weightGrams)
            assertEquals(40_000.toBigInteger(), stock())
        } else {
            assertTrue(edit is HarvestResult.Success)
            assertEquals(10_000.toBigInteger(), sale.shortage().missingGrams)
            assertEquals(50_000L, grams)
            assertNull(row())
            assertEquals(50_000.toBigInteger(), stock())
        }
    }

    @Test fun completedCycleAndSalesLock() = runBlocking {
        seed()
        assertTrue(cycles.setHarvestCompletedOn(a, day) is HarvestResult.Success)
        repo.create(input).saved()
        assertTrue(db.saleDao().existsForCycle(a))
        assertEquals(day, db.productionCycleDao().findById(a)!!.harvestCompletedOn)
        assertEquals(ProductionResult.Failure(ProductionFailure.HARVEST_COMPLETED),
            cycles.update(a, other, crop, null, 10))
        assertTrue(cycles.update(a, season, crop, null, 30) is ProductionResult.Success)
        assertEquals(30L, db.productionCycleDao().findById(a)!!.areaSquareMeters)
        // Historical deficit isolates the sales guard from completion and harvest guards.
        db.saleDao().insert(SaleEntity(randomUUID(), c, 1, 1000, day, null, now, now))
        assertEquals(ProductionResult.Failure(ProductionFailure.HAS_SALES),
            cycles.update(c, season, crop, null, 10))
    }

    @Test fun exactStockAndAtomicMove() = runBlocking {
        seed(a, Long.MAX_VALUE)
        seed(a, 100_000)
        seed(b, 100_000)
        db.saleDao().insert(SaleEntity(randomUUID(), a, Long.MAX_VALUE, 1000, day, null, now, now))
        db.saleDao().insert(SaleEntity(randomUUID(), c, 1, 1000, day, null, now, now))
        assertEquals(BigInteger.ONE.negate(), stock(c))
        val backdated = input.copy(date = day.minusYears(1), priceKopecksPerKg = 1000)
        repo.create(backdated).saved()
        val totals = repo.observeBySeason(season).first().totals
        assertEquals(Long.MAX_VALUE.toBigInteger() + 60_000.toBigInteger(), totals.totalKopecks)
        assertEquals(totals.totalKopecks, totals.totalGrams)
        assertEquals(totals, repo.observeByCycle(a).first().totals)
        withTimeout(15_000) {
            val stream = repo.observeStock(setOf(a, b, randomUUID())).distinctUntilChanged().produceIn(this)
            try {
                assertEquals(mapOf(a to 40_000.toBigInteger(), b to 100_000.toBigInteger()), stream.receive())
                repo.update(backdated.copy(cycleId = b), 1).saved()
                assertEquals(mapOf(a to 100_000.toBigInteger(), b to 40_000.toBigInteger()), stream.receive())
                assertEquals(b.toString(), row()!!.cycleId)
            } finally {
                stream.cancel()
            }
        }
        Unit
    }

    @Test fun rollbackAfterSaleInsert() = runBlocking {
        val key = seed()
        val before = db.harvestDao().findById(key)
        val position = db.productionCycleDao().findById(a)
        db.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER alter_sale AFTER INSERT ON sales BEGIN
                UPDATE sales SET weightGrams = weightGrams + 1 WHERE id = NEW.id;
            END""",
        )
        try {
            repo.create(input)
            fail("Expected postcondition failure")
        } catch (error: IllegalStateException) {
            assertTrue(error.message.orEmpty().contains("Stock mismatch"))
            assertTrue(error.message.orEmpty().contains("39999"))
        }
        assertNull(row())
        assertEquals(before, db.harvestDao().findById(key))
        assertEquals(position, db.productionCycleDao().findById(a))
        assertEquals(100_000.toBigInteger(), stock())
    }

    @Test fun corruptRowBlocksReadsAndWrites() = runBlocking {
        val key = seed()
        val bad = randomUUID()
        db.saleDao().insert(SaleEntity(bad, a, 500, 1, day, null, now, now))
        suspend fun expectError(block: suspend () -> Unit) {
            try {
                block()
                fail("Expected sale data error")
            } catch (error: SaleDataException) {
                assertEquals(bad.toString(), error.saleId)
            }
        }
        expectError { repo.observeById(bad).first() }
        expectError { repo.observeBySeason(season).first() }
        expectError { repo.observeByCycle(a).first() }
        expectError { stock() }
        expectError { repo.create(input) }
        expectError { harvests.delete(key) }
        assertNull(row())
        assertEquals(bad.toString(), db.saleDao().salesForStock(listOf(a)).single().id)
        assertNotNull(db.harvestDao().findById(key))
    }
}
