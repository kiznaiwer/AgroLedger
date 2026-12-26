package com.example.agroledger.data.repository

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.MIGRATION_1_2
import com.example.agroledger.data.local.MIGRATION_2_3
import com.example.agroledger.data.local.MIGRATION_3_4
import com.example.agroledger.data.local.MIGRATION_4_5
import com.example.agroledger.data.local.catalogCallback
import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.model.SeasonStatus
import com.example.agroledger.domain.repository.ProductionResult.Success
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
class ProductionMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val upgrade = "upgrade-${UUID.randomUUID()}.db"
    private val clean = "clean-${UUID.randomUUID()}.db"

    @get:Rule
    val helper = MigrationTestHelper(instrumentation, AgroLedgerDatabase::class.java)

    @After
    fun cleanup() {
        context.deleteDatabase(upgrade)
        context.deleteDatabase(clean)
    }

    private suspend fun <T> open(name: String, block: suspend (AgroLedgerDatabase) -> T): T {
        val db = Room.databaseBuilder(context, AgroLedgerDatabase::class.java, name)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .addCallback(catalogCallback)
            .build()
        return try {
            block(db)
        } finally {
            db.close()
        }
    }

    private suspend fun snapshot(db: AgroLedgerDatabase): Map<String, UUID> {
        val crops = CropRepositoryImpl(db).observeCrops().first()
        val varieties = VarietyRepositoryImpl(db)
        val rows = mutableMapOf<String, UUID>()
        for (crop in crops) {
            rows[crop.name] = crop.id
            for (sort in varieties.observeVarieties(crop.id).first()) {
                rows["${crop.name}/${sort.name}"] = sort.id
            }
        }
        return rows
    }

    @Test
    fun migrationPreservesEverySeasonAndMatchesCleanInstall() = runBlocking {
        val start = LocalDate.of(2024, 2, 29)
        val created = Instant.parse("2024-01-01T00:00:00.123456789Z")
        val expected = SeasonStatus.entries.mapIndexed { i, status ->
            Season(
                UUID.randomUUID(), "Сезон $i", start.plusDays(i.toLong()),
                if (i == 0) null else start.plusMonths(3), status,
                if (i == 1) null else "Описание $i", created, created.plusSeconds(5),
            )
        }
        helper.createDatabase(upgrade, 1).use { sql ->
            for (s in expected) {
                sql.execSQL(
                    "INSERT INTO seasons(id,name,startDate,endDate,status,description,createdAt,updatedAt) " +
                        "VALUES(?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(s.id.toString(), s.name, s.startDate.toEpochDay(), s.endDate?.toEpochDay(),
                        s.status.name, s.description, s.createdAt.toString(), s.updatedAt.toString()),
                )
            }
        }
        helper.runMigrationsAndValidate(upgrade, 2, true, MIGRATION_1_2).use { sql ->
            sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            sql.query("SELECT COUNT(*) FROM production_cycles").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
        val initial = open(clean) { db ->
            assertTrue(db.seasonDao().observeSeasons().first().isEmpty())
            snapshot(db)
        }
        assertEquals(30, initial.keys.count { '/' !in it })
        assertEquals(50, initial.values.toSet().size)
        assertEquals(
            mapOf("Картофель" to 10, "Морковь" to 2, "Свёкла" to 2, "Лук" to 2, "Томат" to 2, "Огурец" to 2),
            initial.keys.filter { '/' in it }.groupingBy { it.substringBefore('/') }.eachCount(),
        )
        val potato = initial.getValue("Картофель")
        val gala = initial.getValue("Картофель/Гала")
        val id = UUID.randomUUID()
        open(upgrade) { db ->
            assertEquals(expected.toSet(), SeasonRepositoryImpl(db).observeSeasons().first().toSet())
            assertEquals(initial, snapshot(db))
            val active = expected.single { it.status == SeasonStatus.ACTIVE }
            val cycles = ProductionCycleRepositoryImpl(db)
            assertTrue(cycles.create(id, active.id, potato, gala, 1525) is Success)
            assertTrue(CropRepositoryImpl(db).update(potato, "Картошка") is Success)
            assertTrue(VarietyRepositoryImpl(db).update(gala, "Гала 2") is Success)
        }
        open(upgrade) { db ->
            val rows = snapshot(db)
            assertEquals(50, rows.size)
            assertFalse("Картофель" in rows)
            assertEquals(gala, rows["Картошка/Гала 2"])
            val details = ProductionCycleRepositoryImpl(db).observeDetailsById(id).first()!!
            assertEquals("Картошка", details.cropName)
            assertEquals("Гала 2", details.varietyName)
            assertEquals(1525L, details.cycle.areaSquareMeters)
        }
    }
}
