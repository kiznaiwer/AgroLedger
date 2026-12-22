package com.example.agroledger.domain.validation

import com.example.agroledger.domain.model.Harvest
import com.example.agroledger.domain.model.Sale
import java.math.BigInteger
import java.time.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class StockCalculatorTest {
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val day = LocalDate.of(2026, 1, 1)
    private val clock = Clock.fixed(Instant.parse("2026-01-03T00:00:00Z"), ZoneOffset.UTC)

    private fun harvest(grams: Long, date: LocalDate = day) = Harvest(
        UUID.randomUUID(), a, grams, date, null, Instant.EPOCH, Instant.EPOCH,
    )

    private fun sale(grams: Long, date: LocalDate) = Sale(
        UUID.randomUUID(), a, grams, 1000, date, null, Instant.EPOCH, Instant.EPOCH,
    )

    @Test
    fun T04_dateEditKeepsLegacyGramsAndManualReplacementRequiresWholeKg() {
        for (grams in listOf(1L, 100500L)) {
            val old = harvest(grams)
            val current = mapOf(a to grams.toBigInteger(), b to BigInteger.ZERO)
            val edited = old.copy(date = day.plusDays(1))
            assertNull(validateHarvest(edited.weightGrams, edited.date, clock))
            assertEquals(
                StockResult.Ready(mapOf(a to grams.toBigInteger())),
                StockCalculator.harvest(current, old, HarvestChange(edited.cycleId, KeepOriginal)),
            )
            assertEquals(
                StockResult.Ready(mapOf(a to BigInteger.ZERO, b to grams.toBigInteger())),
                StockCalculator.harvest(current, old, HarvestChange(b, KeepOriginal)),
            )
            assertEquals(
                StockResult.InvalidMass(MassError.PRECISION),
                StockCalculator.harvest(current, old, HarvestChange(a, Manual(grams))),
            )
            assertEquals(
                StockResult.Ready(mapOf(a to BigInteger("1000"))),
                StockCalculator.harvest(current, old, HarvestChange(a, Manual(1000))),
            )
        }
    }

    @Test
    fun T17_harvestReductionDeletionAndTransferRespectSales() {
        val old = harvest(100000)
        val current = mutableMapOf(a to BigInteger("40000"), b to BigInteger("7000"))
        fun change(replacement: HarvestChange?) = StockCalculator.harvest(current, old, replacement)
        assertEquals(StockResult.Ready(mapOf(a to BigInteger.ZERO)), change(HarvestChange(a, Manual(60000))))
        assertEquals(StockResult.Shortage(a, BigInteger("1000")), change(HarvestChange(a, Manual(59000))))
        assertEquals(StockResult.Shortage(a, BigInteger("60000")), change(null))
        assertEquals(StockResult.Shortage(a, BigInteger("60000")), change(HarvestChange(b, KeepOriginal)))
        assertEquals(mapOf(a to BigInteger("40000"), b to BigInteger("7000")), current)
    }

    @Test
    fun T18_checksOnlyFinalBalancesAndMovesFreeHarvestOnce() {
        val empty = mapOf(a to BigInteger.ZERO)
        assertEquals(
            StockResult.Ready(mapOf(a to BigInteger("10000"))),
            StockCalculator.harvest(empty, harvest(100000), HarvestChange(a, Manual(110000))),
        )
        assertEquals(
            StockResult.Ready(mapOf(a to BigInteger("500"), b to BigInteger("12000"))),
            StockCalculator.harvest(
                mapOf(a to BigInteger("10500"), b to BigInteger("2000")),
                harvest(10000), HarvestChange(b, KeepOriginal),
            ),
        )
        assertEquals(
            StockResult.Ready(mapOf(a to BigInteger("1000"))),
            StockCalculator.harvest(empty, null, HarvestChange(a, Manual(1000))),
        )
        assertEquals(StockResult.MissingOriginal, StockCalculator.harvest(empty, null, HarvestChange(a, KeepOriginal)))
    }

    @Test
    fun T19_usesAllDatesEvenWithNegativeInterimBalance() {
        val harvests = listOf(harvest(10000), harvest(20000, day.plusDays(2)))
        val sales = listOf(sale(7000, day.plusDays(1)), sale(5000, day))
        val interim = StockCalculator.balances(setOf(a), harvests.take(1), sales)
        assertEquals(mapOf(a to BigInteger("-2000")), interim)
        val current = StockCalculator.balances(setOf(a), harvests, sales)
        assertEquals(mapOf(a to BigInteger("18000")), current)
        assertEquals(
            SaleDecision.InsufficientStock(a, BigInteger("18000"), BigInteger("1000")),
            SaleRules.check(current, null, a, Manual(19000), 1000, day, clock),
        )
    }

    @Test
    fun T19_sumsBeyondLongPerCycleWithoutIncludingOtherCycles() {
        val harvests = listOf(harvest(Long.MAX_VALUE), harvest(Long.MAX_VALUE), harvest(1).copy(cycleId = b))
        val sales = listOf(sale(1, day), sale(1, day).copy(cycleId = b))
        assertEquals(
            mapOf(a to BigInteger("18446744073709551613"), b to BigInteger.ZERO),
            StockCalculator.balances(setOf(a, b), harvests, sales),
        )
    }
}
