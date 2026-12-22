package com.example.agroledger.domain.validation

import com.example.agroledger.domain.validation.MassUnit.*
import java.math.BigInteger
import java.time.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SaleInputTest {
    @Test
    fun T01_wholeKilogramsAndThousandthsOfATonne() {
        assertEquals(MassInput.Valid(1000), ManualMass.parse(" 1 ", KILOGRAM))
        for (text in listOf("0,001", " 0.001\t")) {
            assertEquals(MassInput.Valid(1000), ManualMass.parse(text, TONNE))
        }
        assertEquals(MassInput.Valid(100000), ManualMass.parse("0,1", TONNE))
        assertEquals(MassInput.Valid(120000), ManualMass.parse("0.12", TONNE))
    }

    @Test
    fun T02_manualMassRejectsExtraDigitsAndMalformedNumbers() {
        for (text in listOf("1,0", "1,5", "1.00")) {
            assertEquals(MassInput.Invalid(MassError.PRECISION), ManualMass.parse(text, KILOGRAM))
        }
        for (text in listOf("0,0010", "0,0005")) {
            assertEquals(MassInput.Invalid(MassError.PRECISION), ManualMass.parse(text, TONNE))
        }
        for (unit in MassUnit.entries) {
            for ((text, error) in listOf(
                " " to MassError.EMPTY, "-1" to MassError.NEGATIVE, "0" to MassError.ZERO,
                "1e2" to MassError.FORMAT, "1," to MassError.FORMAT, "+1" to MassError.FORMAT,
            )) {
                assertEquals(text, MassInput.Invalid(error), ManualMass.parse(text, unit))
            }
        }
    }

    @Test
    fun T03_largestWholeKilogramInput() {
        assertEquals(MassInput.Valid(9223372036854775000L), ManualMass.parse("9223372036854775", KILOGRAM))
        assertEquals(MassInput.Invalid(MassError.OVERFLOW), ManualMass.parse("9223372036854776", KILOGRAM))
    }

    @Test
    fun T05_salePriceRequiresPositiveExactKopecks() {
        assertEquals(MoneyInput.Valid(0), Byn.parse("0"))
        assertEquals(SalePrice.Zero, SalePrice.parse("0"))
        assertEquals(SalePrice.Valid(1), SalePrice.parse("0,01"))
        assertEquals(SalePrice.Valid(120), SalePrice.parse("1.20"))
        assertEquals(SalePrice.Invalid(MoneyError.PRECISION), SalePrice.parse("1,200"))
        assertEquals(SalePrice.Valid(Long.MAX_VALUE), SalePrice.parse("92233720368547758,07"))
        assertEquals(SalePrice.Invalid(MoneyError.OVERFLOW), SalePrice.parse("92233720368547758,08"))
        assertEquals(SalePrice.Invalid(MoneyError.NEGATIVE), SalePrice.parse("-1"))
    }

    @Test
    fun T06_saleDateUsesLocalClockWithoutSeasonBounds() {
        val clock = Clock.fixed(Instant.parse("2026-01-01T21:00:00Z"), ZoneOffset.ofHours(3))
        val today = LocalDate.of(2026, 1, 2)
        val id = UUID.randomUUID()
        fun check(date: LocalDate, zoneClock: Clock) = SaleRules.check(
            mapOf(id to BigInteger.valueOf(1000)), null, id, Manual(1000), 1, date, zoneClock,
        )
        val ready = SaleDecision.Ready(SaleQuote(id, 1000, 1, 1), mapOf(id to BigInteger.ZERO))
        assertEquals(ready, check(today, clock))
        assertEquals(SaleDecision.FutureDate, check(today, clock.withZone(ZoneOffset.UTC)))
        assertEquals(ready, check(LocalDate.of(1999, 1, 1), clock))
    }
}
