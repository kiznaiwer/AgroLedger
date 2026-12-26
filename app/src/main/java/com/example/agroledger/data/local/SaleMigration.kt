package com.example.agroledger.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE sales (
                id TEXT NOT NULL,
                cycleId TEXT NOT NULL,
                weightGrams INTEGER NOT NULL,
                priceKopecksPerKg INTEGER NOT NULL,
                date INTEGER NOT NULL,
                comment TEXT,
                createdAt TEXT NOT NULL,
                updatedAt TEXT NOT NULL,
                revision INTEGER NOT NULL,
                PRIMARY KEY(id),
                FOREIGN KEY(cycleId) REFERENCES production_cycles(id)
                    ON UPDATE RESTRICT ON DELETE RESTRICT)""",
        )
        db.execSQL("CREATE INDEX index_sales_cycleId_date ON sales (cycleId, date)")
    }
}
