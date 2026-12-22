package com.example.agroledger.domain.validation

import com.example.agroledger.domain.model.Sale
import com.example.agroledger.domain.model.SaleAmount
import com.example.agroledger.domain.model.SaleCalculator
import java.math.BigInteger
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

data class SaleQuote(
    val cycleId: UUID,
    val weightGrams: Long,
    val priceKopecksPerKg: Long,
    val amountKopecks: Long,
)

sealed interface SaleDecision {
    data class Ready(val quote: SaleQuote, val balances: Map<UUID, BigInteger>) : SaleDecision
    data class Reconfirm(val quote: SaleQuote) : SaleDecision

    sealed interface Rejected : SaleDecision
    data object FutureDate : Rejected
    data object NonPositivePrice : Rejected
    data class InvalidStock(val reason: StockResult.Failure) : Rejected
    data class InvalidAmount(val reason: SaleAmount.Error) : Rejected
    data class InsufficientStock(
        val cycleId: UUID,
        val availableGrams: BigInteger,
        val missingGrams: BigInteger,
    ) : Rejected
    data class NoStock(val cycleId: UUID) : Rejected
    data class WeightOverflow(val availableGrams: BigInteger) : Rejected
}

object SaleRules {
    fun check(
        balances: Map<UUID, BigInteger>,
        original: Sale?,
        cycleId: UUID,
        mass: SaleMass,
        priceKopecksPerKg: Long,
        date: LocalDate,
        clock: Clock,
    ): SaleDecision {
        if (priceKopecksPerKg <= 0) return SaleDecision.NonPositivePrice
        if (date > LocalDate.now(clock)) return SaleDecision.FutureDate
        if (original != null && original.cycleId !in balances) {
            return SaleDecision.InvalidStock(StockResult.MissingCycle(original.cycleId))
        }
        val current = balances[cycleId]
            ?: return SaleDecision.InvalidStock(StockResult.MissingCycle(cycleId))
        val available = if (original != null && original.cycleId == cycleId) {
            current + original.weightGrams.toBigInteger()
        } else {
            current
        }
        val grams = when (mass) {
            is Manual -> {
                ManualMass.validate(mass.grams)?.let {
                    return SaleDecision.InvalidStock(StockResult.InvalidMass(it))
                }
                mass.grams
            }
            KeepOriginal -> original?.weightGrams
                ?: return SaleDecision.InvalidStock(StockResult.MissingOriginal)
            is AllAvailable -> {
                if (available.signum() <= 0) return SaleDecision.NoStock(cycleId)
                if (available > Long.MAX_VALUE.toBigInteger()) return SaleDecision.WeightOverflow(available)
                available.toLong()
            }
        }
        val after = when (val stock = StockCalculator.sale(balances, original, StockEntry(cycleId, grams))) {
            is StockResult.Ready -> stock.balances
            is StockResult.Failure -> {
                if (stock is StockResult.Shortage && stock.cycleId == cycleId) {
                    return SaleDecision.InsufficientStock(cycleId, available, stock.missingGrams)
                }
                return SaleDecision.InvalidStock(stock)
            }
        }
        val kopecks = when (val amount = SaleCalculator.calculate(grams, priceKopecksPerKg)) {
            is SaleAmount.Valid -> amount.kopecks
            is SaleAmount.Error -> return SaleDecision.InvalidAmount(amount)
        }
        val quote = SaleQuote(cycleId, grams, priceKopecksPerKg, kopecks)
        if (mass is AllAvailable && mass.confirmed != quote) return SaleDecision.Reconfirm(quote)
        return SaleDecision.Ready(quote, after)
    }
}
