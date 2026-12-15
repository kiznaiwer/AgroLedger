package com.example.agroledger.domain.validation

import java.math.BigDecimal
import java.math.BigInteger
import java.time.Clock
import java.time.LocalDate

enum class MassError { EMPTY, ZERO, NEGATIVE, FORMAT, PRECISION, OVERFLOW }

sealed interface MassInput {
    data class Valid(val grams: Long) : MassInput
    data class Invalid(val error: MassError) : MassInput
}

enum class MassUnit(private val scale: Int) {
    KILOGRAM(3), TONNE(6);

    fun parse(input: String): MassInput {
        val value = input.trim()
        if (value.isEmpty()) return MassInput.Invalid(MassError.EMPTY)
        if (value.startsWith('-')) return MassInput.Invalid(MassError.NEGATIVE)
        if (!decimal.matches(value)) return MassInput.Invalid(MassError.FORMAT)
        val parts = value.split(',', '.')
        val fraction = parts.getOrElse(1) { "" }
        if (fraction.length > scale) return MassInput.Invalid(MassError.PRECISION)
        val grams = (parts.first() + fraction.padEnd(scale, '0')).toLongOrNull()
            ?: return MassInput.Invalid(MassError.OVERFLOW)
        if (grams == 0L) return MassInput.Invalid(MassError.ZERO)
        return MassInput.Valid(grams)
    }

    fun format(grams: Long) = format(BigInteger.valueOf(grams))

    fun format(grams: BigInteger): String =
        BigDecimal(grams, scale).stripTrailingZeros().toPlainString().replace('.', ',')

    companion object {
        private val decimal = Regex("[0-9]+([.,][0-9]+)?")
    }
}

enum class HarvestFieldError { NON_POSITIVE_WEIGHT, FUTURE_DATE, BEFORE_LAST_HARVEST }

fun validateHarvest(weightGrams: Long, date: LocalDate, clock: Clock): HarvestFieldError? = when {
    weightGrams <= 0 -> HarvestFieldError.NON_POSITIVE_WEIGHT
    date > LocalDate.now(clock) -> HarvestFieldError.FUTURE_DATE
    else -> null
}

fun validateCompletion(date: LocalDate, latest: LocalDate?, clock: Clock): HarvestFieldError? = when {
    date > LocalDate.now(clock) -> HarvestFieldError.FUTURE_DATE
    latest != null && date < latest -> HarvestFieldError.BEFORE_LAST_HARVEST
    else -> null
}
