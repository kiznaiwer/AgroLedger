package com.example.agroledger.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        SeasonEntity::class, CropEntity::class, VarietyEntity::class, ProductionCycleEntity::class,
        ExpenseCategoryEntity::class, ExpenseEntity::class, HarvestEntity::class, SaleEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
@TypeConverters(SeasonConverters::class)
abstract class AgroLedgerDatabase : RoomDatabase() {
    abstract fun saleDao(): SaleDao
    abstract fun harvestDao(): HarvestDao
    abstract fun expenseDao(): ExpenseDao
    abstract fun expenseCategoryDao(): ExpenseCategoryDao
    abstract fun seasonDao(): SeasonDao
    abstract fun cropDao(): CropDao
    abstract fun varietyDao(): VarietyDao
    abstract fun productionCycleDao(): ProductionCycleDao
}
