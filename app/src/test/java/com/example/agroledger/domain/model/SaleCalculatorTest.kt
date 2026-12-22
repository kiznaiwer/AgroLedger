package com.example.agroledger.domain.model

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SaleCalculatorTest {
    private fun sale(grams: Long, price: Long) = Sale(
        UUID.randomUUID(), UUID.randomUUID(), grams, price, LocalDate.of(2026, 1, 1),
        null, Instant.EPOCH, Instant.EPOCH,
    )

    @Test
    fun T07_halfDownAtHalfAKopeck() {
        assertEquals(SaleAmount.Valid(1), SaleCalculator.calculate(1499, 1))
        assertEquals(SaleAmount.Valid(1), SaleCalculator.calculate(1500, 1))
        assertEquals(SaleAmount.Valid(2), SaleCalculator.calculate(1501, 1))
    }

    @Test
    fun T08_totalsAddRoundedTransactions() {
        val sales = List(2) { sale(125, 260) }
        assertEquals(listOf(32L, 32L), sales.map { it.amountKopecks })
        assertEquals(SaleTotals(BigInteger("250"), BigInteger("64")), SaleTotals.calculate(sales))
        assertEquals(SaleAmount.Valid(65), SaleCalculator.calculate(250, 260))
        assertEquals(65L, sales.first().copy(weightGrams = 250).amountKopecks)
    }

    @Test
    fun T09_rejectsZeroAfterRounding() {
        assertEquals(SaleAmount.Error.ZeroAmount, SaleCalculator.calculate(500, 1))
        assertEquals(SaleAmount.Valid(1), SaleCalculator.calculate(501, 1))
    }

    @Test
    fun T10_checksLongLimitAfterExactMultiplication() {
        assertEquals(SaleAmount.Valid(Long.MAX_VALUE), SaleCalculator.calculate(1000, Long.MAX_VALUE))
        assertEquals(SaleAmount.Error.AmountOverflow, SaleCalculator.calculate(1001, Long.MAX_VALUE))
    }

    @Test
    fun T11_emptyAndBeyondLongTotals() {
        assertEquals(SaleTotals(BigInteger.ZERO, BigInteger.ZERO), SaleTotals.calculate(emptyList()))
        val twiceMax = BigInteger("18446744073709551614")
        assertEquals(SaleTotals(twiceMax, twiceMax), SaleTotals.calculate(List(2) { sale(Long.MAX_VALUE, 1000) }))
    }
}
