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
import com.example.agroledger.domain.validation.validateCompletion
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.flow.map

class ProductionCycleRepositoryImpl @Inject constructor(
    private val database: AgroLedgerDatabase,
    private val clocks: Provider<Clock> = Provider { Clock.systemDefaultZone() },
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

    override suspend fun setHarvestCompletedOn(
        id: UUID,
        date: LocalDate?,
        confirmations: HarvestConfirmations,
    ): HarvestResult<ProductionCycle> = database.withTransaction {
        val cycle = dao.findById(id)
            ?: return@withTransaction HarvestResult.Failure(HarvestFailure.CYCLE_NOT_FOUND)
        database.checkHarvestSeason(cycle.seasonId, confirmations)?.let { return@withTransaction it }
        val clock = clocks.get()
        if (date != null) {
            val latest = database.harvestDao().latestDate(id)
            validateCompletion(date, latest, clock)?.let { return@withTransaction HarvestResult.Invalid(it) }
            if (latest == null && date != cycle.harvestCompletedOn) {
                val required = ZeroHarvestConfirmation.Complete(cycle.toDomain(), date)
                if (confirmations.zero != required) return@withTransaction HarvestResult.ZeroHarvestRequired(required)
            }
        }
        if (date == cycle.harvestCompletedOn) return@withTransaction HarvestResult.Success(cycle.toDomain())
        val changed = cycle.copy(harvestCompletedOn = date, updatedAt = clock.instant())
        dao.update(changed)
        HarvestResult.Success(changed.toDomain())
    }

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
            if (!sameLinks && database.harvestDao().existsForCycle(id)) {
                return@withTransaction Failure(HAS_HARVESTS)
            }
            if (!sameLinks && database.saleDao().existsForCycle(id)) {
                return@withTransaction Failure(HAS_SALES)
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

        val now = clocks.get().instant()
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
