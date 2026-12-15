package com.example.agroledger.domain.validation

import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.validation.MassUnit.*
import java.math.BigInteger
import java.time.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class HarvestInputTest {
    @Test
    fun acceptsOneGramAndBothSeparators() {
        assertEquals(MassInput.Valid(1), KILOGRAM.parse(" 0,001 "))
        assertEquals(MassInput.Valid(1), TONNE.parse("0.000001"))
        assertEquals(MassInput.Valid(12050), TONNE.parse("0,012050"))
        assertEquals(MassInput.Valid(12050), KILOGRAM.parse("012.05"))
        assertEquals(MassInput.Valid(1000), KILOGRAM.parse("1"))
        assertEquals(MassInput.Valid(1000000), TONNE.parse("1"))
    }

    @Test
    fun unitsRoundTripThroughExactGrams() {
        for (grams in listOf(1L, 10, 999, 1000, 1001, 1000000, 9007199254740993, Long.MAX_VALUE)) {
            for (unit in MassUnit.entries) {
                val text = unit.format(grams)
                assertEquals(MassInput.Valid(grams), unit.parse(text))
                assertEquals(text, unit.format(BigInteger.valueOf(grams)))
            }
        }
        assertEquals("0,000001", TONNE.format(1))
        assertEquals("1000", KILOGRAM.format(1000000))
        assertEquals("9223372036854775,807", KILOGRAM.format(Long.MAX_VALUE))
        assertEquals("9223372036854,775807", TONNE.format(Long.MAX_VALUE))
    }

    @Test
    fun rejectsOverflowAndExcessPrecisionEvenForTrailingZero() {
        for ((unit, limit) in listOf(KILOGRAM to "9223372036854775.80", TONNE to "9223372036854.77580")) {
            assertEquals(MassInput.Valid(Long.MAX_VALUE), unit.parse(limit + "7"))
            assertEquals(MassInput.Invalid(MassError.OVERFLOW), unit.parse(limit + "8"))
            assertEquals(MassInput.Invalid(MassError.OVERFLOW), unit.parse("9".repeat(100)))
            assertEquals(MassInput.Invalid(MassError.PRECISION), unit.parse(limit + "70"))
        }
        assertEquals(MassInput.Invalid(MassError.PRECISION), KILOGRAM.parse("0,0001"))
        assertEquals(MassInput.Invalid(MassError.PRECISION), TONNE.parse("0.0000001"))
    }

    @Test
    fun rejectsZeroNegativeEmptyAndMalformedText() {
        for (unit in MassUnit.entries) {
            assertEquals(MassInput.Invalid(MassError.EMPTY), unit.parse(" \t"))
            assertEquals(MassInput.Invalid(MassError.ZERO), unit.parse("00,000"))
            assertEquals(MassInput.Invalid(MassError.NEGATIVE), unit.parse("-1"))
            for (text in listOf(".", ",2", "1,", "+1", "1.0,1", "1e2", "1 000", "NaN", "2 кг")) {
                assertEquals(text, MassInput.Invalid(MassError.FORMAT), unit.parse(text))
            }
        }
    }

    private val now = Instant.parse("2026-01-01T21:00:00Z")
    private val today = LocalDate.of(2026, 1, 2)

    @Test
    fun dateChecksIncludeLocalTodayAndLatestHarvest() {
        val clock = Clock.fixed(now, ZoneOffset.ofHours(3))
        val utc = clock.withZone(ZoneOffset.UTC)
        assertNull(validateHarvest(1, today, clock))
        assertNull(validateCompletion(today, today, clock))
        assertEquals(HarvestFieldError.FUTURE_DATE, validateHarvest(1, today, utc))
        assertEquals(HarvestFieldError.FUTURE_DATE, validateCompletion(today, null, utc))
        assertEquals(HarvestFieldError.BEFORE_LAST_HARVEST, validateCompletion(today.minusDays(1), today, clock))
        assertEquals(HarvestFieldError.NON_POSITIVE_WEIGHT, validateHarvest(0, today, clock))
        assertEquals(HarvestFieldError.NON_POSITIVE_WEIGHT, validateHarvest(Long.MIN_VALUE, today, clock))
    }

    @Test
    fun listComputesExactTotalsFromOnlyItsOwnRows() {
        val cycle = UUID.randomUUID()
        val crop = UUID.randomUUID()
        val season = UUID.randomUUID()
        val rows = List(2) {
            val item = Harvest(UUID.randomUUID(), cycle, Long.MAX_VALUE, today, null, now, now)
            HarvestDetails(item, crop, "Лён", null, null, season, "Лето", SeasonStatus.ACTIVE)
        }
        val list = HarvestList(rows)
        assertEquals(BigInteger("18446744073709551614"), list.totalGrams)
        assertEquals("18446744073709551,614", KILOGRAM.format(list.totalGrams))
        assertEquals("18446744073709,551614", TONNE.format(list.totalGrams))
        assertEquals(BigInteger.valueOf(Long.MAX_VALUE), list.copy(items = rows.take(1)).totalGrams)
        assertEquals(BigInteger.ZERO, HarvestList(emptyList()).totalGrams)
    }
}
