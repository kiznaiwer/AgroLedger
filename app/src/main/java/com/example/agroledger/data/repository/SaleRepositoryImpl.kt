package com.example.agroledger.data.repository

import androidx.room.withTransaction
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.SaleDetails
import com.example.agroledger.data.local.SaleEntity
import com.example.agroledger.data.local.SaleList
import com.example.agroledger.data.local.SaleReader
import com.example.agroledger.data.local.VersionedSale
import com.example.agroledger.domain.model.Sale
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.repository.SaleFailure.*
import com.example.agroledger.domain.repository.SaleResult.*
import com.example.agroledger.domain.validation.*
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.flow.map

private fun VersionedSale.version() = SaleVersion(sale, revision)
private fun SaleDetails.record() = SaleRecord(entry.version(), source)
private fun SaleList.sales() = Sales(items.map { it.record() }, totals)
private fun Sale.quote() = SaleQuote(cycleId, weightGrams, priceKopecksPerKg, amountKopecks)
private val SaleInput.storedComment get() = comment?.takeUnless { it.isBlank() }

internal fun SaleInput.matches(saved: Sale): Boolean =
    id == saved.id && cycleId == saved.cycleId && date == saved.date &&
        priceKopecksPerKg == saved.priceKopecksPerKg && storedComment == saved.comment &&
        when (val requested = mass) {
            is Manual -> requested.grams == saved.weightGrams
            is AllAvailable -> requested.confirmed == saved.quote()
            KeepOriginal -> false
        }

internal fun SaleConsent.requestUnlessAccepted(accepted: SaleConsent?) =
    if (required.isNotEmpty() && this != accepted) SeasonRequired(this) else null

class SaleRepositoryImpl @Inject constructor(
    private val database: AgroLedgerDatabase,
    private val clocks: Provider<Clock>,
) : SaleRepository {
    private val dao = database.saleDao()
    private val reader = SaleReader(database)

    override fun observeById(id: UUID) = reader.observeDetailsById(id).map { it?.record() }
    override fun observeByCycle(cycleId: UUID) = reader.observeByCycle(cycleId).map { it.sales() }
    override fun observeBySeason(seasonId: UUID) = reader.observeBySeason(seasonId).map { it.sales() }
    override fun observeStock(cycleIds: Set<UUID>) = reader.observeStock(cycleIds.toSet()).map { it.balances }

    override suspend fun create(input: SaleInput, consent: SaleConsent?) = save(input, null, consent)

    override suspend fun update(input: SaleInput, expectedRevision: Long, consent: SaleConsent?) =
        save(input, expectedRevision, consent)

    private suspend fun status(seasonId: UUID) =
        database.seasonDao().findById(seasonId)?.let { SeasonConfirmation(it.id, it.status) }

    private suspend fun save(
        input: SaleInput,
        expected: Long?,
        consent: SaleConsent?,
    ): SaleResult<SaleVersion> = write {
        val old = reader.findById(input.id)
        if (expected == null && old != null) {
            return@write if (input.matches(old.sale)) Success(old.version()) else Failure(UUID_CONFLICT)
        }
        if (expected != null) {
            if (old == null) return@write Failure(NOT_FOUND)
            if (old.revision != expected) return@write Failure(STALE_REVISION)
        }
        val original = old?.sale
        val ids = setOfNotNull(original?.cycleId, input.cycleId)
        val snapshot = reader.readStock(ids)
        if (snapshot.balances.keys != ids) return@write Failure(CYCLE_NOT_FOUND)
        val seasons = mutableMapOf<UUID, SeasonConfirmation>()
        for (cycle in snapshot.cycles) {
            seasons[cycle.id] = status(cycle.seasonId) ?: return@write Failure(SEASON_NOT_FOUND)
        }
        val clock = clocks.get()
        val decision = SaleRules.check(snapshot.balances, original, input.cycleId, input.mass,
            input.priceKopecksPerKg, input.date, clock)
        when (decision) {
            is SaleDecision.Rejected -> return@write Invalid(decision)
            is SaleDecision.Reconfirm -> return@write Reconfirm(decision.quote)
            is SaleDecision.Ready -> Unit
        }
        val quote = decision.quote
        val unchanged = original != null && original.quote() == quote &&
            original.date == input.date && original.comment == input.storedComment
        if (!unchanged && expected == Long.MAX_VALUE) return@write Failure(REVISION_LIMIT)
        SaleConsent(input.id, expected, input, quote, original?.let { seasons.getValue(it.cycleId) },
            seasons.getValue(input.cycleId)).requestUnlessAccepted(consent)?.let { return@write it }
        if (unchanged) return@write Success(checkNotNull(old).version())

        val now = clock.instant()
        if (expected == null) {
            val row = SaleEntity(input.id, input.cycleId, quote.weightGrams, quote.priceKopecksPerKg,
                input.date, input.storedComment, now, now, revision = 1)
            check(dao.insert(row) == 1)
        } else {
            val count = dao.updateIfRevision(input.id, expected, input.cycleId, quote.weightGrams,
                quote.priceKopecksPerKg, input.date, input.storedComment, now)
            if (count == 0) missed(input.id)
            check(count == 1)
        }
        reader.verifyStock(StockResult.Ready(decision.balances))
        Success(checkNotNull(reader.findById(input.id)).version())
    }

    override suspend fun delete(
        id: UUID,
        expectedRevision: Long,
        confirmed: SaleDeletion?,
        consent: SaleConsent?,
    ): SaleResult<Unit> = write {
        val old = reader.findById(id) ?: return@write Failure(NOT_FOUND)
        if (old.revision != expectedRevision) return@write Failure(STALE_REVISION)
        val snapshot = reader.readStock(setOf(old.sale.cycleId))
        val cycle = snapshot.cycles.singleOrNull() ?: return@write Failure(CYCLE_NOT_FOUND)
        val source = status(cycle.seasonId) ?: return@write Failure(SEASON_NOT_FOUND)
        val prediction = StockCalculator.sale(snapshot.balances, old.sale, null)
        if (prediction is StockResult.Failure) return@write Invalid(SaleDecision.InvalidStock(prediction))
        val deletion = SaleDeletion(id, expectedRevision)
        if (confirmed != deletion) return@write DeleteRequired(deletion)
        SaleConsent(id, expectedRevision, null, old.sale.quote(), source, null)
            .requestUnlessAccepted(consent)?.let { return@write it }
        val count = dao.deleteIfRevision(id, expectedRevision)
        if (count == 0) missed(id)
        check(count == 1)
        reader.verifyStock(prediction as StockResult.Ready)
        Success(Unit)
    }

    private class MissedWrite(val reason: SaleFailure) : RuntimeException()

    private suspend fun missed(id: UUID): Nothing =
        throw MissedWrite(if (reader.findById(id) == null) NOT_FOUND else STALE_REVISION)

    private suspend fun <T> write(block: suspend () -> SaleResult<T>): SaleResult<T> = try {
        database.withTransaction(block)
    } catch (error: MissedWrite) {
        Failure(error.reason)
    }
}
