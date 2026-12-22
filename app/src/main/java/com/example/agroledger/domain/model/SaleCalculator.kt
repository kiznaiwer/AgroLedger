package com.example.agroledger.domain.model

import java.math.BigInteger

sealed interface SaleAmount {
    data class Valid(val kopecks: Long) : SaleAmount

    enum class Error : SaleAmount {
        NonPositiveWeight, NonPositivePrice, ZeroAmount, AmountOverflow
    }
}

object SaleCalculator {
    private val gramsPerKg = BigInteger.valueOf(1000)
    private val half = BigInteger.valueOf(500)

    fun calculate(weightGrams: Long, priceKopecksPerKg: Long): SaleAmount {
        if (weightGrams <= 0) return SaleAmount.Error.NonPositiveWeight
        if (priceKopecksPerKg <= 0) return SaleAmount.Error.NonPositivePrice

        val product = weightGrams.toBigInteger() * priceKopecksPerKg.toBigInteger()
        val (whole, remainder) = product.divideAndRemainder(gramsPerKg)
        // HALF_DOWN: an exact half kopeck stays with the lower integer.
        val rounded = if (remainder > half) whole + BigInteger.ONE else whole
        if (rounded.signum() == 0) return SaleAmount.Error.ZeroAmount
        if (rounded > Long.MAX_VALUE.toBigInteger()) return SaleAmount.Error.AmountOverflow
        return SaleAmount.Valid(rounded.toLong())
    }
}
