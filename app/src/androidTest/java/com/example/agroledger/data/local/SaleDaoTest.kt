package com.example.agroledger.data.local

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.domain.model.SeasonStatus
import java.math.BigInteger
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.UUID.randomUUID
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SaleDaoTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, AgroLedgerDatabase::class.java,
    ).build()
    private val dao = db.saleDao()
    private val reader = SaleReader(db)
    private val clock = Clock.fixed(Instant.parse("2024-06-01T10:00:00Z"), ZoneOffset.UTC)
    private val now = clock.instant()
    private val day = LocalDate.now(clock)
    private val season = randomUUID()
    private val otherSeason = randomUUID()
    private val crop = randomUUID()
    private val variety = randomUUID()
    private val cycle = randomUUID()
    private val target = randomUUID()
    private val other = randomUUID()
    private val sale = SaleEntity(randomUUID(), cycle, 1, 1000, day, "  Текст  ", now, now)

    @Before
    fun setup() = runBlocking {
        val archive = SeasonEntity(
            season, "Архив", day.minusYears(1), day, SeasonStatus.ARCHIVED, null, now, now,
        )
        db.seasonDao().insert(archive)
        db.seasonDao().insert(archive.copy(id = otherSeason, name = "Лето", status = SeasonStatus.ACTIVE))
        db.cropDao().insert(CropEntity(crop, "Лён", now, now, "лён"))
        db.varietyDao().insert(VarietyEntity(variety, crop, "Мой", now, now, "мой"))
        val source = ProductionCycleEntity(cycle, season, crop, variety, 10, day, now, now)
        db.productionCycleDao().insert(source)
        db.productionCycleDao().insert(source.copy(id = target, varietyId = null, harvestCompletedOn = null))
    }

    @After
    fun close() = db.close()

    private suspend fun expectConstraint(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected SQLiteConstraintException")
        } catch (_: SQLiteConstraintException) {
            // Expected from the isolated FK or PK under test.
        }
    }

    @Test
    fun foreignKeysAndDuplicateIds() = runBlocking {
        assertFalse(dao.existsForCycle(cycle))
        expectConstraint { dao.insert(sale.copy(cycleId = randomUUID())) }
        assertNull(reader.findById(sale.id))
        assertEquals(1, dao.insert(sale))
        assertTrue(dao.existsForCycle(cycle))
        // No harvests or expenses reference this position.
        expectConstraint {
            db.openHelper.writableDatabase.execSQL(
                "DELETE FROM production_cycles WHERE id = ?", arrayOf(cycle.toString()),
            )
        }
        assertNotNull(db.productionCycleDao().findById(cycle))
        expectConstraint { dao.insert(sale.copy(weightGrams = 42, comment = null)) }
        val original = reader.findById(sale.id)!!
        assertEquals(1L, original.revision)
        assertEquals(1L, original.sale.weightGrams)
        assertEquals(sale.comment, original.sale.comment)
        val duplicate = sale.copy(id = randomUUID())
        assertEquals(1, dao.insert(duplicate))
        assertEquals(original.sale.copy(id = duplicate.id), reader.findById(duplicate.id)!!.sale)
        assertEquals(2, reader.observeByCycle(cycle).first().items.size)
    }

    @Test
    fun detailsOrderAndStockPresence() = runBlocking {
        val missing = randomUUID()
        assertNull(reader.findDetailsById(missing))
        assertNull(reader.observeDetailsById(missing).first())
        val empty = reader.readStock(setOf(missing, target))
        assertEquals(listOf(target), empty.cycles.map { it.id })
        assertEquals(mapOf(target to BigInteger.ZERO), empty.balances)
        assertTrue(reader.readStock(emptySet()).balances.isEmpty())

        db.productionCycleDao().insert(
            ProductionCycleEntity(other, otherSeason, crop, null, 20, null, now, now),
        )
        val a = sale.copy(id = UUID(0, 1))
        val b = a.copy(id = UUID(0, 2))
        val later = sale.copy(createdAt = now.plusNanos(1), updatedAt = now.plusNanos(1))
        val latest = later.copy(id = randomUUID(), cycleId = target, comment = null,
            createdAt = now.plusMillis(1), updatedAt = now.plusMillis(1))
        val earlier = latest.copy(id = randomUUID(), date = day.minusDays(1))
        val elsewhere = sale.copy(id = randomUUID(), cycleId = other)
        for (row in listOf(b, earlier, latest, elsewhere, a, later)) dao.insert(row)

        val details = reader.findDetailsById(a.id)!!
        assertEquals(details, reader.observeDetailsById(a.id).first())
        assertEquals(reader.findById(a.id), details.entry)
        assertEquals(1L, details.entry.revision)
        assertEquals(1L, details.entry.sale.amountKopecks)
        assertEquals(sale.comment, details.entry.sale.comment)
        with(details.source) {
            assertEquals(this@SaleDaoTest.cycle, cycle.id)
            assertEquals(day, cycle.harvestCompletedOn)
            assertEquals(crop, cycle.cropId)
            assertEquals("Лён", cropName)
            assertEquals(variety, cycle.varietyId)
            assertEquals("Мой", varietyName)
            assertEquals(season, cycle.seasonId)
            assertEquals("Архив", seasonName)
            assertEquals(SeasonStatus.ARCHIVED, seasonStatus)
        }
        val bySeason = reader.observeBySeason(season).first().items
        assertEquals(listOf(latest.id, later.id, a.id, b.id, earlier.id), bySeason.map { it.entry.sale.id })
        assertNull(bySeason.first().source.cycle.varietyId)
        assertNull(bySeason.first().source.varietyName)
        assertNull(bySeason.first().entry.sale.comment)
        assertEquals(listOf(later.id, a.id, b.id), reader.observeByCycle(cycle).first().items.map { it.entry.sale.id })
        assertEquals(elsewhere.id, reader.observeBySeason(otherSeason).first().items.single().entry.sale.id)
    }

    private suspend fun edit(row: SaleEntity, expected: Long) = dao.updateIfRevision(
        row.id, expected, row.cycleId, row.weightGrams, row.priceKopecksPerKg, row.date, row.comment, clock.instant(),
    )

    @Test
    fun conditionalWritesAndRevisionLimit() = runBlocking {
        val original = sale.copy(createdAt = now.minusSeconds(30))
        dao.insert(original)
        val changed = original.copy(cycleId = target, weightGrams = 100_500, priceKopecksPerKg = 2000,
            date = day.minusDays(1), comment = null)
        assertEquals(1, edit(changed, 1))
        val saved = reader.findById(original.id)!!
        assertEquals(2L, saved.revision)
        assertEquals(original.createdAt, saved.sale.createdAt)
        assertEquals(original.updatedAt, saved.sale.updatedAt)
        assertEquals(target, saved.sale.cycleId)
        assertEquals(changed.date, saved.sale.date)
        assertEquals(100_500L, saved.sale.weightGrams)
        assertEquals(201_000L, saved.sale.amountKopecks)
        assertNull(saved.sale.comment)
        assertEquals(0, edit(original, 1))
        assertEquals(0, dao.deleteIfRevision(original.id, 1))
        assertEquals(saved, reader.findById(original.id))
        assertEquals(1, dao.deleteIfRevision(original.id, 2))
        assertNull(reader.findById(original.id))

        dao.insert(original)
        db.openHelper.writableDatabase.execSQL(
            "UPDATE sales SET revision = ? WHERE id = ?", arrayOf<Any>(Long.MAX_VALUE - 1, original.id.toString()),
        )
        assertEquals(1, edit(changed, Long.MAX_VALUE - 1))
        val limit = reader.findById(original.id)!!
        assertEquals(Long.MAX_VALUE, limit.revision)
        assertEquals(0, edit(original, Long.MAX_VALUE))
        assertEquals(limit, reader.findById(original.id))
    }

    @Test
    fun exactTotalsAndAtomicTransfer() = runBlocking {
        val max = Long.MAX_VALUE
        val harvest = HarvestEntity(randomUUID(), cycle, max, day.minusDays(5), null, now, now)
        val movable = harvest.copy(id = randomUUID(), weightGrams = 100_500, date = day.minusDays(1))
        db.harvestDao().insert(harvest)
        db.harvestDao().insert(movable)
        db.harvestDao().insert(harvest.copy(id = randomUUID(), cycleId = target, weightGrams = 1))
        dao.insert(sale.copy(weightGrams = max, date = day.minusDays(3)))
        val transfer = sale.copy(id = randomUUID(), weightGrams = 1000)
        dao.insert(transfer)
        dao.insert(sale.copy(id = randomUUID(), cycleId = target, weightGrams = 500))
        val list = reader.observeBySeason(season).first()
        assertEquals(3, list.items.size)
        assertEquals(BigInteger("9223372036854777307"), list.totals.totalGrams)
        assertEquals(BigInteger("9223372036854777307"), list.totals.totalKopecks)

        val ids = setOf(cycle, target)
        val before = reader.readStock(ids)
        assertEquals(3, before.harvests.size)
        assertEquals(3, before.sales.size)
        assertEquals(mapOf(cycle to BigInteger.valueOf(99_500), target to BigInteger.valueOf(-499)), before.balances)
        withTimeout(15_000) {
            val balances = reader.observeStock(ids).map { it.balances }.distinctUntilChanged().produceIn(this)
            try {
                assertEquals(before.balances, balances.receive())
                db.withTransaction {
                    assertEquals(1, edit(transfer.copy(cycleId = target), 1))
                    val intermediate = reader.readStock(ids)
                    assertEquals(BigInteger.valueOf(-1499), intermediate.balances.getValue(target))
                    assertEquals(1, db.harvestDao().update(movable.copy(cycleId = target)))
                }
                val after = mapOf(cycle to BigInteger.ZERO, target to BigInteger.valueOf(99_001))
                assertEquals(after, balances.receive())
                assertEquals(after, reader.readStock(ids).balances)
                assertEquals(2L, reader.findById(transfer.id)!!.revision)
            } finally {
                balances.cancel()
            }
        }
        Unit
    }

    @Test
    fun observeEachStockTable() = runBlocking {
        withTimeout(15_000) {
            val balances = reader.observeStock(setOf(other)).map { it.balances }.distinctUntilChanged().produceIn(this)
            try {
                assertTrue(balances.receive().isEmpty())
                db.productionCycleDao().insert(
                    ProductionCycleEntity(other, otherSeason, crop, null, 20, null, now, now),
                )
                assertEquals(mapOf(other to BigInteger.ZERO), balances.receive())
                db.harvestDao().insert(HarvestEntity(randomUUID(), other, 1, day, null, now, now))
                assertEquals(mapOf(other to BigInteger.ONE), balances.receive())
                dao.insert(sale.copy(cycleId = other))
                assertEquals(mapOf(other to BigInteger.ZERO), balances.receive())
            } finally {
                balances.cancel()
            }
        }
        Unit
    }

    private suspend fun expectInvalidSale(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected sale data error")
        } catch (error: SaleDataException) {
            assertEquals(sale.id.toString(), error.saleId)
        }
    }

    @Test
    fun corruptSaleFailsReadsAndStock() = runBlocking {
        dao.insert(sale)
        dao.insert(sale.copy(id = randomUUID()))
        val sql = db.openHelper.writableDatabase
        for (fields in listOf(
            "weightGrams = 500, priceKopecksPerKg = 1",
            "weightGrams = 1, priceKopecksPerKg = 1000, revision = 0",
            "revision = 1.5",
        )) {
            sql.execSQL("UPDATE sales SET $fields WHERE id = ?", arrayOf(sale.id.toString()))
            expectInvalidSale { reader.findById(sale.id) }
            expectInvalidSale { reader.findDetailsById(sale.id) }
            expectInvalidSale { reader.observeDetailsById(sale.id).first() }
            expectInvalidSale { reader.observeByCycle(cycle).first() }
            expectInvalidSale { reader.observeBySeason(season).first() }
            expectInvalidSale { reader.readStock(setOf(cycle, target)) }
            expectInvalidSale { reader.observeStock(setOf(cycle, target)).first() }
            assertEquals(mapOf(target to BigInteger.ZERO), reader.readStock(setOf(target)).balances)
        }
    }
}
