package com.example.agroledger.data.local

import androidx.room.*
import java.util.UUID
import kotlinx.coroutines.flow.Flow

private const val DETAILS = """
    SELECT e.*, cat.name AS categoryName, p.cropId, c.name AS cropName,
           p.varietyId, v.name AS varietyName, p.seasonId, s.name AS seasonName, s.status AS seasonStatus
    FROM expenses e
    JOIN expense_categories cat ON cat.id = e.categoryId
    JOIN production_cycles p ON p.id = e.cycleId
    JOIN seasons s ON s.id = p.seasonId
    JOIN crops c ON c.id = p.cropId
    LEFT JOIN varieties v ON v.id = p.varietyId AND v.cropId = p.cropId
"""

// Instant.toString() omits trailing groups of zeroes. A terminal Z would sort above a fraction.
private const val ORDER = " ORDER BY e.date DESC, rtrim(e.createdAt, 'Z') DESC, e.id ASC"

@Dao
interface ExpenseDao {
    @Query(DETAILS + " WHERE p.seasonId = :seasonId" + ORDER)
    fun observeBySeason(seasonId: UUID): Flow<List<ExpenseRow>>

    @Query(DETAILS + " WHERE e.cycleId = :cycleId" + ORDER)
    fun observeByCycle(cycleId: UUID): Flow<List<ExpenseRow>>

    @Query(DETAILS + " WHERE e.id = :id")
    fun observeDetailsById(id: UUID): Flow<ExpenseRow?>

    @Query("SELECT * FROM expenses WHERE id = :id")
    fun observeById(id: UUID): Flow<ExpenseEntity?>

    @Query("SELECT * FROM expenses WHERE id = :id")
    suspend fun findById(id: UUID): ExpenseEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM expenses WHERE cycleId = :cycleId)")
    suspend fun existsForCycle(cycleId: UUID): Boolean

    @Insert
    suspend fun insert(entity: ExpenseEntity)

    @Update
    suspend fun update(entity: ExpenseEntity)

    @Delete
    suspend fun delete(entity: ExpenseEntity)
}
