package com.example.agroledger.data.local

import androidx.room.withTransaction
import com.example.agroledger.data.mapper.toDetails
import com.example.agroledger.data.mapper.toDomain
import com.example.agroledger.data.mapper.toVersionedSale
import com.example.agroledger.domain.model.Harvest
import com.example.agroledger.domain.model.ProductionCycle
import com.example.agroledger.domain.model.ProductionCycleDetails
import com.example.agroledger.domain.model.Sale
import com.example.agroledger.domain.model.SaleTotals
import com.example.agroledger.domain.validation.StockCalculator
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal class SaleDataException(val saleId: String, cause: Exception) :
    IllegalStateException("Invalid sales row $saleId: ${cause.message}", cause)

internal data class VersionedSale(val sale: Sale, val revision: Long)

internal data class SaleDetails(val entry: VersionedSale, val source: ProductionCycleDetails)

internal data class SaleList(val items: List<SaleDetails>) {
    val totals = SaleTotals.calculate(items.map { it.entry.sale })
}

internal data class StockSnapshot(
    val cycles: List<ProductionCycle>,
    val harvests: List<Harvest>,
    val sales: List<VersionedSale>,
) {
    val balances = StockCalculator.balances(
        cycles.mapTo(mutableSetOf()) { it.id }, harvests, sales.map { it.sale },
    )
}

internal class SaleReader(private val db: AgroLedgerDatabase) {
    private val dao = db.saleDao()

    suspend fun findById(id: UUID): VersionedSale? = dao.findById(id)?.toVersionedSale()

    suspend fun findDetailsById(id: UUID): SaleDetails? = dao.findDetailsById(id)?.toDetails()

    fun observeDetailsById(id: UUID): Flow<SaleDetails?> =
        dao.observeDetailsById(id).map { it?.toDetails() }

    fun observeByCycle(cycleId: UUID): Flow<SaleList> =
        dao.observeByCycle(cycleId).map { rows -> SaleList(rows.map { it.toDetails() }) }

    fun observeBySeason(seasonId: UUID): Flow<SaleList> =
        dao.observeBySeason(seasonId).map { rows -> SaleList(rows.map { it.toDetails() }) }

    suspend fun readStock(cycleIds: Set<UUID>): StockSnapshot = db.withTransaction {
        // Stay below the SQLite bind limit even when observing a large set of positions.
        val batches = cycleIds.chunked(900)
        val cycles = batches.flatMap { dao.cyclesForStock(it) }
        val found = cycles.map { it.id }.chunked(900)
        val harvests = found.flatMap { dao.harvestsForStock(it) }
        val sales = found.flatMap { dao.salesForStock(it) }
        StockSnapshot(
            cycles.map { it.toDomain() },
            harvests.map {
                check(it.weightGrams > 0) { "Invalid harvest weight for ${it.id}" }
                it.toDomain()
            },
            sales.map { it.toVersionedSale() },
        )
    }

    fun observeStock(cycleIds: Set<UUID>): Flow<StockSnapshot> =
        db.invalidationTracker.createFlow("production_cycles", "harvests", "sales")
            .map { readStock(cycleIds) }
}
