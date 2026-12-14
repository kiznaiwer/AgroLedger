package com.example.agroledger.data.repository

import androidx.room.withTransaction
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.ProductionCycleEntity
import com.example.agroledger.data.mapper.toDomain
import com.example.agroledger.domain.model.ProductionCycle
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.repository.ProductionFailure.*
import com.example.agroledger.domain.repository.ProductionResult.*
import com.example.agroledger.domain.validation.isValidArea
import com.example.agroledger.domain.model.SeasonStatus
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.map

class ProductionCycleRepositoryImpl @Inject constructor(
    private val database: AgroLedgerDatabase,
) : ProductionCycleRepository {
    private val dao = database.productionCycleDao()

    override fun observeProductionCycles(seasonId: UUID) =
        dao.observeProductionCycles(seasonId).map { rows -> rows.map { it.toDomain() } }

    override fun observeProductionCycleById(id: UUID) =
        dao.observeProductionCycleById(id).map { it?.toDomain() }

    override fun observeDetails(seasonId: UUID) =
        dao.observeDetails(seasonId).map { rows -> rows.map { it.toDomain() } }

    override fun observeDetailsById(id: UUID) =
        dao.observeDetailsById(id).map { it?.toDomain() }

    override suspend fun create(
        id: UUID,
        seasonId: UUID,
        cropId: UUID,
        varietyId: UUID?,
        areaSquareMeters: Long,
        confirmations: Set<SeasonConfirmation>,
    ) = save(id, seasonId, cropId, varietyId, areaSquareMeters, confirmations, creating = true)

    override suspend fun update(
        id: UUID,
        seasonId: UUID,
        cropId: UUID,
        varietyId: UUID?,
        areaSquareMeters: Long,
        confirmations: Set<SeasonConfirmation>,
    ) = save(id, seasonId, cropId, varietyId, areaSquareMeters, confirmations, creating = false)

    private suspend fun save(
        id: UUID,
        seasonId: UUID,
        cropId: UUID,
        varietyId: UUID?,
        areaSquareMeters: Long,
        confirmations: Set<SeasonConfirmation>,
        creating: Boolean,
    ): ProductionResult<ProductionCycle> = database.withTransaction {
        val old = dao.findById(id)
        if (!creating && old == null) return@withTransaction Failure(NOT_FOUND)
        if (old != null) {
            val sameLinks = old.seasonId == seasonId && old.cropId == cropId && old.varietyId == varietyId
            if (creating) {
                return@withTransaction if (sameLinks && old.areaSquareMeters == areaSquareMeters) {
                    Success(old.toDomain())
                } else {
                    Failure(UUID_CONFLICT)
                }
            }
            if (!sameLinks && old.harvestCompletedOn != null) return@withTransaction Failure(HARVEST_COMPLETED)
            if (!sameLinks && database.expenseDao().existsForCycle(id)) {
                return@withTransaction Failure(HAS_EXPENSES)
            }
        }
        if (!isValidArea(areaSquareMeters)) return@withTransaction Invalid(ProductionFieldError.NEGATIVE_AREA)
        if (database.cropDao().findById(cropId) == null) return@withTransaction Failure(CROP_NOT_FOUND)
        if (varietyId != null) {
            val variety = database.varietyDao().findById(varietyId)
                ?: return@withTransaction Failure(VARIETY_NOT_FOUND)
            if (variety.cropId != cropId) return@withTransaction Failure(WRONG_CROP)
        }
        if (dao.duplicateId(seasonId, cropId, varietyId, id) != null) {
            return@withTransaction Failure(DUPLICATE_CYCLE)
        }

        val required = mutableSetOf<SeasonConfirmation>()
        for (affectedId in setOfNotNull(old?.seasonId, seasonId)) {
            val season = database.seasonDao().findById(affectedId)
                ?: return@withTransaction Failure(SEASON_NOT_FOUND)
            if (season.status != SeasonStatus.ACTIVE) {
                required += SeasonConfirmation(affectedId, season.status)
            }
        }
        val missing = required - confirmations
        if (missing.isNotEmpty()) return@withTransaction ConfirmationRequired(missing)

        val now = Instant.now()
        val entity = ProductionCycleEntity(
            id, seasonId, cropId, varietyId, areaSquareMeters,
            harvestCompletedOn = old?.harvestCompletedOn,
            createdAt = old?.createdAt ?: now,
            updatedAt = now,
        )
        if (creating) dao.insert(entity) else dao.update(entity)
        Success(entity.toDomain())
    }
}
