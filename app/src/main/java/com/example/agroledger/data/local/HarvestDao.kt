package com.example.agroledger.data.local

import androidx.room.*
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow

// A cycle without harvests still has one row with a null embedded operation.
private const val DETAILS = """
    SELECT h.*, p.harvestCompletedOn, p.cropId, c.name AS cropName, p.varietyId,
           v.name AS varietyName, p.seasonId, s.name AS seasonName, s.status AS seasonStatus
    FROM production_cycles p
    JOIN seasons s ON s.id = p.seasonId
    JOIN crops c ON c.id = p.cropId
    LEFT JOIN varieties v ON v.id = p.varietyId AND v.cropId = p.cropId
    LEFT JOIN harvests h ON h.cycleId = p.id
"""

// Instant.toString() may omit the fraction, so compare without the terminal Z.
private const val ORDER = " ORDER BY h.date DESC, rtrim(h.createdAt, 'Z') DESC, h.id ASC"

@Dao
interface HarvestDao {
    @Transaction
    @Query(DETAILS + " WHERE p.seasonId = :seasonId AND h.id IS NOT NULL" + ORDER)
    fun observeBySeason(seasonId: UUID): Flow<List<HarvestRow>>

    @Transaction
    @Query(DETAILS + " WHERE p.id = :cycleId" + ORDER)
    fun observeCycleSnapshot(cycleId: UUID): Flow<List<HarvestRow>>

    @Query(DETAILS + " WHERE h.id = :id")
    fun observeDetailsById(id: UUID): Flow<HarvestRow?>

    @Query("SELECT * FROM harvests WHERE id = :id")
    fun observeById(id: UUID): Flow<HarvestEntity?>

    @Query("SELECT * FROM harvests WHERE id = :id")
    suspend fun findById(id: UUID): HarvestEntity?

    @Query("SELECT MAX(date) FROM harvests WHERE cycleId = :cycleId")
    suspend fun latestDate(cycleId: UUID): LocalDate?

    @Query("SELECT EXISTS(SELECT 1 FROM harvests WHERE cycleId = :cycleId AND id IS NOT :exceptId)")
    suspend fun existsForCycle(cycleId: UUID, exceptId: UUID? = null): Boolean

    @Insert
    suspend fun insert(entity: HarvestEntity)

    @Update
    suspend fun update(entity: HarvestEntity): Int

    @Delete
    suspend fun delete(entity: HarvestEntity): Int
}
