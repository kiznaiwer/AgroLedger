package com.example.agroledger.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow

// SQLite can coerce REAL and TEXT to Long on read, including for a damaged revision.
private const val SALE_COLUMNS = """
    t.*, (typeof(t.weightGrams) = 'integer' AND typeof(t.priceKopecksPerKg) = 'integer'
          AND typeof(t.date) = 'integer' AND typeof(t.revision) = 'integer') AS integerFieldsValid
"""

private const val DETAILS = """
    SELECT $SALE_COLUMNS,
           p.id AS source_id, p.seasonId AS source_seasonId, p.cropId AS source_cropId,
           p.varietyId AS source_varietyId, p.areaSquareMeters AS source_areaSquareMeters,
           p.harvestCompletedOn AS source_harvestCompletedOn,
           p.createdAt AS source_createdAt, p.updatedAt AS source_updatedAt,
           c.name AS source_cropName, v.name AS source_varietyName,
           s.name AS source_seasonName, s.status AS source_seasonStatus
    FROM sales t
    LEFT JOIN production_cycles p ON p.id = t.cycleId
    LEFT JOIN seasons s ON s.id = p.seasonId
    LEFT JOIN crops c ON c.id = p.cropId
    LEFT JOIN varieties v ON v.id = p.varietyId AND v.cropId = p.cropId
"""

// Instant.toString() can end in Z immediately after the seconds or after a fraction.
private const val ORDER = " ORDER BY t.date DESC, rtrim(t.createdAt, 'Z') DESC, t.id ASC"

@Dao
abstract class SaleDao {
    @Query("SELECT $SALE_COLUMNS FROM sales t WHERE t.id = :id")
    abstract suspend fun findById(id: UUID): SaleRow?

    @Query(DETAILS + " WHERE t.id = :id")
    abstract suspend fun findDetailsById(id: UUID): SaleDetailsRow?

    @Query(DETAILS + " WHERE t.id = :id")
    abstract fun observeDetailsById(id: UUID): Flow<SaleDetailsRow?>

    @Transaction
    @Query(DETAILS + " WHERE t.cycleId = :cycleId" + ORDER)
    abstract fun observeByCycle(cycleId: UUID): Flow<List<SaleDetailsRow>>

    @Transaction
    @Query(DETAILS + " WHERE p.seasonId = :seasonId" + ORDER)
    abstract fun observeBySeason(seasonId: UUID): Flow<List<SaleDetailsRow>>

    @Query("SELECT * FROM production_cycles WHERE id IN (:cycleIds)")
    abstract suspend fun cyclesForStock(cycleIds: List<UUID>): List<ProductionCycleEntity>

    @Query("SELECT * FROM harvests WHERE cycleId IN (:cycleIds)")
    abstract suspend fun harvestsForStock(cycleIds: List<UUID>): List<HarvestEntity>

    @Query("SELECT $SALE_COLUMNS FROM sales t WHERE t.cycleId IN (:cycleIds)")
    abstract suspend fun salesForStock(cycleIds: List<UUID>): List<SaleRow>

    @Query("SELECT EXISTS(SELECT 1 FROM sales WHERE cycleId = :cycleId)")
    abstract suspend fun existsForCycle(cycleId: UUID): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insertRow(entity: SaleEntity)

    suspend fun insert(entity: SaleEntity): Int {
        require(entity.revision == 1L)
        insertRow(entity)
        // A single ABORT insert either writes one row or throws.
        return 1
    }

    @Query("""
        UPDATE sales SET cycleId = :cycleId, weightGrams = :weightGrams,
            priceKopecksPerKg = :priceKopecksPerKg, date = :date, comment = :comment,
            updatedAt = :updatedAt, revision = revision + 1
        WHERE id = :id AND revision = :expectedRevision AND typeof(revision) = 'integer'
            AND revision >= 1 AND revision < 9223372036854775807
    """)
    abstract suspend fun updateIfRevision(
        id: UUID,
        expectedRevision: Long,
        cycleId: UUID,
        weightGrams: Long,
        priceKopecksPerKg: Long,
        date: LocalDate,
        comment: String?,
        updatedAt: Instant,
    ): Int

    @Query("""
        DELETE FROM sales WHERE id = :id AND revision = :expectedRevision
            AND typeof(revision) = 'integer' AND revision >= 1
    """)
    abstract suspend fun deleteIfRevision(id: UUID, expectedRevision: Long): Int
}
