package com.example.agroledger.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import java.util.UUID
import kotlinx.coroutines.flow.Flow

private const val DETAILS = """
    SELECT p.*, c.name AS cropName, v.name AS varietyName,
           s.name AS seasonName, s.status AS seasonStatus
    FROM production_cycles p
    JOIN seasons s ON s.id = p.seasonId
    JOIN crops c ON c.id = p.cropId
    LEFT JOIN varieties v ON v.id = p.varietyId AND v.cropId = p.cropId
"""

@Dao
interface ProductionCycleDao {
    @Query("SELECT * FROM production_cycles WHERE seasonId = :seasonId ORDER BY cropId, varietyId")
    fun observeProductionCycles(seasonId: UUID): Flow<List<ProductionCycleEntity>>

    @Query("SELECT * FROM production_cycles WHERE id = :id")
    fun observeProductionCycleById(id: UUID): Flow<ProductionCycleEntity?>

    @Query("SELECT * FROM production_cycles WHERE id = :id")
    suspend fun findById(id: UUID): ProductionCycleEntity?

    @Query(DETAILS + " WHERE p.seasonId = :seasonId ORDER BY c.normalizedName, v.normalizedName")
    fun observeDetails(seasonId: UUID): Flow<List<CycleRow>>

    @Query(DETAILS + " WHERE p.id = :id")
    fun observeDetailsById(id: UUID): Flow<CycleRow?>

    @Query("""
        SELECT id FROM production_cycles
        WHERE seasonId = :seasonId AND cropId = :cropId AND varietyId IS :varietyId
        AND id != :id LIMIT 1
    """)
    suspend fun duplicateId(seasonId: UUID, cropId: UUID, varietyId: UUID?, id: UUID): UUID?

    @Insert
    suspend fun insert(entity: ProductionCycleEntity)

    @Update
    suspend fun update(entity: ProductionCycleEntity)
}
