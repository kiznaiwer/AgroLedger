package com.example.agroledger.data.repository

import com.example.agroledger.domain.model.Sale
import com.example.agroledger.domain.model.SeasonStatus.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import java.time.Instant
import java.time.LocalDate
import java.util.UUID.randomUUID
import org.junit.Assert.*
import org.junit.Test

class SaleCommandTest {
    private val saved = Sale(randomUUID(), randomUUID(), 1000, 1, LocalDate.ofEpochDay(10),
        null, Instant.EPOCH, Instant.EPOCH)
    private val quote = SaleQuote(saved.cycleId, 1000, 1, 1)
    private val input = SaleInput(saved.id, saved.cycleId, AllAvailable(quote), 1, saved.date, "  ")

    @Test fun retryRequiresStoredFieldsAndFullQuote() {
        assertTrue(input.matches(saved))
        assertTrue(input.copy(mass = Manual(1000)).matches(saved))
        assertFalse(input.copy(mass = KeepOriginal).matches(saved))
        assertFalse(input.copy(mass = AllAvailable()).matches(saved))
        for (different in listOf(quote.copy(cycleId = randomUUID()), quote.copy(weightGrams = 1001),
            quote.copy(priceKopecksPerKg = 2), quote.copy(amountKopecks = 2))) {
            assertFalse(input.copy(mass = AllAvailable(different)).matches(saved))
        }
        for (different in listOf(input.copy(id = randomUUID()), input.copy(comment = " x "),
            input.copy(cycleId = randomUUID()), input.copy(date = saved.date.plusDays(1)),
            input.copy(priceKopecksPerKg = 2), input.copy(mass = Manual(2000)))) {
            assertFalse(different.matches(saved))
        }
        assertFalse(input.copy(comment = "x").matches(saved.copy(comment = " x ")))
    }

    @Test fun consentBindsCommandVersionQuoteAndBothStatuses() {
        val source = SeasonConfirmation(randomUUID(), COMPLETED)
        val target = SeasonConfirmation(randomUUID(), ACTIVE)
        val accepted = SaleConsent(saved.id, 1, input, quote, source, target)
        assertEquals(setOf(source), accepted.required)
        assertNull(accepted.requestUnlessAccepted(accepted))
        assertEquals(setOf(source), accepted.copy(target = source).required)
        for (next in listOf(accepted.copy(id = randomUUID()), accepted.copy(expectedRevision = 2),
            accepted.copy(input = null, target = null), accepted.copy(input = input.copy(comment = "x")),
            accepted.copy(quote = quote.copy(weightGrams = 1001)), accepted.copy(source = source.copy(status = ARCHIVED)),
            accepted.copy(target = target.copy(status = COMPLETED)), accepted.copy(target = target.copy(seasonId = randomUUID())))) {
            assertEquals(SaleResult.SeasonRequired(next), next.requestUnlessAccepted(accepted))
        }
    }
}
