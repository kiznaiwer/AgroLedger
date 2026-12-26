package com.example.agroledger.data.repository

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.local.*
import com.example.agroledger.domain.model.SeasonStatus
import com.example.agroledger.domain.repository.CategoryResult
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpenseMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val file = "expense-test-${UUID.randomUUID()}.db"

    @get:Rule val helper = MigrationTestHelper(instrumentation, AgroLedgerDatabase::class.java)

    @After
    fun cleanup() {
        context.deleteDatabase(file)
    }

    private val expected = listOf(
        "Посадочный материал", "Удобрения", "Средства защиты растений", "Топливо",
        "Услуги техники", "Оплата труда", "Упаковка", "Транспортировка", "Торговые расходы", "Прочее",
    ).associateWith { UUID.nameUUIDFromBytes("agroledger/v3/expense-category/$it".toByteArray()) }

    private suspend fun open(block: suspend (AgroLedgerDatabase) -> Unit) {
        val db = Room.databaseBuilder(context, AgroLedgerDatabase::class.java, file)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .addCallback(catalogCallback)
            .build()
        try {
            val sql = db.openHelper.writableDatabase
            assertEquals(5, sql.version)
            sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            block(db)
        } finally {
            db.close()
        }
    }

    private suspend fun verifySeed(db: AgroLedgerDatabase) {
        val categories = db.expenseCategoryDao().observeCategories().first()
        assertEquals(10, categories.size)
        assertEquals(expected, categories.associate { it.name to it.id })
        assertTrue(categories.all { it.normalizedName == it.name.lowercase() && it.createdAt == it.updatedAt })
        db.openHelper.readableDatabase.query("SELECT id FROM expenses").use { assertFalse(it.moveToFirst()) }
    }

    @Test
    fun freshInstallAndReopenPreserveRenamedAndCustomCategories() = runBlocking {
        val fuel = expected.getValue("Топливо")
        val custom = UUID.randomUUID()
        var saved = emptyList<ExpenseCategoryEntity>()
        open { db ->
            verifySeed(db)
            assertEquals(30, db.cropDao().observeCrops().first().size)
            val repo = ExpenseCategoryRepositoryImpl(db)
            assertTrue(repo.update(fuel, "Дизель") is CategoryResult.Success)
            assertTrue(repo.create(custom, "Мойка") is CategoryResult.Success)
            saved = db.expenseCategoryDao().observeCategories().first()
            assertEquals(11, saved.size)
        }
        open { db ->
            assertEquals(saved, db.expenseCategoryDao().observeCategories().first())
            assertEquals("Дизель", db.expenseCategoryDao().findById(fuel)!!.name)
            assertEquals("Мойка", db.expenseCategoryDao().findById(custom)!!.name)
        }
    }

    private val created = Instant.parse("2024-01-01T00:00:00.123456789Z")
    private val updated = created.plusSeconds(5)
    private val day = LocalDate.of(2024, 2, 29)
    private val season = SeasonEntity(
        UUID.randomUUID(), "Весна", day, day.plusMonths(4), SeasonStatus.ARCHIVED, "Описание", created, updated,
    )

    private fun startAt(version: Int, populate: (SupportSQLiteDatabase) -> Unit = {}) {
        helper.createDatabase(file, version).use { sql ->
            sql.execSQL(
                "INSERT INTO seasons(id,name,startDate,endDate,status,description,createdAt,updatedAt) VALUES(?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(season.id.toString(), season.name, day.toEpochDay(), season.endDate!!.toEpochDay(),
                    season.status.name, season.description, created.toString(), updated.toString()),
            )
            populate(sql)
        }
    }

    @Test
    fun v1ThroughV2ToV3PreservesSeasonAndBothCatalogs() = runBlocking {
        startAt(1)
        helper.runMigrationsAndValidate(file, 3, true, MIGRATION_1_2, MIGRATION_2_3).close()
        open { db ->
            verifySeed(db)
            assertEquals(season, db.seasonDao().findById(season.id))
            assertEquals(30, db.cropDao().observeCrops().first().size)
            db.openHelper.readableDatabase.query("SELECT count(*) FROM varieties").use {
                assertTrue(it.moveToFirst())
                assertEquals(20, it.getInt(0))
            }
        }
    }

    @Test
    fun v2PreservesAllFourTablesAndMetadataWithoutReseedingCrops() = runBlocking {
        val crop = CropEntity(UUID.randomUUID(), "Лён", created, updated, "лён")
        val variety = VarietyEntity(UUID.randomUUID(), crop.id, "Свой", created, updated, "свой")
        val cycle = ProductionCycleEntity(
            UUID.randomUUID(), season.id, crop.id, variety.id, Long.MAX_VALUE, day, created, updated,
        )
        startAt(2) { sql ->
            sql.execSQL(
                "INSERT INTO crops(id,name,createdAt,updatedAt,normalizedName) VALUES(?,?,?,?,?)",
                arrayOf(crop.id.toString(), crop.name, created.toString(), updated.toString(), crop.normalizedName),
            )
            sql.execSQL(
                "INSERT INTO varieties(id,cropId,name,createdAt,updatedAt,normalizedName) VALUES(?,?,?,?,?,?)",
                arrayOf(variety.id.toString(), crop.id.toString(), variety.name, created.toString(),
                    updated.toString(), variety.normalizedName),
            )
            sql.execSQL(
                """INSERT INTO production_cycles(id,seasonId,cropId,varietyId,areaSquareMeters,
                    harvestCompletedOn,createdAt,updatedAt) VALUES(?,?,?,?,?,?,?,?)""",
                arrayOf<Any>(cycle.id.toString(), season.id.toString(), crop.id.toString(), variety.id.toString(),
                    cycle.areaSquareMeters, day.toEpochDay(), created.toString(), updated.toString()),
            )
        }
        helper.runMigrationsAndValidate(file, 3, true, MIGRATION_2_3).close()
        open { db ->
            verifySeed(db)
            assertEquals(season, db.seasonDao().findById(season.id))
            assertEquals(listOf(crop), db.cropDao().observeCrops().first())
            assertEquals(variety, db.varietyDao().findById(variety.id))
            assertEquals(cycle, db.productionCycleDao().findById(cycle.id))
        }
    }
}
