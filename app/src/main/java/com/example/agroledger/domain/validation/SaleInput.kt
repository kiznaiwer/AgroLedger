package com.example.agroledger.domain.validation

object ManualMass {
    private val decimal = Regex("[0-9]+[.,]([0-9]+)")

    fun parse(input: String, unit: MassUnit): MassInput {
        val value = input.trim()
        val fraction = decimal.matchEntire(value)?.groupValues?.get(1)
        if (fraction != null && (unit == MassUnit.KILOGRAM || fraction.length > 3)) {
            return MassInput.Invalid(MassError.PRECISION)
        }
        return unit.parse(value)
    }

    fun validate(grams: Long): MassError? = when {
        grams < 0 -> MassError.NEGATIVE
        grams == 0L -> MassError.ZERO
        grams % 1000L != 0L -> MassError.PRECISION
        else -> null
    }
}

sealed interface SalePrice {
    data class Valid(val kopecksPerKg: Long) : SalePrice
    data class Invalid(val error: MoneyError) : SalePrice
    data object Zero : SalePrice

    companion object {
        fun parse(input: String): SalePrice = when (val price = Byn.parse(input)) {
            is MoneyInput.Invalid -> Invalid(price.error)
            is MoneyInput.Valid -> if (price.kopecks == 0L) Zero else Valid(price.kopecks)
        }
    }
}

sealed interface SaleMass
sealed interface HarvestMass : SaleMass
data class Manual(val grams: Long) : HarvestMass
data object KeepOriginal : HarvestMass
data class AllAvailable(val confirmed: SaleQuote? = null) : SaleMass
