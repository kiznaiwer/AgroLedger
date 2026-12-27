package com.example.agroledger.domain.repository

import com.example.agroledger.domain.model.*
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow

data class SeasonConfirmation(val seasonId: UUID, val status: SeasonStatus)

enum class ProductionFailure {
    HAS_SALES,
    NOT_FOUND, UUID_CONFLICT, DUPLICATE_NAME, DUPLICATE_CYCLE,
    SEASON_NOT_FOUND, CROP_NOT_FOUND, VARIETY_NOT_FOUND, WRONG_CROP, HARVEST_COMPLETED, HAS_EXPENSES, HAS_HARVESTS,
}

enum class ProductionFieldError { NAME_BLANK, NEGATIVE_AREA }

sealed interface ProductionResult<out T> {
    data class Success<T>(val value: T) : ProductionResult<T>
    data class Invalid(val error: ProductionFieldError) : ProductionResult<Nothing>
    data class Failure(val reason: ProductionFailure) : ProductionResult<Nothing>
    data class ConfirmationRequired(val missing: Set<SeasonConfirmation>) : ProductionResult<Nothing>
}

interface CropRepository {
    fun observeCrops(): Flow<List<Crop>>
    fun observeCropById(id: UUID): Flow<Crop?>

    suspend fun create(id: UUID, name: String): ProductionResult<Crop>

    suspend fun update(id: UUID, name: String): ProductionResult<Crop>
}

interface VarietyRepository {
    fun observeVarieties(cropId: UUID): Flow<List<Variety>>
    fun observeVarietyById(id: UUID): Flow<Variety?>

    suspend fun create(id: UUID, cropId: UUID, name: String): ProductionResult<Variety>

    suspend fun update(id: UUID, name: String): ProductionResult<Variety>
}

interface ProductionCycleRepository {
    /** A date completes the harvest or changes its completion date. Null reopens it. */
    suspend fun setHarvestCompletedOn(
        id: UUID,
        date: LocalDate?,
        confirmations: HarvestConfirmations = HarvestConfirmations(),
    ): HarvestResult<ProductionCycle>

    fun observeProductionCycles(seasonId: UUID): Flow<List<ProductionCycle>>
    fun observeProductionCycleById(id: UUID): Flow<ProductionCycle?>
    fun observeDetails(seasonId: UUID): Flow<List<ProductionCycleDetails>>
    fun observeDetailsById(id: UUID): Flow<ProductionCycleDetails?>

    suspend fun create(
        id: UUID,
        seasonId: UUID,
        cropId: UUID,
        varietyId: UUID?,
        areaSquareMeters: Long,
        confirmations: Set<SeasonConfirmation> = emptySet(),
    ): ProductionResult<ProductionCycle>

    suspend fun update(
        id: UUID,
        seasonId: UUID,
        cropId: UUID,
        varietyId: UUID?,
        areaSquareMeters: Long,
        confirmations: Set<SeasonConfirmation> = emptySet(),
    ): ProductionResult<ProductionCycle>
}
