package com.example.agroledger.data.repository

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.local.*
import com.example.agroledger.domain.model.ExpenseType
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HarvestMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val file = "harvest-${UUID.randomUUID()}.db"
    private val season = UUID.randomUUID()
    private val crop = UUID.randomUUID()
    private val variety = UUID.randomUUID()
    private val cycle = UUID.randomUUID()
    private val category = UUID.randomUUID()
    private val expense = UUID.randomUUID()
    private val day = LocalDate.of(2024, 2, 29)
    private val created = Instant.parse("2024-01-01T00:00:00.123456789Z")
    private val updated = created.plusSeconds(5)

    @get:Rule val helper = MigrationTestHelper(instrumentation, AgroLedgerDatabase::class.java)

    @After
    fun cleanup() {
        context.deleteDatabase(file)
    }

    private fun checkSchema(sql: SupportSQLiteDatabase, expectedVersion: Int) {
        assertEquals(expectedVersion, sql.version)
        sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        sql.query("SELECT * FROM harvests").use { assertFalse(it.moveToFirst()) }
        sql.query("PRAGMA index_info(index_harvests_cycleId_date)").use {
            val names = mutableListOf<String>()
            while (it.moveToNext()) names += it.getString(it.getColumnIndexOrThrow("name"))
            assertEquals(listOf("cycleId", "date"), names)
        }
    }

    private suspend fun open(block: suspend (AgroLedgerDatabase) -> Unit) {
        val db = Room.databaseBuilder(context, AgroLedgerDatabase::class.java, file)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .addCallback(catalogCallback)
            .build()
        try {
            checkSchema(db.openHelper.writableDatabase, expectedVersion = 5)
            block(db)
        } finally {
            db.close()
        }
    }

    private fun addSeason(sql: SupportSQLiteDatabase) {
        sql.execSQL(
            """INSERT INTO seasons(id,name,startDate,endDate,status,description,createdAt,updatedAt)
                VALUES(?,'Весна',?,?,'ARCHIVED','Описание',?,?)""",
            arrayOf<Any>(season.toString(), day.minusMonths(1).toEpochDay(), day.toEpochDay(),
                created.toString(), updated.toString()),
        )
    }

    private fun addCycle(sql: SupportSQLiteDatabase) {
        sql.execSQL("INSERT INTO crops(id,name,normalizedName,createdAt,updatedAt) VALUES(?,'Лён','лён',?,?)",
            arrayOf(crop.toString(), created.toString(), updated.toString()))
        sql.execSQL(
            "INSERT INTO varieties(id,cropId,name,normalizedName,createdAt,updatedAt) VALUES(?,?,'Мой','мой',?,?)",
            arrayOf(variety.toString(), crop.toString(), created.toString(), updated.toString()),
        )
        sql.execSQL(
            """INSERT INTO production_cycles(id,seasonId,cropId,varietyId,areaSquareMeters,
                harvestCompletedOn,createdAt,updatedAt) VALUES(?,?,?,?,?,?,?,?)""",
            arrayOf<Any>(cycle.toString(), season.toString(), crop.toString(), variety.toString(),
                Long.MAX_VALUE, day.toEpochDay(), created.toString(), updated.toString()),
        )
    }

    private fun snapshot(sql: SupportSQLiteDatabase) = listOf(
        "seasons", "crops", "varieties", "production_cycles", "expense_categories", "expenses",
    ).associateWith { table ->
        sql.query("SELECT * FROM $table ORDER BY id").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(cursor.columnNames.associateWith { cursor.getString(cursor.getColumnIndexOrThrow(it)) })
                }
            }
        }
    }

    @Test
    fun freshV5HasEmptyHarvestTableAndOriginalCatalogs() = runBlocking {
        open { db ->
            assertEquals(30, db.cropDao().observeCrops().first().size)
            assertEquals(10, db.expenseCategoryDao().observeCategories().first().size)
            db.openHelper.readableDatabase.query("SELECT id FROM varieties").use { assertEquals(20, it.count) }
        }
    }

    @Test
    fun v3PreservesEveryColumnOfAllSixTablesAndDoesNotReseedOnReopen() = runBlocking {
        val before = helper.createDatabase(file, 3).use { sql ->
            addSeason(sql)
            addCycle(sql)
            val fuel = UUID.nameUUIDFromBytes("agroledger/v3/expense-category/Топливо".toByteArray())
            for ((key, name) in listOf(category to "Своя", fuel to "Дизель")) {
                sql.execSQL(
                    "INSERT INTO expense_categories(id,name,normalizedName,createdAt,updatedAt) VALUES(?,?,?,?,?)",
                    arrayOf(key.toString(), name, name.lowercase(), created.toString(), updated.toString()),
                )
            }
            sql.execSQL(
                """INSERT INTO expenses(id,cycleId,categoryId,type,amountKopecks,date,comment,createdAt,updatedAt)
                    VALUES(?,?,?,'SELLING',?,?,'  Текст  ',?,?)""",
                arrayOf<Any>(expense.toString(), cycle.toString(), category.toString(), Long.MAX_VALUE,
                    day.toEpochDay(), created.toString(), updated.toString()),
            )
            snapshot(sql)
        }
        helper.runMigrationsAndValidate(file, 4, true, MIGRATION_3_4).use { sql ->
            checkSchema(sql, expectedVersion = 4)
            assertEquals(before, snapshot(sql))
        }
        repeat(2) {
            open { db ->
                assertEquals(before, snapshot(db.openHelper.readableDatabase))
                assertEquals(ExpenseEntity(expense, cycle, category, ExpenseType.SELLING, Long.MAX_VALUE,
                    day, "  Текст  ", created, updated), db.expenseDao().findById(expense))
                val snapshot = HarvestRepositoryImpl(db) { java.time.Clock.systemUTC() }
                    .observeCycleSnapshot(cycle).first()!!
                assertEquals(day, snapshot.harvestCompletedOn)
                assertTrue(snapshot.harvests.items.isEmpty())
            }
        }
    }

    @Test
    fun v2ThroughV3KeepsCustomCycleAndSeedsOnlyExpenseCategories() = runBlocking {
        helper.createDatabase(file, 2).use { sql ->
            addSeason(sql)
            addCycle(sql)
        }
        helper.runMigrationsAndValidate(file, 4, true, MIGRATION_2_3, MIGRATION_3_4)
            .use { checkSchema(it, expectedVersion = 4) }
        open { db ->
            assertEquals(10, db.expenseCategoryDao().observeCategories().first().size)
            assertEquals(crop, db.cropDao().observeCrops().first().single().id)
            assertEquals(ProductionCycleEntity(cycle, season, crop, variety, Long.MAX_VALUE, day, created, updated),
                db.productionCycleDao().findById(cycle))
        }
    }

    @Test
    fun v1ThroughV2AndV3KeepsSeasonAndSeedsBothCatalogsOnce() = runBlocking {
        helper.createDatabase(file, 1).use { addSeason(it) }
        helper.runMigrationsAndValidate(file, 4, true, MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
            .use { checkSchema(it, expectedVersion = 4) }
        open { db ->
            assertEquals(updated, db.seasonDao().findById(season)!!.updatedAt)
            assertEquals(30, db.cropDao().observeCrops().first().size)
            assertEquals(10, db.expenseCategoryDao().observeCategories().first().size)
        }
    }
}
