package com.example.agroledger.ui.formatting

import com.example.agroledger.domain.validation.AreaInput
import com.example.agroledger.domain.validation.AreaUnit
import com.example.agroledger.domain.validation.MassInput
import com.example.agroledger.domain.validation.MassUnit
import java.math.BigDecimal
import java.math.BigInteger

internal fun formatMass(grams: Long) = formatMass(BigInteger.valueOf(grams))

internal fun formatMass(grams: BigInteger) = display(MassUnit.TONNE.format(grams), "т")

internal fun formatArea(squareMeters: Long) = formatArea(BigInteger.valueOf(squareMeters))

internal fun formatArea(squareMeters: BigInteger): String {
    val hectares = BigDecimal(squareMeters, 4).stripTrailingZeros().toPlainString()
    return display(hectares.replace('.', ','), "га")
}

// Display only: U+2212 minus, U+00A0 between digit groups, U+0020 before the unit.
private fun display(decimal: String, unit: String): String = buildString {
    if (decimal.startsWith('-')) append('−')
    val unsigned = decimal.removePrefix("-")
    val integer = unsigned.substringBefore(',')
    integer.forEachIndexed { index, digit ->
        if (index > 0 && (integer.length - index) % 3 == 0) append('\u00A0')
        append(digit)
    }
    append(unsigned.substring(integer.length))
    append(' ')
    append(unit)
}

// Editable values stay ungrouped. Null leaves the caller's text and selected unit intact.
internal fun convertMass(input: String, from: MassUnit, to: MassUnit): String? {
    val parsed = from.parse(input) as? MassInput.Valid ?: return null
    return to.format(parsed.grams)
}

internal fun convertArea(input: String, from: AreaUnit, to: AreaUnit): String? {
    val parsed = from.parse(input) as? AreaInput.Valid ?: return null
    return to.format(parsed.squareMeters).replace('.', ',')
}

internal fun massEquivalent(input: String, unit: MassUnit): String? {
    val target = when (unit) {
        MassUnit.KILOGRAM -> MassUnit.TONNE
        MassUnit.TONNE -> MassUnit.KILOGRAM
    }
    val converted = convertMass(input, unit, target) ?: return null
    return display(converted, if (target == MassUnit.TONNE) "т" else "кг")
}

internal fun areaEquivalent(input: String, unit: AreaUnit): String? {
    val target = when (unit) {
        AreaUnit.SQUARE_METER, AreaUnit.ARE -> AreaUnit.HECTARE
        AreaUnit.HECTARE -> AreaUnit.ARE
    }
    val converted = convertArea(input, unit, target) ?: return null
    return display(converted, if (target == AreaUnit.HECTARE) "га" else "сот.")
}
