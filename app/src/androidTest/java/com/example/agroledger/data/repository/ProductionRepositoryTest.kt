package com.example.agroledger.data.repository

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.ProductionCycleEntity
import com.example.agroledger.domain.model.SeasonStatus.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.repository.ProductionFailure.*
import com.example.agroledger.domain.repository.ProductionResult.*
import java.time.Instant
import java.time.LocalDate
import java.util.UUID.randomUUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProductionRepositoryTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, AgroLedgerDatabase::class.java,
    ).build()
    private val crops = CropRepositoryImpl(db)
    private val varieties = VarietyRepositoryImpl(db)
    private val cycles = ProductionCycleRepositoryImpl(db)
    private val seasons = SeasonRepositoryImpl(db)
    private val season = randomUUID()
    private val other = randomUUID()
    private val crop = randomUUID()
    private val second = randomUUID()
    private val variety = randomUUID()
    private val id = randomUUID()

    private fun <T> ProductionResult<T>.value() = (this as Success<T>).value

    @Before
    fun setup() = runBlocking {
        for (key in listOf(season, other)) {
            seasons.create(key, "Весна", LocalDate.now(), null, null)
        }
        crops.create(crop, "  Лук ").value()
        crops.create(second, "Томат").value()
        varieties.create(variety, crop, "А").value()
        Unit
    }

    @After
    fun close() = db.close()

    @Test
    fun replayAfterSeasonClosureKeepsOriginalMetadata() = runBlocking {
        val original = cycles.create(id, season, crop, variety, 1525).value()
        assertTrue(seasons.complete(season) is SeasonMutationResult.Success)
        assertTrue(seasons.archive(season) is SeasonMutationResult.Success)
        assertEquals(original, cycles.create(id, season, crop, variety, 1525).value())
        assertEquals(listOf(original), cycles.observeProductionCycles(season).first())
    }

    @Test
    fun replayAndConflicts() = runBlocking {
        assertEquals(crops.observeCropById(crop).first(), crops.create(crop, "Лук").value())
        assertEquals(Failure(UUID_CONFLICT), crops.create(crop, "ЛУК"))
        assertEquals(varieties.observeVarietyById(variety).first(), varieties.create(variety, crop, "А").value())
        assertEquals(Failure(UUID_CONFLICT), varieties.create(variety, second, "А"))
        val row = cycles.create(id, season, crop, null, 0).value()
        assertNull(row.harvestCompletedOn)
        assertEquals(row, cycles.create(id, season, crop, null, 0).value())
        assertEquals(Failure(UUID_CONFLICT), cycles.create(id, season, crop, null, 1))
        assertEquals(row, cycles.observeProductionCycleById(id).first())
    }

    @Test
    fun catalogScopeAndValidation() = runBlocking {
        assertEquals(Invalid(ProductionFieldError.NAME_BLANK), crops.update(crop, " "))
        assertEquals(Invalid(ProductionFieldError.NAME_BLANK), varieties.create(randomUUID(), crop, "\t"))
        assertEquals(Failure(DUPLICATE_NAME), crops.create(randomUUID(), " лУк "))
        assertEquals(Failure(DUPLICATE_NAME), crops.update(second, "ЛУК"))
        assertEquals(Failure(DUPLICATE_NAME), varieties.create(randomUUID(), crop, "а"))
        val another = varieties.create(randomUUID(), crop, "Б").value()
        assertEquals(Failure(DUPLICATE_NAME), varieties.update(another.id, "А"))
        assertEquals(second, varieties.create(randomUUID(), second, "А").value().cropId)
        assertEquals(2, varieties.observeVarieties(crop).first().size)
        assertEquals("а", varieties.update(variety, "а").value().name)
        assertEquals("лук", crops.update(crop, "лук").value().name)
    }

    @Test
    fun liveJoinAndListsFollowRenames() = runBlocking {
        withTimeout(10000) {
            val names = crops.observeCrops().produceIn(this)
            val sorts = varieties.observeVarieties(crop).produceIn(this)
            val details = cycles.observeDetails(season).produceIn(this)
            try {
                val before = names.receive().single { it.id == crop }
                val sort = sorts.receive().single()
                assertTrue(details.receive().isEmpty())
                val row = cycles.create(id, season, crop, variety, 10).value()
                assertEquals(row, details.receive().single().cycle)
                val renamed = crops.update(crop, "Лук  зелёный").value()
                assertEquals(before.createdAt, renamed.createdAt)
                assertEquals(renamed, names.receive().single { it.id == crop })
                assertEquals("Лук зелёный", details.receive().single().cropName)
                val changed = varieties.update(variety, "В").value()
                assertEquals(sort.createdAt, changed.createdAt)
                assertEquals(changed, sorts.receive().single())
                val latest = details.receive().single()
                assertEquals(row, latest.cycle)
                assertEquals("В", latest.varietyName)
                assertEquals(ACTIVE, latest.seasonStatus)
                assertEquals("Весна", latest.seasonName)
                assertEquals(latest, cycles.observeDetailsById(id).first())
            } finally {
                names.cancel()
                sorts.cancel()
                details.cancel()
            }
        }
    }

    @Test
    fun invalidReferencesAndArea() = runBlocking {
        val missing = randomUUID()
        assertEquals(Failure(CROP_NOT_FOUND), varieties.create(id, missing, "В"))
        assertEquals(Failure(CROP_NOT_FOUND), cycles.create(id, season, missing, null, 0))
        assertEquals(Failure(SEASON_NOT_FOUND), cycles.create(id, missing, crop, null, 0))
        assertEquals(Failure(VARIETY_NOT_FOUND), cycles.create(id, season, crop, missing, 0))
        assertEquals(Failure(WRONG_CROP), cycles.create(id, season, second, variety, 0))
        assertEquals(Invalid(ProductionFieldError.NEGATIVE_AREA), cycles.create(id, season, crop, null, -1))
        assertNull(cycles.observeProductionCycleById(id).first())
    }

    @Test
    fun duplicateChecksExcludeSelfAndRejectMovesToOccupiedSlots() = runBlocking {
        val plain = cycles.create(id, season, crop, null, 0).value()
        assertNull(cycles.observeDetailsById(id).first()!!.varietyName)
        val sorted = cycles.create(randomUUID(), season, crop, variety, 1).value()
        for (v in listOf(null, variety)) {
            assertEquals(Failure(DUPLICATE_CYCLE), cycles.create(randomUUID(), season, crop, v, 3))
        }
        assertEquals(Failure(DUPLICATE_CYCLE), cycles.update(id, season, crop, variety, 3))
        assertEquals(Failure(DUPLICATE_CYCLE), cycles.update(sorted.id, season, crop, null, 3))
        assertEquals(Invalid(ProductionFieldError.NEGATIVE_AREA), cycles.update(id, season, crop, null, -1))
        assertEquals(plain, cycles.observeProductionCycleById(id).first())
        assertEquals(sorted, cycles.observeProductionCycleById(sorted.id).first())
        assertEquals(plain.createdAt, cycles.update(id, season, crop, null, Long.MAX_VALUE).value().createdAt)
        assertEquals(2L, cycles.update(sorted.id, season, crop, variety, 2).value().areaSquareMeters)
        assertEquals(second, cycles.update(sorted.id, other, second, null, 2).value().cropId)
        assertEquals(id, cycles.observeProductionCycles(season).first().single().id)
    }

    private suspend fun race(reason: ProductionFailure, write: suspend () -> ProductionResult<*>) =
        coroutineScope {
            val start = CompletableDeferred<Unit>()
            val jobs = List(2) {
                async(Dispatchers.IO) {
                    start.await()
                    write()
                }
            }
            start.complete(Unit)
            val results = jobs.awaitAll()
            assertEquals(1, results.count { it is Success<*> })
            assertEquals(1, results.count { it == Failure(reason) })
        }

    @Test
    fun concurrentWrites() = runBlocking {
        race(DUPLICATE_NAME) { crops.create(randomUUID(), "Горох") }
        race(DUPLICATE_NAME) { varieties.create(randomUUID(), crop, "С") }
        for (v in listOf(null, variety)) {
            race(DUPLICATE_CYCLE) { cycles.create(randomUUID(), season, crop, v, 0) }
        }
        assertEquals(2, cycles.observeProductionCycles(season).first().size)
    }

    @Test
    fun completedHarvestAllowsOnlyArea() = runBlocking {
        cycles.create(id, season, crop, variety, 0).value()
        val dao = db.productionCycleDao()
        val old = dao.findById(id)!!.copy(harvestCompletedOn = LocalDate.now())
        dao.update(old)
        assertEquals(Failure(HARVEST_COMPLETED), cycles.update(id, other, crop, variety, 2))
        assertEquals(Failure(HARVEST_COMPLETED), cycles.update(id, season, crop, null, 2))
        assertEquals(Failure(HARVEST_COMPLETED), cycles.update(id, season, second, null, 2))
        assertEquals(old, dao.findById(id))
        val updated = cycles.update(id, season, crop, variety, 2).value()
        assertEquals(old.harvestCompletedOn, updated.harvestCompletedOn)
        assertEquals(old.createdAt, updated.createdAt)
        assertTrue(updated.updatedAt >= old.updatedAt)
        assertEquals(2L, updated.areaSquareMeters)
    }

    @Test
    fun confirmationsArePerWriteAndRecheckedForBothSeasons() = runBlocking {
        seasons.complete(season)
        seasons.complete(other)
        val done = SeasonConfirmation(season, COMPLETED)
        val archived = SeasonConfirmation(season, ARCHIVED)
        val target = SeasonConfirmation(other, COMPLETED)
        for ((key, token) in listOf(id to done, randomUUID() to archived)) {
            val v = if (key == id) null else variety
            assertEquals(ConfirmationRequired(setOf(token)), cycles.create(key, season, crop, v, 1))
            cycles.create(key, season, crop, v, 1, setOf(token)).value()
            assertEquals(ConfirmationRequired(setOf(token)), cycles.update(key, season, crop, v, 2))
            cycles.update(key, season, crop, v, 2, setOf(token)).value()
            if (key == id) seasons.archive(season)
        }
        assertEquals(ConfirmationRequired(setOf(archived)), cycles.update(id, season, crop, null, 3, setOf(done)))
        assertEquals(ConfirmationRequired(setOf(archived, target)), cycles.update(id, other, crop, null, 3))
        assertEquals(ConfirmationRequired(setOf(target)), cycles.update(id, other, crop, null, 3, setOf(archived)))
        assertEquals(2L, cycles.observeProductionCycleById(id).first()!!.areaSquareMeters)
        assertEquals(other, cycles.update(id, other, crop, null, 3, setOf(archived, target)).value().seasonId)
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
    fun sqliteForeignKeysUniqueIndicesAndRestrict() = runBlocking {
        val dao = db.productionCycleDao()
        val now = Instant.now()
        val row = ProductionCycleEntity(id, season, crop, variety, 1, null, now, now)
        constraint { dao.insert(row.copy(cropId = second)) }
        constraint { dao.insert(row.copy(cropId = randomUUID(), varietyId = null)) }
        constraint { dao.insert(row.copy(seasonId = randomUUID())) }
        constraint { dao.insert(row.copy(varietyId = randomUUID())) }
        constraint { db.cropDao().insert(db.cropDao().findById(crop)!!.copy(id = randomUUID())) }
        val sort = db.varietyDao().findById(variety)!!
        constraint { db.varietyDao().insert(sort.copy(id = randomUUID())) }
        constraint { db.varietyDao().insert(sort.copy(id = randomUUID(), cropId = randomUUID())) }
        dao.insert(row)
        constraint { dao.insert(row.copy(id = randomUUID())) }
        repeat(2) { dao.insert(row.copy(id = randomUUID(), cropId = second, varietyId = null)) }
        assertEquals(3, cycles.observeProductionCycles(season).first().size)
        val sql = db.openHelper.writableDatabase
        for ((table, key) in listOf("seasons" to season, "crops" to crop, "crops" to second, "varieties" to variety)) {
            constraint { sql.execSQL("DELETE FROM $table WHERE id = ?", arrayOf(key.toString())) }
            constraint { sql.execSQL("UPDATE $table SET id = ? WHERE id = ?", arrayOf(randomUUID().toString(), key.toString())) }
        }
    }

    @Test
    fun failedTransactionRollsBackEarlierWrite() = runBlocking {
        constraint {
            db.withTransaction {
                crops.update(crop, "Изменено").value()
                val now = Instant.now()
                db.productionCycleDao().insert(ProductionCycleEntity(id, season, second, variety, 0, null, now, now))
            }
        }
        assertEquals("Лук", crops.observeCropById(crop).first()!!.name)
        assertNull(cycles.observeProductionCycleById(id).first())
    }
}
