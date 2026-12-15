package com.example.agroledger.data.repository

import androidx.room.withTransaction
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.HarvestEntity
import com.example.agroledger.data.local.ProductionCycleEntity
import com.example.agroledger.data.mapper.toDetails
import com.example.agroledger.data.mapper.toDomain
import com.example.agroledger.data.mapper.toEntity
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.repository.HarvestFailure.*
import com.example.agroledger.domain.repository.HarvestResult.*
import com.example.agroledger.domain.validation.validateHarvest
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.flow.map

class HarvestRepositoryImpl @Inject constructor(
    private val database: AgroLedgerDatabase,
    private val clocks: Provider<Clock>,
) : HarvestRepository {
    private val dao = database.harvestDao()
    private val cycles = database.productionCycleDao()

    override fun observeBySeason(seasonId: UUID) = dao.observeBySeason(seasonId).map { rows ->
        HarvestList(rows.mapNotNull { it.toDetails() })
    }

    override fun observeCycleSnapshot(cycleId: UUID) = dao.observeCycleSnapshot(cycleId).map { rows ->
        rows.firstOrNull()?.let { first ->
            CycleHarvestSnapshot(cycleId, first.harvestCompletedOn, HarvestList(rows.mapNotNull { it.toDetails() }))
        }
    }

    override fun observeByCycle(cycleId: UUID) =
        observeCycleSnapshot(cycleId).map { it?.harvests ?: HarvestList(emptyList()) }

    override fun observeById(id: UUID) = dao.observeById(id).map { it?.toDomain() }

    override fun observeDetailsById(id: UUID) = dao.observeDetailsById(id).map { it?.toDetails() }

    override suspend fun create(
        input: HarvestInput,
        confirmations: HarvestConfirmations,
    ): HarvestResult<Harvest> = database.withTransaction {
        val old = dao.findById(input.id)
        if (old != null) {
            return@withTransaction if (input.toEntity(old.createdAt, old.updatedAt) == old) {
                Success(old.toDomain())
            } else {
                Failure(UUID_CONFLICT)
            }
        }

        val clock = clocks.get()
        validateHarvest(input.weightGrams, input.date, clock)?.let { return@withTransaction Invalid(it) }
        val cycle = cycles.findById(input.cycleId) ?: return@withTransaction Failure(CYCLE_NOT_FOUND)
        database.checkHarvestSeason(cycle.seasonId, confirmations)?.let { return@withTransaction it }

        val now = clock.instant()
        if (cycle.harvestCompletedOn != null && input.date > cycle.harvestCompletedOn) {
            val required = ReopenConfirmation(cycle.toDomain(), input)
            if (confirmations.reopen != required) return@withTransaction ReopenRequired(required)
            cycles.update(cycle.copy(harvestCompletedOn = null, updatedAt = now))
        }
        val entity = input.toEntity(now, now)
        dao.insert(entity)
        Success(entity.toDomain())
    }

    override suspend fun update(
        input: HarvestInput,
        confirmations: HarvestConfirmations,
    ): HarvestResult<Harvest> = database.withTransaction {
        val old = dao.findById(input.id) ?: return@withTransaction Failure(NOT_FOUND)
        val clock = clocks.get()
        validateHarvest(input.weightGrams, input.date, clock)?.let { return@withTransaction Invalid(it) }
        val source = cycles.findById(old.cycleId) ?: return@withTransaction Failure(CYCLE_NOT_FOUND)
        val moving = old.cycleId != input.cycleId
        val target = if (moving) {
            cycles.findById(input.cycleId) ?: return@withTransaction Failure(CYCLE_NOT_FOUND)
        } else source
        if (source.seasonId != target.seasonId) return@withTransaction Failure(CROSS_SEASON_MOVE)
        if (target.harvestCompletedOn != null && input.date > target.harvestCompletedOn) {
            return@withTransaction Failure(AFTER_COMPLETION)
        }
        database.checkHarvestSeason(source.seasonId, confirmations)?.let { return@withTransaction it }
        if (moving) {
            checkLastRemoval(source, old, target.id, confirmations)?.let { return@withTransaction it }
        }

        val edited = input.toEntity(old.createdAt, old.updatedAt)
        if (edited == old) return@withTransaction Success(old.toDomain())
        val entity = edited.copy(updatedAt = clock.instant())
        check(dao.update(entity) == 1)
        Success(entity.toDomain())
    }

    override suspend fun delete(
        id: UUID,
        confirmations: HarvestConfirmations,
    ): HarvestResult<Unit> = database.withTransaction {
        val old = dao.findById(id) ?: return@withTransaction Failure(NOT_FOUND)
        val source = cycles.findById(old.cycleId) ?: return@withTransaction Failure(CYCLE_NOT_FOUND)
        database.checkHarvestSeason(source.seasonId, confirmations)?.let { return@withTransaction it }
        checkLastRemoval(source, old, null, confirmations)?.let { return@withTransaction it }
        check(dao.delete(old) == 1)
        Success(Unit)
    }

    private suspend fun checkLastRemoval(
        source: ProductionCycleEntity,
        old: HarvestEntity,
        moveTo: UUID?,
        confirmations: HarvestConfirmations,
    ): ZeroHarvestRequired? {
        if (source.harvestCompletedOn == null || dao.existsForCycle(source.id, old.id)) return null
        val required = ZeroHarvestConfirmation.RemoveLast(source.toDomain(), old.toDomain(), moveTo)
        return if (confirmations.zero == required) null else ZeroHarvestRequired(required)
    }
}

// Both repositories call this inside their write transaction. Transfers share one season.
internal suspend fun AgroLedgerDatabase.checkHarvestSeason(
    seasonId: UUID,
    confirmations: HarvestConfirmations,
): HarvestResult<Nothing>? {
    val season = seasonDao().findById(seasonId) ?: return Failure(SEASON_NOT_FOUND)
    if (season.status == SeasonStatus.ACTIVE) return null
    val required = SeasonConfirmation(seasonId, season.status)
    return if (confirmations.season == required) null else SeasonRequired(required)
}
