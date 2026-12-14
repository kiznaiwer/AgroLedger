package com.example.agroledger.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Dao
interface VarietyDao {
    @Query("SELECT * FROM varieties WHERE cropId = :cropId ORDER BY normalizedName")
    fun observeVarieties(cropId: UUID): Flow<List<VarietyEntity>>

    @Query("SELECT * FROM varieties WHERE id = :id")
    fun observeVarietyById(id: UUID): Flow<VarietyEntity?>

    @Query("SELECT * FROM varieties WHERE id = :id")
    suspend fun findById(id: UUID): VarietyEntity?

    @Query("SELECT id FROM varieties WHERE cropId = :cropId AND normalizedName = :key")
    suspend fun ownerOf(cropId: UUID, key: String): UUID?

    @Insert
    suspend fun insert(entity: VarietyEntity)

    @Update
    suspend fun update(entity: VarietyEntity)
}
