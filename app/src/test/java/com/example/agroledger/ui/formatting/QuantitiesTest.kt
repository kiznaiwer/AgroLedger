package com.example.agroledger.ui.formatting

import com.example.agroledger.domain.validation.AreaUnit
import com.example.agroledger.domain.validation.MassUnit
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuantitiesTest {
    @Test
    fun gramsAlwaysUseTonnes() {
        assertEquals("0 т", formatMass(0))
        assertEquals("0,000001 т", formatMass(1))
        assertEquals("0,25 т", formatMass(250_000))
        assertEquals("0,999999 т", formatMass(999_999))
        assertEquals("1 т", formatMass(1_000_000))
        assertEquals("1,000001 т", formatMass(1_000_001))
        assertEquals("−1,000001 т", formatMass(-1_000_001))
        assertEquals("−0,000001 т", formatMass(-1))
    }

    @Test
    fun squareMetersAlwaysUseHectares() {
        assertEquals("0 га", formatArea(0))
        assertEquals("0,0001 га", formatArea(1))
        assertEquals("0,15 га", formatArea(1_500))
        assertEquals("1 га", formatArea(10_000))
        assertEquals("1,25 га", formatArea(12_500))
        assertEquals("−0,0001 га", formatArea(-1))
    }

    @Test
    fun longBoundsKeepEveryDigitAndSign() {
        assertEquals("9\u00A0223\u00A0372\u00A0036\u00A0854,775807 т", formatMass(Long.MAX_VALUE))
        assertEquals("−9\u00A0223\u00A0372\u00A0036\u00A0854,775808 т", formatMass(Long.MIN_VALUE))
        assertEquals("922\u00A0337\u00A0203\u00A0685\u00A0477,5807 га", formatArea(Long.MAX_VALUE))
        assertEquals("−922\u00A0337\u00A0203\u00A0685\u00A0477,5808 га", formatArea(Long.MIN_VALUE))
    }

    @Test
    fun totalsBeyondLongRetainExactFractions() {
        val total = BigInteger.TEN.pow(21) + BigInteger.ONE
        assertEquals("1\u00A0000\u00A0000\u00A0000\u00A0000\u00A0000,000001 т", formatMass(total))
        assertEquals("−100\u00A0000\u00A0000\u00A0000\u00A0000\u00A0000,0001 га", formatArea(-total))
        assertEquals("0 т", formatMass(total - total))
        assertEquals("0 га", formatArea(total - total))
    }

    @Test
    fun equivalentsFollowInputUnits() {
        assertEquals("0,000001 т", massEquivalent("0.001", MassUnit.KILOGRAM))
        assertEquals("1\u00A0000,001 кг", massEquivalent("1,000001", MassUnit.TONNE))
        assertEquals("0,0001 га", areaEquivalent("1", AreaUnit.SQUARE_METER))
        assertEquals("0,1525 га", areaEquivalent("15.25", AreaUnit.ARE))
        assertEquals("15,25 сот.", areaEquivalent("0,1525", AreaUnit.HECTARE))
        assertEquals("0 сот.", areaEquivalent("0", AreaUnit.HECTARE))
    }

    @Test
    fun manualConversionRoundTripsThroughDomainParsers() {
        for (value in listOf(1L, 1_000_001L, Long.MAX_VALUE)) {
            for (from in MassUnit.entries) for (to in MassUnit.entries) {
                val input = from.format(value)
                val result = checkNotNull(convertMass(input, from, to))
                assertEquals(to.format(value), result)
                assertEquals(input, convertMass(result, to, from))
            }
        }
        for (value in listOf(0L, 1L, 1_525L, Long.MAX_VALUE)) {
            for (from in AreaUnit.entries) for (to in AreaUnit.entries) {
                val input = from.format(value)
                val result = checkNotNull(convertArea(input, from, to))
                assertEquals(to.format(value).replace('.', ','), result)
                assertEquals(input.replace('.', ','), convertArea(result, to, from))
            }
        }
    }

    @Test
    fun invalidIncompleteAndOverflowingInputHasNoEquivalent() {
        for (bad in listOf("", " ", "1,", "-1", "1e2", "1,2.3", "9223372036854775808")) {
            for (unit in MassUnit.entries) assertNull(massEquivalent(bad, unit))
            for (unit in AreaUnit.entries) assertNull(areaEquivalent(bad, unit))
        }
        assertNull(massEquivalent("0", MassUnit.KILOGRAM))
        assertNull(massEquivalent("0.0001", MassUnit.KILOGRAM))
        assertNull(massEquivalent("0,0000001", MassUnit.TONNE))
        assertNull(massEquivalent("9223372036854,775808", MassUnit.TONNE))
        assertNull(areaEquivalent("1.0", AreaUnit.SQUARE_METER))
        assertNull(areaEquivalent("0.001", AreaUnit.ARE))
        assertNull(areaEquivalent("0,00001", AreaUnit.HECTARE))
        assertNull(areaEquivalent("922337203685477,5808", AreaUnit.HECTARE))
    }
}
