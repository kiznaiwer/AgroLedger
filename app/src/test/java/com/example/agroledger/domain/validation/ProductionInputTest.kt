package com.example.agroledger.domain.validation

import com.example.agroledger.domain.validation.AreaUnit.*
import org.junit.Assert.*
import org.junit.Test

class ProductionInputTest {
    @Test
    fun namesPreserveCaseAndCanonicalizeWhitespaceAndUnicode() {
        val name = CatalogName.parse(" \tСве\u0308Кла\u00a0 \n 237  ")!!
        assertEquals("СвёКла 237", name.display)
        assertEquals(CatalogName.parse("СВЁКЛА 237")!!.key, name.key)
        assertNotEquals("свекла 237", name.key)
        assertEquals("i", CatalogName.parse("I")!!.key)
        assertNull(CatalogName.parse("\t \u00a0\n"))
        assertNull(CatalogName.parse(""))
    }

    @Test
    fun convertsExactDecimals() {
        assertEquals(AreaInput.Valid(1525), ARE.parse("15,25"))
        assertEquals(AreaInput.Valid(1525), HECTARE.parse("0,1525"))
        assertEquals(AreaInput.Valid(23500), HECTARE.parse("2.35"))
        assertEquals(AreaInput.Valid(1), HECTARE.parse("0,0001"))
        assertEquals("15.25", ARE.format(1525))
        assertEquals("0.1525", HECTARE.format(1525))
    }

    @Test
    fun roundTripsEntireRangeWithoutRounding() {
        for (unit in AreaUnit.entries) {
            for (meters in listOf(0L, 1L, 10000L, 1525L, Long.MAX_VALUE)) {
                assertEquals(AreaInput.Valid(meters), unit.parse(unit.format(meters)))
            }
        }
        assertEquals(AreaInput.Valid(Long.MAX_VALUE), SQUARE_METER.parse("9223372036854775807"))
    }

    @Test
    fun rejectsInvalidInput() {
        assertFalse(isValidArea(-1))
        assertEquals(AreaInput.Invalid(AreaError.EMPTY), ARE.parse(" "))
        assertEquals(AreaInput.Invalid(AreaError.NEGATIVE), ARE.parse("-1"))
        for (bad in listOf("1e2", ".2", "1,", "1 2", "+2", "1.2,3")) {
            assertEquals(AreaInput.Invalid(AreaError.FORMAT), ARE.parse(bad))
        }
        assertEquals(AreaInput.Invalid(AreaError.PRECISION), HECTARE.parse("0,00001"))
        assertEquals(AreaInput.Invalid(AreaError.PRECISION), ARE.parse("1.000"))
        assertEquals(AreaInput.Invalid(AreaError.PRECISION), SQUARE_METER.parse("1.0"))
        assertEquals(AreaInput.Invalid(AreaError.OVERFLOW), SQUARE_METER.parse("9223372036854775808"))
        assertEquals(AreaInput.Invalid(AreaError.OVERFLOW), HECTARE.parse("922337203685477.5808"))
    }
}
