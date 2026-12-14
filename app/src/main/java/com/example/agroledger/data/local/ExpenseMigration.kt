package com.example.agroledger.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.agroledger.domain.validation.CatalogName
import java.time.Instant
import java.util.UUID

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE expense_categories (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                createdAt TEXT NOT NULL,
                updatedAt TEXT NOT NULL,
                normalizedName TEXT NOT NULL)""",
        )
        db.execSQL(
            """CREATE UNIQUE INDEX index_expense_categories_normalizedName
                ON expense_categories (normalizedName)""",
        )
        db.execSQL(
            """CREATE TABLE expenses (
                id TEXT NOT NULL PRIMARY KEY,
                cycleId TEXT NOT NULL,
                categoryId TEXT NOT NULL,
                type TEXT NOT NULL,
                amountKopecks INTEGER NOT NULL,
                date INTEGER NOT NULL,
                comment TEXT,
                createdAt TEXT NOT NULL,
                updatedAt TEXT NOT NULL,
                FOREIGN KEY(cycleId) REFERENCES production_cycles(id)
                    ON UPDATE RESTRICT ON DELETE RESTRICT,
                FOREIGN KEY(categoryId) REFERENCES expense_categories(id)
                    ON UPDATE RESTRICT ON DELETE RESTRICT)""",
        )
        db.execSQL("CREATE INDEX index_expenses_cycleId_date ON expenses (cycleId, date)")
        db.execSQL("CREATE INDEX index_expenses_categoryId ON expenses (categoryId)")
        seedExpenseCategories(db)
    }
}

internal fun seedExpenseCategories(db: SupportSQLiteDatabase) {
    // These original labels are part of the v3 UUID contract.
    val originals = listOf(
        "Посадочный материал", "Удобрения", "Средства защиты растений", "Топливо",
        "Услуги техники", "Оплата труда", "Упаковка", "Транспортировка", "Торговые расходы", "Прочее",
    )
    val now = Instant.now().toString()
    for (original in originals) {
        val id = UUID.nameUUIDFromBytes("agroledger/v3/expense-category/$original".toByteArray())
        val name = requireNotNull(CatalogName.parse(original))
        db.execSQL(
            "INSERT INTO expense_categories(id,name,normalizedName,createdAt,updatedAt) VALUES(?,?,?,?,?)",
            arrayOf(id.toString(), name.display, name.key, now, now),
        )
    }
}
