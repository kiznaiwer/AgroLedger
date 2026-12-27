package com.example.agroledger.domain.repository

import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.validation.HarvestFieldError
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow

data class HarvestInput(
    val id: UUID,
    val cycleId: UUID,
    val weightGrams: Long,
    val date: LocalDate,
    val comment: String? = null,
)

// Each confirmation describes one proposed change against a particular saved state.
data class ReopenConfirmation(val cycle: ProductionCycle, val input: HarvestInput)

sealed interface ZeroHarvestConfirmation {
    data class Complete(val cycle: ProductionCycle, val date: LocalDate) : ZeroHarvestConfirmation
    data class RemoveLast(
        val cycle: ProductionCycle,
        val harvest: Harvest,
        val moveTo: UUID?,
    ) : ZeroHarvestConfirmation
}

data class HarvestConfirmations(
    val season: SeasonConfirmation? = null,
    val reopen: ReopenConfirmation? = null,
    val zero: ZeroHarvestConfirmation? = null,
)

enum class HarvestFailure {
    WHOLE_KG_REQUIRED, STOCK_SHORTAGE,
    NOT_FOUND, UUID_CONFLICT, CYCLE_NOT_FOUND, SEASON_NOT_FOUND, CROSS_SEASON_MOVE, AFTER_COMPLETION,
}

sealed interface HarvestResult<out T> {
    data class Success<T>(val value: T) : HarvestResult<T>
    data class Invalid(val error: HarvestFieldError) : HarvestResult<Nothing>
    data class Failure(val reason: HarvestFailure) : HarvestResult<Nothing>
    data class SeasonRequired(val required: SeasonConfirmation) : HarvestResult<Nothing>
    data class ReopenRequired(val required: ReopenConfirmation) : HarvestResult<Nothing>
    data class ZeroHarvestRequired(val required: ZeroHarvestConfirmation) : HarvestResult<Nothing>
}

interface HarvestRepository {
    fun observeBySeason(seasonId: UUID): Flow<HarvestList>
    fun observeByCycle(cycleId: UUID): Flow<HarvestList>
    fun observeCycleSnapshot(cycleId: UUID): Flow<CycleHarvestSnapshot?>
    fun observeById(id: UUID): Flow<Harvest?>
    fun observeDetailsById(id: UUID): Flow<HarvestDetails?>

    suspend fun create(
        input: HarvestInput,
        confirmations: HarvestConfirmations = HarvestConfirmations(),
    ): HarvestResult<Harvest>

    suspend fun update(
        input: HarvestInput,
        confirmations: HarvestConfirmations = HarvestConfirmations(),
    ): HarvestResult<Harvest>

    suspend fun delete(
        id: UUID,
        confirmations: HarvestConfirmations = HarvestConfirmations(),
    ): HarvestResult<Unit>
}
