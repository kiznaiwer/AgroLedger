package com.example.agroledger.domain.repository

import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.validation.SaleDecision
import com.example.agroledger.domain.validation.SaleMass
import com.example.agroledger.domain.validation.SaleQuote
import java.math.BigInteger
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow

data class SaleVersion(val sale: Sale, val revision: Long)
data class SaleRecord(val entry: SaleVersion, val source: ProductionCycleDetails)
data class Sales(val items: List<SaleRecord>, val totals: SaleTotals)

data class SaleInput(
    val id: UUID,
    val cycleId: UUID,
    val mass: SaleMass,
    val priceKopecksPerKg: Long,
    val date: LocalDate,
    val comment: String? = null,
)

data class SaleDeletion(val id: UUID, val revision: Long)

// A null input denotes deletion, a null expected revision denotes creation.
data class SaleConsent(
    val id: UUID,
    val expectedRevision: Long?,
    val input: SaleInput?,
    val quote: SaleQuote,
    val source: SeasonConfirmation?,
    val target: SeasonConfirmation?,
) {
    val required: Set<SeasonConfirmation>
        get() = setOfNotNull(source, target).filterTo(mutableSetOf()) { it.status != SeasonStatus.ACTIVE }
}

enum class SaleFailure {
    NOT_FOUND, CYCLE_NOT_FOUND, SEASON_NOT_FOUND, UUID_CONFLICT, STALE_REVISION, REVISION_LIMIT,
}

sealed interface SaleResult<out T> {
    data class Success<T>(val value: T) : SaleResult<T>
    data class Failure(val reason: SaleFailure) : SaleResult<Nothing>
    data class Invalid(val reason: SaleDecision.Rejected) : SaleResult<Nothing>
    data class Reconfirm(val quote: SaleQuote) : SaleResult<Nothing>
    data class SeasonRequired(val consent: SaleConsent) : SaleResult<Nothing>
    data class DeleteRequired(val deletion: SaleDeletion) : SaleResult<Nothing>
}

interface SaleRepository {
    fun observeById(id: UUID): Flow<SaleRecord?>
    fun observeByCycle(cycleId: UUID): Flow<Sales>
    fun observeBySeason(seasonId: UUID): Flow<Sales>
    fun observeStock(cycleIds: Set<UUID>): Flow<Map<UUID, BigInteger>>

    suspend fun create(input: SaleInput, consent: SaleConsent? = null): SaleResult<SaleVersion>
    suspend fun update(input: SaleInput, expectedRevision: Long, consent: SaleConsent? = null): SaleResult<SaleVersion>
    suspend fun delete(
        id: UUID,
        expectedRevision: Long,
        confirmed: SaleDeletion? = null,
        consent: SaleConsent? = null,
    ): SaleResult<Unit>
}
