package com.example.agroledger.data.local

import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.agroledger.domain.validation.CatalogName
import java.time.Instant
import java.util.UUID

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE crops (
                id TEXT NOT NULL,
                name TEXT NOT NULL,
                createdAt TEXT NOT NULL,
                updatedAt TEXT NOT NULL,
                normalizedName TEXT NOT NULL,
                PRIMARY KEY(id))""",
        )
        db.execSQL(
            """CREATE UNIQUE INDEX index_crops_normalizedName
                ON crops (normalizedName)""",
        )
        db.execSQL(
            """CREATE TABLE varieties (
                id TEXT NOT NULL,
                cropId TEXT NOT NULL,
                name TEXT NOT NULL,
                createdAt TEXT NOT NULL,
                updatedAt TEXT NOT NULL,
                normalizedName TEXT NOT NULL,
                PRIMARY KEY(id),
                FOREIGN KEY(cropId) REFERENCES crops(id)
                    ON UPDATE RESTRICT ON DELETE RESTRICT)""",
        )
        db.execSQL(
            """CREATE UNIQUE INDEX index_varieties_cropId_normalizedName
                ON varieties (cropId, normalizedName)""",
        )
        db.execSQL(
            """CREATE UNIQUE INDEX index_varieties_cropId_id
                ON varieties (cropId, id)""",
        )
        db.execSQL(
            """CREATE TABLE production_cycles (
                id TEXT NOT NULL,
                seasonId TEXT NOT NULL,
                cropId TEXT NOT NULL,
                varietyId TEXT,
                areaSquareMeters INTEGER NOT NULL,
                harvestCompletedOn INTEGER,
                createdAt TEXT NOT NULL,
                updatedAt TEXT NOT NULL,
                PRIMARY KEY(id),
                FOREIGN KEY(seasonId) REFERENCES seasons(id)
                    ON UPDATE RESTRICT ON DELETE RESTRICT,
                FOREIGN KEY(cropId) REFERENCES crops(id)
                    ON UPDATE RESTRICT ON DELETE RESTRICT,
                FOREIGN KEY(cropId, varietyId) REFERENCES varieties(cropId, id)
                    ON UPDATE RESTRICT ON DELETE RESTRICT)""",
        )
        db.execSQL(
            """CREATE UNIQUE INDEX index_production_cycles_seasonId_cropId_varietyId
                ON production_cycles (seasonId, cropId, varietyId)""",
        )
        db.execSQL(
            """CREATE INDEX index_production_cycles_cropId_varietyId
                ON production_cycles (cropId, varietyId)""",
        )
        seedCatalog(db)
    }
}

val catalogCallback = object : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) {
        seedCatalog(db)
        seedExpenseCategories(db)
    }
}

// Frozen v2 identifiers depend only on the original labels, never on list order or later edits.
private fun seedId(path: String) = UUID.nameUUIDFromBytes("agroledger/v2/$path".toByteArray()).toString()

private fun seedCatalog(db: SupportSQLiteDatabase) {
    val catalog = mapOf(
        "Картофель" to listOf(
            "Гала", "Беллароза", "Скарб", "Бриз", "Уладар",
            "Журавинка", "Ред Скарлетт", "Адретта", "Манифест", "Вектор",
        ),
        "Морковь" to listOf("Нантская 4", "Витаминная 6"),
        "Свёкла" to listOf("Бордо 237", "Цилиндра"),
        "Лук" to listOf("Штутгартер Ризен", "Стурон"),
        "Томат" to listOf("Бычье сердце", "Де Барао"),
        "Огурец" to listOf("Зозуля F1", "Родничок F1"),
        "Чеснок" to emptyList<String>(),
        "Капуста" to emptyList<String>(),
        "Перец" to emptyList<String>(),
        "Кабачок" to emptyList<String>(),
        "Тыква" to emptyList<String>(),
        "Пшеница" to emptyList<String>(),
        "Рожь" to emptyList<String>(),
        "Ячмень" to emptyList<String>(),
        "Овёс" to emptyList<String>(),
        "Кукуруза" to emptyList<String>(),
        "Горох" to emptyList<String>(),
        "Фасоль" to emptyList<String>(),
        "Земляника садовая" to emptyList<String>(),
        "Малина" to emptyList<String>(),
        "Смородина" to emptyList<String>(),
        "Голубика" to emptyList<String>(),
        "Яблоня" to emptyList<String>(),
        "Груша" to emptyList<String>(),
        "Укроп" to emptyList<String>(),
        "Петрушка" to emptyList<String>(),
        "Салат" to emptyList<String>(),
        "Редис" to emptyList<String>(),
        "Подсолнечник" to emptyList<String>(),
        "Рапс" to emptyList<String>(),
    )
    val now = Instant.now().toString()
    for (crop in catalog.keys) {
        val name = requireNotNull(CatalogName.parse(crop))
        db.execSQL(
            "INSERT INTO crops(id,name,normalizedName,createdAt,updatedAt) VALUES(?,?,?,?,?)",
            arrayOf(seedId(crop), name.display, name.key, now, now),
        )
    }
    for ((crop, varieties) in catalog) {
        for (variety in varieties) {
            val name = requireNotNull(CatalogName.parse(variety))
            db.execSQL(
                "INSERT INTO varieties(id,cropId,name,normalizedName,createdAt,updatedAt) VALUES(?,?,?,?,?,?)",
                arrayOf(seedId("$crop/$variety"), seedId(crop), name.display, name.key, now, now),
            )
        }
    }
}
