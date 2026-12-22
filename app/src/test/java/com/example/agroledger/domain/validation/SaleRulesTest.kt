package com.example.agroledger.domain.validation

import com.example.agroledger.domain.model.Sale
import com.example.agroledger.domain.model.SaleAmount
import com.example.agroledger.domain.validation.SaleDecision.*
import java.math.BigInteger
import java.time.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SaleRulesTest {
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val date = LocalDate.of(2026, 1, 1)
    private val clock = Clock.fixed(Instant.parse("2026-01-02T00:00:00Z"), ZoneOffset.UTC)

    private fun sale(grams: Long) = Sale(
        UUID.randomUUID(), a, grams, 260, date, null, Instant.EPOCH, Instant.EPOCH,
    )

    private fun check(
        stock: Map<UUID, BigInteger>,
        mass: SaleMass,
        price: Long = 260,
        target: UUID = a,
        original: Sale? = null,
    ) = SaleRules.check(stock, original, target, mass, price, date.plusDays(1), clock)

    private fun stock(grams: Long) = mapOf(a to grams.toBigInteger())

    @Test
    fun T12_sameCycleEditReleasesOriginalAndDeletionRestoresStock() {
        val old = sale(60000)
        val current = stock(40000)
        val quote = SaleQuote(a, 100000, 260, 26000)
        assertEquals(Ready(quote, stock(0)), check(current, Manual(100000), original = old))
        assertEquals(Ready(quote, stock(0)), check(current, AllAvailable(quote), original = old))
        assertEquals(
            InsufficientStock(a, BigInteger("100000"), BigInteger("1000")),
            check(current, Manual(101000), original = old),
        )
        assertEquals(StockResult.Ready(stock(100000)), StockCalculator.sale(current, old, null))
        assertEquals(Ready(quote, stock(1)), check(stock(40001), Manual(100000), original = old))
    }

    @Test
    fun T13_transferUsesOnlyTargetStockAndPreservesExactOriginal() {
        val old = sale(500)
        val current = stock(0) + (b to BigInteger("10000"))
        assertEquals(
            Ready(SaleQuote(b, 500, 260, 130), stock(500) + (b to BigInteger("9500"))),
            check(current, KeepOriginal, target = b, original = old),
        )
        assertEquals(
            InsufficientStock(b, BigInteger("400"), BigInteger("100")),
            check(stock(0) + (b to BigInteger("400")), KeepOriginal, target = b, original = old),
        )
        assertEquals(
            Ready(SaleQuote(a, 500, 300, 150), stock(0)),
            check(stock(0), KeepOriginal, price = 300, original = old),
        )
        assertEquals(
            Reconfirm(SaleQuote(b, 10000, 260, 2600)),
            check(current, AllAvailable(), target = b, original = old),
        )
    }

    @Test
    fun T14_validatesNumericCommandsBeforeCalculation() {
        assertEquals(InvalidStock(StockResult.MissingOriginal), check(stock(500), KeepOriginal))
        for ((grams, error) in listOf(500L to MassError.PRECISION, 0L to MassError.ZERO, -1000L to MassError.NEGATIVE)) {
            assertEquals(InvalidStock(StockResult.InvalidMass(error)), check(stock(500), Manual(grams)))
        }
        for (price in listOf(0L, -1L)) {
            assertEquals(NonPositivePrice, check(stock(500), AllAvailable(), price))
        }
        val quote = SaleQuote(a, 500, 260, 130)
        assertEquals(Reconfirm(quote), check(stock(500), AllAvailable()))
        assertEquals(Ready(quote, stock(0)), check(stock(500), AllAvailable(quote)))
    }

    @Test
    fun T15_rechecksExactGramsEvenWhenAmountIsUnchanged() {
        val confirmed = AllAvailable(SaleQuote(a, 1000, 1, 1))
        val revised = SaleQuote(a, 1001, 1, 1)
        assertEquals(Reconfirm(revised), check(stock(1001), confirmed, 1))
        assertEquals(NoStock(a), check(stock(0), AllAvailable(revised), 1))
        assertEquals(Ready(revised, stock(0)), check(stock(1001), AllAvailable(revised), 1))
        assertEquals(InvalidAmount(SaleAmount.Error.ZeroAmount), check(stock(500), confirmed, 1))
        assertEquals(InvalidAmount(SaleAmount.Error.AmountOverflow), check(stock(1001), confirmed, Long.MAX_VALUE))
    }

    @Test
    fun T15_changedSourceOrPriceRequiresConsentEvenAtSameAmount() {
        val confirmed = AllAvailable(SaleQuote(a, 1, 1000, 1))
        assertEquals(Reconfirm(SaleQuote(b, 1, 1000, 1)), check(mapOf(b to BigInteger.ONE), confirmed, 1000, b))
        assertEquals(Reconfirm(SaleQuote(a, 1, 1001, 1)), check(stock(1), confirmed, 1001))
    }

    @Test
    fun T16_allMustFitOneRecordButManualPartCanBeSold() {
        val huge = BigInteger("9223372036854775808")
        val current = mapOf(a to huge)
        assertEquals(WeightOverflow(huge), check(current, AllAvailable()))
        assertEquals(
            Ready(SaleQuote(a, 1000, 260, 260), stock(9223372036854774808L)),
            check(current, Manual(1000)),
        )
        assertEquals(WeightOverflow(huge), check(stock(1), AllAvailable(), original = sale(Long.MAX_VALUE)))
    }

    @Test
    fun T20_missingCycleIsDistinctFromKnownEmptyCycle() {
        val balances = StockCalculator.balances(setOf(a), emptyList(), emptyList())
        assertEquals(stock(0), balances)
        assertEquals(InvalidStock(StockResult.MissingCycle(b)), check(balances, AllAvailable(), target = b))
        assertEquals(NoStock(a), check(balances, AllAvailable()))
        assertEquals(InsufficientStock(a, BigInteger.ZERO, BigInteger("1000")), check(balances, Manual(1000)))
        assertEquals(
            InvalidStock(StockResult.MissingCycle(a)),
            check(mapOf(b to BigInteger("1000")), KeepOriginal, target = b, original = sale(500)),
        )
    }
}
