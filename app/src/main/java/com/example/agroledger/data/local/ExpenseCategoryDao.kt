package com.example.agroledger.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Dao
interface ExpenseCategoryDao {
    @Query("SELECT * FROM expense_categories ORDER BY normalizedName")
    fun observeCategories(): Flow<List<ExpenseCategoryEntity>>

    @Query("SELECT * FROM expense_categories WHERE id = :id")
    fun observeById(id: UUID): Flow<ExpenseCategoryEntity?>

    @Query("SELECT * FROM expense_categories WHERE id = :id")
    suspend fun findById(id: UUID): ExpenseCategoryEntity?

    @Query("SELECT id FROM expense_categories WHERE normalizedName = :key")
    suspend fun ownerOf(key: String): UUID?

    @Insert
    suspend fun insert(entity: ExpenseCategoryEntity)

    @Update
    suspend fun update(entity: ExpenseCategoryEntity)
}
