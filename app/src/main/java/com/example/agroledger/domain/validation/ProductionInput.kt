package com.example.agroledger.domain.validation

import java.math.BigDecimal
import java.text.Normalizer
import java.util.Locale

class CatalogName private constructor(val display: String) {
    val key = nfc(display.lowercase(Locale.ROOT))

    companion object {
        private fun nfc(value: String) = Normalizer.normalize(value, Normalizer.Form.NFC)

        fun parse(input: String): CatalogName? {
            val name = buildString {
                var space = false
                for (char in input) {
                    if (char.isWhitespace() || char == '\u0085') {
                        space = isNotEmpty()
                    } else {
                        if (space) append(' ')
                        append(char)
                        space = false
                    }
                }
            }
            return if (name.isEmpty()) null else CatalogName(nfc(name))
        }
    }
}

enum class AreaUnit(private val scale: Int) {
    SQUARE_METER(0), ARE(2), HECTARE(4);

    fun parse(input: String): AreaInput {
        val value = input.trim()
        if (value.isEmpty()) return AreaInput.Invalid(AreaError.EMPTY)
        if (value.startsWith('-')) return AreaInput.Invalid(AreaError.NEGATIVE)
        if (!decimal.matches(value)) return AreaInput.Invalid(AreaError.FORMAT)
        val parts = value.split(',', '.')
        val fraction = parts.getOrElse(1) { "" }
        if (fraction.length > scale) return AreaInput.Invalid(AreaError.PRECISION)
        val meters = (parts.first() + fraction.padEnd(scale, '0')).toLongOrNull()
            ?: return AreaInput.Invalid(AreaError.OVERFLOW)
        return AreaInput.Valid(meters)
    }

    fun format(squareMeters: Long): String {
        require(isValidArea(squareMeters))
        return BigDecimal.valueOf(squareMeters, scale).stripTrailingZeros().toPlainString()
    }

    companion object {
        private val decimal = Regex("[0-9]+([.,][0-9]+)?")
    }
}

fun isValidArea(squareMeters: Long) = squareMeters >= 0

enum class AreaError { EMPTY, NEGATIVE, FORMAT, PRECISION, OVERFLOW }

sealed interface AreaInput {
    data class Valid(val squareMeters: Long) : AreaInput
    data class Invalid(val error: AreaError) : AreaInput
}
