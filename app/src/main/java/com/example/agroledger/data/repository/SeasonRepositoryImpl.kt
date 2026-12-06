package com.example.agroledger.data.repository

import androidx.room.withTransaction
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.mapper.toDomain
import com.example.agroledger.data.mapper.toEntity
import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.model.SeasonStatus
import com.example.agroledger.domain.repository.SeasonMutationFailure
import com.example.agroledger.domain.repository.SeasonMutationResult
import com.example.agroledger.domain.repository.SeasonRepository
import com.example.agroledger.domain.validation.SeasonValidator
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SeasonRepositoryImpl @Inject constructor(
    private val database: AgroLedgerDatabase,
) : SeasonRepository {
    private val dao = database.seasonDao()

    override fun observeSeasons(): Flow<List<Season>> =
        dao.observeSeasons().map { seasons -> seasons.map { it.toDomain() } }

    override fun observeSeasonById(id: UUID): Flow<Season?> =
        dao.observeSeasonById(id).map { it?.toDomain() }

    override suspend fun create(
        id: UUID,
        name: String,
        startDate: LocalDate,
        endDate: LocalDate?,
        description: String?,
    ): SeasonMutationResult = database.withTransaction {
        val existing = dao.findById(id)
        if (existing != null) {
            val matches = existing.name == name &&
                existing.startDate == startDate &&
                existing.endDate == endDate &&
                existing.description == description
            return@withTransaction if (matches) {
                SeasonMutationResult.Success(existing.toDomain())
            } else {
                SeasonMutationResult.Failure(SeasonMutationFailure.UUID_CONFLICT)
            }
        }

        val validation = SeasonValidator.validate(name, startDate, endDate)
        if (!validation.isValid) {
            return@withTransaction SeasonMutationResult.Invalid(validation.errors)
        }

        val now = Instant.now()
        val season = Season(
            id = id,
            name = name,
            startDate = startDate,
            endDate = endDate,
            status = SeasonStatus.ACTIVE,
            description = description,
            createdAt = now,
            updatedAt = now,
        )
        dao.insert(season.toEntity())
        SeasonMutationResult.Success(season)
    }

    override suspend fun update(
        id: UUID,
        name: String,
        startDate: LocalDate,
        endDate: LocalDate?,
        description: String?,
    ): SeasonMutationResult = database.withTransaction {
        val season = dao.findById(id)?.toDomain()
            ?: return@withTransaction SeasonMutationResult.Failure(SeasonMutationFailure.NOT_FOUND)
        val validation = SeasonValidator.validate(name, startDate, endDate)
        if (!validation.isValid) {
            return@withTransaction SeasonMutationResult.Invalid(validation.errors)
        }

        saveUpdate(
            season.copy(
                name = name,
                startDate = startDate,
                endDate = endDate,
                description = description,
            ),
        )
    }

    override suspend fun complete(id: UUID): SeasonMutationResult = changeStatus(
        id = id,
        expectedStatus = SeasonStatus.ACTIVE,
        newStatus = SeasonStatus.COMPLETED,
        failure = SeasonMutationFailure.ONLY_ACTIVE_SEASON_CAN_BE_COMPLETED,
    )

    override suspend fun archive(id: UUID): SeasonMutationResult = changeStatus(
        id = id,
        expectedStatus = SeasonStatus.COMPLETED,
        newStatus = SeasonStatus.ARCHIVED,
        failure = SeasonMutationFailure.ONLY_COMPLETED_SEASON_CAN_BE_ARCHIVED,
    )

    private suspend fun changeStatus(
        id: UUID,
        expectedStatus: SeasonStatus,
        newStatus: SeasonStatus,
        failure: SeasonMutationFailure,
    ): SeasonMutationResult = database.withTransaction {
        val season = dao.findById(id)?.toDomain()
            ?: return@withTransaction SeasonMutationResult.Failure(SeasonMutationFailure.NOT_FOUND)
        if (season.status != expectedStatus) {
            return@withTransaction SeasonMutationResult.Failure(failure)
        }

        saveUpdate(season.copy(status = newStatus))
    }

    private suspend fun saveUpdate(season: Season): SeasonMutationResult.Success {
        val updated = season.copy(updatedAt = Instant.now())
        dao.update(updated.toEntity())
        return SeasonMutationResult.Success(updated)
    }
}
