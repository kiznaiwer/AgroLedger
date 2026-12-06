package com.example.agroledger.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(entities = [SeasonEntity::class], version = 1, exportSchema = true)
@TypeConverters(SeasonConverters::class)
abstract class AgroLedgerDatabase : RoomDatabase() {
    abstract fun seasonDao(): SeasonDao
}
