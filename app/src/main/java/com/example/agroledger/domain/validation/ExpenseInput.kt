package com.example.agroledger.domain.validation

import java.math.BigDecimal
import java.math.BigInteger
import java.time.Clock
import java.time.LocalDate

enum class MoneyError { EMPTY, NEGATIVE, FORMAT, PRECISION, OVERFLOW }

sealed interface MoneyInput {
    data class Valid(val kopecks: Long) : MoneyInput
    data class Invalid(val error: MoneyError) : MoneyInput
}

object Byn {
    private val decimal = Regex("[0-9]+([.,][0-9]+)?")

    fun parse(input: String): MoneyInput {
        val value = input.trim()
        if (value.isEmpty()) return MoneyInput.Invalid(MoneyError.EMPTY)
        if (value.startsWith('-')) return MoneyInput.Invalid(MoneyError.NEGATIVE)
        if (!decimal.matches(value)) return MoneyInput.Invalid(MoneyError.FORMAT)
        val parts = value.split(',', '.')
        val fraction = parts.getOrElse(1) { "" }
        if (fraction.length > 2) return MoneyInput.Invalid(MoneyError.PRECISION)
        val kopecks = (parts.first() + fraction.padEnd(2, '0')).toLongOrNull()
            ?: return MoneyInput.Invalid(MoneyError.OVERFLOW)
        return MoneyInput.Valid(kopecks)
    }

    fun format(kopecks: Long) = format(BigInteger.valueOf(kopecks))

    fun format(kopecks: BigInteger): String {
        require(kopecks.signum() >= 0)
        return BigDecimal(kopecks, 2).toPlainString().replace('.', ',')
    }
}

enum class ExpenseFieldError { NEGATIVE_AMOUNT, FUTURE_DATE }

fun validateExpense(amountKopecks: Long, date: LocalDate, clock: Clock): ExpenseFieldError? = when {
    amountKopecks < 0 -> ExpenseFieldError.NEGATIVE_AMOUNT
    date > LocalDate.now(clock) -> ExpenseFieldError.FUTURE_DATE
    else -> null
}
