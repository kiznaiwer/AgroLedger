package com.example.agroledger.domain.validation

import com.example.agroledger.domain.model.Harvest
import com.example.agroledger.domain.model.Sale
import java.math.BigInteger
import java.util.UUID

data class StockEntry(val cycleId: UUID, val weightGrams: Long)

data class HarvestChange(val cycleId: UUID, val mass: HarvestMass)

sealed interface StockResult {
    data class Ready(val balances: Map<UUID, BigInteger>) : StockResult

    sealed interface Failure : StockResult
    data object MissingOriginal : Failure
    data object EmptyChange : Failure
    data class InvalidMass(val error: MassError) : Failure
    data class MissingCycle(val cycleId: UUID) : Failure
    data class Shortage(val cycleId: UUID, val missingGrams: BigInteger) : Failure
}

object StockCalculator {
    fun balances(
        cycleIds: Set<UUID>,
        harvests: Iterable<Harvest>,
        sales: Iterable<Sale>,
    ): Map<UUID, BigInteger> {
        val totals = cycleIds.associateWith { BigInteger.ZERO }.toMutableMap()
        for (harvest in harvests) {
            val current = totals[harvest.cycleId] ?: continue
            totals[harvest.cycleId] = current + harvest.weightGrams.toBigInteger()
        }
        for (sale in sales) {
            val current = totals[sale.cycleId] ?: continue
            totals[sale.cycleId] = current - sale.weightGrams.toBigInteger()
        }
        return totals
    }

    fun sale(
        balances: Map<UUID, BigInteger>,
        original: Sale?,
        replacement: StockEntry?,
    ): StockResult = change(
        balances, original?.let { StockEntry(it.cycleId, it.weightGrams) }, replacement, isSale = true,
    )

    fun harvest(
        balances: Map<UUID, BigInteger>,
        original: Harvest?,
        replacement: HarvestChange?,
    ): StockResult {
        val old = original?.let { StockEntry(it.cycleId, it.weightGrams) }
        val new = replacement?.let {
            val grams = when (val mass = it.mass) {
                is Manual -> {
                    ManualMass.validate(mass.grams)?.let { error -> return StockResult.InvalidMass(error) }
                    mass.grams
                }
                KeepOriginal -> old?.weightGrams ?: return StockResult.MissingOriginal
            }
            StockEntry(it.cycleId, grams)
        }
        return change(balances, old, new, isSale = false)
    }

    private fun change(
        balances: Map<UUID, BigInteger>,
        original: StockEntry?,
        replacement: StockEntry?,
        isSale: Boolean,
    ): StockResult {
        if (original == null && replacement == null) return StockResult.EmptyChange
        val after = mutableMapOf<UUID, BigInteger>()
        for (entry in listOfNotNull(original, replacement)) {
            if (entry.weightGrams < 0) return StockResult.InvalidMass(MassError.NEGATIVE)
            if (entry.weightGrams == 0L) return StockResult.InvalidMass(MassError.ZERO)
            after[entry.cycleId] = balances[entry.cycleId] ?: return StockResult.MissingCycle(entry.cycleId)
        }

        // Undo and replace before checking the final balance, including same-cycle edits.
        if (original != null) {
            val grams = original.weightGrams.toBigInteger()
            after[original.cycleId] = after.getValue(original.cycleId) + if (isSale) grams else -grams
        }
        if (replacement != null) {
            val grams = replacement.weightGrams.toBigInteger()
            after[replacement.cycleId] = after.getValue(replacement.cycleId) + if (isSale) -grams else grams
        }
        for ((id, grams) in after) {
            if (grams.signum() < 0) return StockResult.Shortage(id, -grams)
        }
        return StockResult.Ready(after)
    }
}
