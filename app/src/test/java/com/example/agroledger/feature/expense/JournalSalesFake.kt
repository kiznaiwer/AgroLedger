package com.example.agroledger.feature.expense

import com.example.agroledger.domain.model.SaleTotals
import com.example.agroledger.domain.repository.*
import java.util.UUID
import kotlinx.coroutines.flow.*

internal class JournalSalesFake : SaleRepository {
    class Source {
        // null holds back the first emission, distinct from an observed empty list.
        val result = MutableStateFlow<Result<List<SaleRecord>>?>(Result.success(emptyList()))
        fun send(vararg rows: SaleRecord) { result.value = Result.success(rows.toList()) }
        fun observe() = result.filterNotNull().map { response ->
            val rows = response.getOrThrow()
            Sales(rows, SaleTotals.calculate(rows.map { it.entry.sale }))
        }
    }

    private val seasons = mutableMapOf<UUID, Source>()
    private val cycles = mutableMapOf<UUID, Source>()
    fun season(id: UUID) = seasons.getOrPut(id) { Source() }
    fun cycle(id: UUID) = cycles.getOrPut(id) { Source() }
    override fun observeBySeason(seasonId: UUID) = season(seasonId).observe()
    override fun observeByCycle(cycleId: UUID) = cycle(cycleId).observe()
    var byId: (UUID) -> Flow<SaleRecord?> = { error("unexpected") }
    override fun observeById(id: UUID) = byId(id)
    override fun observeStock(cycleIds: Set<UUID>) = error("unexpected")
    override suspend fun create(input: SaleInput, consent: SaleConsent?) = error("unexpected")
    override suspend fun update(input: SaleInput, expectedRevision: Long, consent: SaleConsent?) = error("unexpected")
    override suspend fun delete(id: UUID, expectedRevision: Long, confirmed: SaleDeletion?, consent: SaleConsent?) =
        error("unexpected")
}
