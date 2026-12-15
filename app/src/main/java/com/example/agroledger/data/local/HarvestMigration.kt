package com.example.agroledger.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE harvests (
                id TEXT NOT NULL PRIMARY KEY,
                cycleId TEXT NOT NULL,
                weightGrams INTEGER NOT NULL,
                date INTEGER NOT NULL,
                comment TEXT,
                createdAt TEXT NOT NULL,
                updatedAt TEXT NOT NULL,
                FOREIGN KEY(cycleId) REFERENCES production_cycles(id)
                    ON UPDATE RESTRICT ON DELETE RESTRICT)""",
        )
        db.execSQL("CREATE INDEX index_harvests_cycleId_date ON harvests (cycleId, date)")
    }
}
