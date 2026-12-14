package com.example.agroledger.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Dao
interface CropDao {
    @Query("SELECT * FROM crops ORDER BY normalizedName")
    fun observeCrops(): Flow<List<CropEntity>>

    @Query("SELECT * FROM crops WHERE id = :id")
    fun observeCropById(id: UUID): Flow<CropEntity?>

    @Query("SELECT * FROM crops WHERE id = :id")
    suspend fun findById(id: UUID): CropEntity?

    @Query("SELECT id FROM crops WHERE normalizedName = :key")
    suspend fun ownerOf(key: String): UUID?

    @Insert
    suspend fun insert(entity: CropEntity)

    @Update
    suspend fun update(entity: CropEntity)
}
