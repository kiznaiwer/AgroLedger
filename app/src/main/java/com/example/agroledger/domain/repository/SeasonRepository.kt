package com.example.agroledger.domain.repository

import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.validation.SeasonFieldError
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate


enum class SeasonMutationFailure {
    NOT_FOUND,
    UUID_CONFLICT,
    ONLY_ACTIVE_SEASON_CAN_BE_COMPLETED,
    ONLY_COMPLETED_SEASON_CAN_BE_ARCHIVED,
}

sealed interface SeasonMutationResult {

    data class Success(val season: Season) : SeasonMutationResult
    data class Failure(val reason: SeasonMutationFailure) : SeasonMutationResult

    data class Invalid(val errors: Set<SeasonFieldError>) : SeasonMutationResult
}

interface SeasonRepository {

    fun observeSeasons(): Flow<List<Season>>

    fun observeSeasonById(id: UUID): Flow<Season?>

    suspend fun create(
        id: UUID,
        name: String,
        startDate: LocalDate,
        endDate: LocalDate?,
        description: String?
    ): SeasonMutationResult

    suspend fun update(
        id: UUID,
        name: String,
        startDate: LocalDate,
        endDate: LocalDate?,
        description: String?
    ): SeasonMutationResult

    suspend fun complete(id: UUID): SeasonMutationResult

    suspend fun archive(id: UUID): SeasonMutationResult
}
