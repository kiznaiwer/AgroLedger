package com.example.agroledger.data.local

import android.database.Cursor
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.domain.model.SeasonStatus
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SaleMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val file = "sale-migration-${UUID.randomUUID()}.db"
    private val migrations = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
    private val season = UUID.randomUUID()
    private val crop = UUID.randomUUID()
    private val variety = UUID.randomUUID()
    private val cycle = UUID.randomUUID()
    private val category = UUID.randomUUID()
    private val day = LocalDate.of(2024, 2, 29)
    private val created = Instant.parse("2024-01-01T00:00:00.123456789Z")
    private val updated = created.plusSeconds(5)
    private val oldTables = listOf(
        "seasons", "crops", "varieties", "production_cycles", "expense_categories", "expenses", "harvests",
    )

    @get:Rule val helper = MigrationTestHelper(instrumentation, AgroLedgerDatabase::class.java)

    @After
    fun cleanup() {
        context.deleteDatabase(file)
    }

    private suspend fun open(block: suspend (AgroLedgerDatabase) -> Unit) {
        val db = Room.databaseBuilder(context, AgroLedgerDatabase::class.java, file)
            .addMigrations(*migrations)
            .addCallback(catalogCallback)
            .build()
        try {
            checkV5(db.openHelper.writableDatabase)
            block(db)
        } finally {
            db.close()
        }
    }

    private fun checkV5(sql: SupportSQLiteDatabase) {
        assertEquals(5, sql.version)
        sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        sql.query("SELECT * FROM sales").use { assertFalse(it.moveToFirst()) }
        sql.query("PRAGMA foreign_key_list(sales)").use {
            assertTrue(it.moveToFirst())
            assertEquals("production_cycles", it.getString(it.getColumnIndexOrThrow("table")))
            assertEquals("cycleId", it.getString(it.getColumnIndexOrThrow("from")))
            assertEquals("id", it.getString(it.getColumnIndexOrThrow("to")))
            assertEquals("RESTRICT", it.getString(it.getColumnIndexOrThrow("on_update")))
            assertEquals("RESTRICT", it.getString(it.getColumnIndexOrThrow("on_delete")))
            assertFalse(it.moveToNext())
        }
        sql.query("PRAGMA index_list(sales)").use {
            val indices = mutableMapOf<String, Int>()
            while (it.moveToNext()) {
                if (it.getString(it.getColumnIndexOrThrow("origin")) == "c") {
                    indices[it.getString(it.getColumnIndexOrThrow("name"))] = it.getInt(it.getColumnIndexOrThrow("unique"))
                }
            }
            assertEquals(mapOf("index_sales_cycleId_date" to 0), indices)
        }
        sql.query("PRAGMA index_info(index_sales_cycleId_date)").use {
            val columns = mutableListOf<String>()
            while (it.moveToNext()) columns += it.getString(it.getColumnIndexOrThrow("name"))
            assertEquals(listOf("cycleId", "date"), columns)
        }
        sql.query("PRAGMA table_info(sales)").use {
            var found = false
            while (it.moveToNext()) {
                if (it.getString(it.getColumnIndexOrThrow("name")) != "revision") continue
                found = true
                assertEquals("INTEGER", it.getString(it.getColumnIndexOrThrow("type")))
                assertEquals(1, it.getInt(it.getColumnIndexOrThrow("notnull")))
                assertTrue(it.isNull(it.getColumnIndexOrThrow("dflt_value")))
            }
            assertTrue(found)
        }
    }

    private fun snapshot(sql: SupportSQLiteDatabase, tables: Collection<String> = oldTables):
        Map<String, List<Map<String, Any?>>> =
        tables.associateWith { table ->
            sql.query("SELECT * FROM $table ORDER BY id").use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(cursor.columnNames.associateWith { column ->
                            val index = cursor.getColumnIndexOrThrow(column)
                            when (cursor.getType(index)) {
                                Cursor.FIELD_TYPE_NULL -> null
                                Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                                Cursor.FIELD_TYPE_STRING -> cursor.getString(index)
                                else -> error("Unexpected storage in $table.$column")
                            }
                        })
                    }
                }
            }
        }

    @Test
    fun freshV5AndReopen() = runBlocking {
        var initial = emptyMap<String, List<Map<String, Any?>>>()
        open { db ->
            initial = snapshot(db.openHelper.readableDatabase)
            assertEquals(30, initial.getValue("crops").size)
            assertEquals(20, initial.getValue("varieties").size)
            assertEquals(10, initial.getValue("expense_categories").size)
            for (table in listOf("seasons", "production_cycles", "expenses", "harvests")) {
                assertTrue(initial.getValue(table).isEmpty())
            }
        }
        open { db -> assertEquals(initial, snapshot(db.openHelper.readableDatabase)) }
    }

    private fun populate(sql: SupportSQLiteDatabase, version: Int) {
        val start = day.minusMonths(1).toEpochDay()
        val end = day.toEpochDay()
        val first = created.toString()
        val last = updated.toString()
        sql.execSQL(
            """INSERT INTO seasons(id,name,startDate,endDate,status,description,createdAt,updatedAt)
                VALUES(?,'Архив',?,?,'ARCHIVED',NULL,?,?)""",
            arrayOf<Any>(season.toString(), start, end, first, last),
        )
        if (version < 2) return
        sql.execSQL(
            "INSERT INTO crops(id,name,normalizedName,createdAt,updatedAt) VALUES(?,'Лён','лён',?,?)",
            arrayOf(crop.toString(), first, last),
        )
        sql.execSQL(
            "INSERT INTO varieties(id,cropId,name,normalizedName,createdAt,updatedAt) VALUES(?,?,'Мой','мой',?,?)",
            arrayOf(variety.toString(), crop.toString(), first, last),
        )
        sql.execSQL(
            """INSERT INTO production_cycles(id,seasonId,cropId,varietyId,areaSquareMeters,
                harvestCompletedOn,createdAt,updatedAt) VALUES(?,?,?,?,?,?,?,?)""",
            arrayOf<Any>(cycle.toString(), season.toString(), crop.toString(), variety.toString(), Long.MAX_VALUE,
                end, first, last),
        )
        if (version < 3) return
        sql.execSQL(
            "INSERT INTO expense_categories(id,name,normalizedName,createdAt,updatedAt) VALUES(?,'Своя','своя',?,?)",
            arrayOf(category.toString(), first, last),
        )
        sql.execSQL(
            """INSERT INTO expenses(id,cycleId,categoryId,type,amountKopecks,date,comment,createdAt,updatedAt)
                VALUES(?,?,?,'SELLING',?,?,'  Текст  ',?,?)""",
            arrayOf<Any>(UUID.randomUUID().toString(), cycle.toString(), category.toString(), Long.MAX_VALUE,
                end, first, last),
        )
        if (version < 4) return
        for ((grams, comment) in listOf(1L to null, 100_500L to "  Сбор  ")) {
            sql.execSQL(
                """INSERT INTO harvests(id,cycleId,weightGrams,date,comment,createdAt,updatedAt)
                    VALUES(?,?,?,?,?,?,?)""",
                arrayOf<Any?>(UUID.randomUUID().toString(), cycle.toString(), grams,
                    if (grams == 1L) start else end, comment, first, last),
            )
        }
    }

    private fun upgrade(version: Int) {
        val tables = oldTables.take(when (version) {
            1 -> 1
            2 -> 4
            3 -> 6
            4 -> 7
            else -> error("Unexpected starting version")
        })
        val before = helper.createDatabase(file, version).use { sql ->
            populate(sql, version)
            snapshot(sql, tables)
        }
        assertTrue(before.values.all { it.isNotEmpty() })
        helper.runMigrationsAndValidate(file, 5, true, *migrations.drop(version - 1).toTypedArray()).use { sql ->
            checkV5(sql)
            assertEquals(before, snapshot(sql, tables))
        }
        runBlocking {
            repeat(2) {
                open { db ->
                    val after = snapshot(db.openHelper.readableDatabase)
                    assertEquals(before, after.filterKeys { it in tables })
                    assertEquals(if (version == 1) 30 else 1, after.getValue("crops").size)
                    assertEquals(if (version == 1) 20 else 1, after.getValue("varieties").size)
                    assertEquals(if (version < 3) 10 else 1, after.getValue("expense_categories").size)
                    assertEquals(SeasonStatus.ARCHIVED, db.seasonDao().findById(season)!!.status)
                    if (version == 4) {
                        val stock = SaleReader(db).readStock(setOf(cycle))
                        assertEquals(day, stock.cycles.single().harvestCompletedOn)
                        assertEquals(listOf(1L, 100_500L), stock.harvests.sortedBy { it.date }.map { it.weightGrams })
                        assertEquals(mapOf(cycle to BigInteger.valueOf(100_501)), stock.balances)
                        assertTrue(stock.sales.isEmpty())
                    } else {
                        assertTrue(after.getValue("harvests").isEmpty())
                    }
                }
            }
        }
    }

    @Test fun v4PreservesAllColumnsAndBalances() = upgrade(4)
    @Test fun upgradeFromV1() = upgrade(1)
    @Test fun upgradeFromV2() = upgrade(2)
    @Test fun upgradeFromV3() = upgrade(3)
}
