package com.example.agroledger.domain.validation

import com.example.agroledger.domain.model.Expense
import com.example.agroledger.domain.model.ExpenseTotals
import com.example.agroledger.domain.model.ExpenseType
import com.example.agroledger.domain.model.ExpenseType.*
import java.math.BigInteger
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ExpenseInputTest {
    @Test
    fun exactParsingAndFormatting() {
        for ((text, amount) in listOf(
            "0" to 0L, "0,01" to 1L, "1" to 100L, "15,2" to 1520L,
            "15.25" to 1525L, " 00015.20 " to 1520L, "92233720368547758,07" to Long.MAX_VALUE,
        )) {
            assertEquals(text, MoneyInput.Valid(amount), Byn.parse(text))
            assertEquals(MoneyInput.Valid(amount), Byn.parse(Byn.format(amount)))
        }
        assertEquals("0,00", Byn.format(0))
        assertEquals("0,01", Byn.format(1))
        assertEquals("15,20", Byn.format(1520))
        assertEquals("92233720368547758,07", Byn.format(Long.MAX_VALUE))
    }

    @Test
    fun rejectsMalformedAmountsWithoutRounding() {
        for ((reason, examples) in mapOf(
            MoneyError.EMPTY to listOf("", " \t"),
            MoneyError.NEGATIVE to listOf("-1", "-0,01", "-0"),
            MoneyError.FORMAT to listOf("1e2", "+2", "1.2,3", "1,2.3", "1,2,3", ".", ",2", "1.", "1 000", "NaN"),
            MoneyError.PRECISION to listOf("1,000", "0.009"),
            MoneyError.OVERFLOW to listOf("92233720368547758.08", "92233720368547759", "9".repeat(100)),
        )) {
            for (text in examples) assertEquals(text, MoneyInput.Invalid(reason), Byn.parse(text))
        }
    }

    @Test
    fun localCalendarDayCanDifferFromUtcInEitherDirection() {
        val today = LocalDate.of(2026, 1, 1)
        val east = Clock.fixed(Instant.parse("2025-12-31T21:00:00Z"), ZoneOffset.ofHours(3))
        val west = Clock.fixed(Instant.parse("2026-01-01T04:59:59Z"), ZoneOffset.ofHours(-5))
        assertNull(validateExpense(0, today, east))
        assertEquals(ExpenseFieldError.FUTURE_DATE, validateExpense(0, today, west))
        assertNull(validateExpense(Long.MAX_VALUE, today.minusDays(1), west))
        assertEquals(ExpenseFieldError.NEGATIVE_AMOUNT, validateExpense(-1, today, east))
    }

    private fun expense(amount: Long, type: ExpenseType) = Expense(
        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), type, amount,
        LocalDate.of(2026, 1, 1), null, Instant.EPOCH, Instant.EPOCH,
    )

    @Test
    fun emptyTotals() {
        val totals = ExpenseTotals.calculate(emptyList())
        assertEquals(BigInteger.ZERO, totals.productionKopecks)
        assertEquals(BigInteger.ZERO, totals.sellingKopecks)
        assertEquals(BigInteger.ZERO, totals.totalKopecks)
    }

    @Test
    fun splitBetweenTwoCyclesCountsEachShareOnce() {
        val shares = listOf(expense(6000, PRODUCTION), expense(4000, PRODUCTION))
        assertEquals("100,00", Byn.format(ExpenseTotals.calculate(shares).totalKopecks))
    }

    @Test
    fun totalsExceedLongRangeWithoutLosingKopecks() {
        val totals = ExpenseTotals.calculate(
            listOf(expense(Long.MAX_VALUE, PRODUCTION), expense(1, PRODUCTION), expense(Long.MAX_VALUE, SELLING)),
        )
        assertEquals(BigInteger("9223372036854775808"), totals.productionKopecks)
        assertEquals(BigInteger.valueOf(Long.MAX_VALUE), totals.sellingKopecks)
        assertEquals("184467440737095516,15", Byn.format(totals.totalKopecks))
    }
}
