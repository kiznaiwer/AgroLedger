package com.example.agroledger.domain.model

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class Sale(
    val id: UUID,
    val cycleId: UUID,
    val weightGrams: Long,
    val priceKopecksPerKg: Long,
    val date: LocalDate,
    val comment: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    val amountKopecks: Long = when (val amount = SaleCalculator.calculate(weightGrams, priceKopecksPerKg)) {
        is SaleAmount.Valid -> amount.kopecks
        is SaleAmount.Error -> throw IllegalArgumentException(amount.name)
    }
}

data class SaleTotals(
    val totalGrams: BigInteger,
    val totalKopecks: BigInteger,
) {
    companion object {
        fun calculate(sales: Iterable<Sale>): SaleTotals {
            var grams = BigInteger.ZERO
            var kopecks = BigInteger.ZERO
            for (sale in sales) {
                grams += sale.weightGrams.toBigInteger()
                kopecks += sale.amountKopecks.toBigInteger()
            }
            return SaleTotals(grams, kopecks)
        }
    }
}
