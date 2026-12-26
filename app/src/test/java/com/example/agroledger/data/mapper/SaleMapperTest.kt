package com.example.agroledger.data.mapper

import com.example.agroledger.data.local.SaleDataException
import com.example.agroledger.data.local.SaleRow
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SaleMapperTest {
    private val id = UUID.randomUUID()
    private val cycleId = UUID.randomUUID()
    private val day = LocalDate.of(2024, 2, 29)
    private val instant = Instant.parse("2024-02-29T12:00:00.123456789Z")
    private val row = SaleRow(
        id.toString(), cycleId.toString(), 1, 1000, day.toEpochDay(), null,
        instant.toString(), instant.plusNanos(1).toString(), 2, true,
    )

    @Test
    fun exactGramsMetadataAndNullableComment() {
        val entry = row.toVersionedSale()
        assertEquals(2L, entry.revision)
        with(entry.sale) {
            assertEquals(this@SaleMapperTest.id, id)
            assertEquals(this@SaleMapperTest.cycleId, cycleId)
            assertEquals(1L, weightGrams)
            assertEquals(1000L, priceKopecksPerKg)
            assertEquals(1L, amountKopecks)
            assertEquals(day, date)
            assertNull(comment)
            assertEquals(instant, createdAt)
            assertEquals(instant.plusNanos(1), updatedAt)
        }
        val text = "  первая строка\nвторая  "
        val other = row.copy(weightGrams = 100_500, comment = text, revision = Long.MAX_VALUE).toVersionedSale()
        assertEquals(Long.MAX_VALUE, other.revision)
        assertEquals(100_500L, other.sale.weightGrams)
        assertEquals(100_500L, other.sale.amountKopecks)
        assertEquals(text, other.sale.comment)
    }

    private fun assertInvalid(bad: SaleRow) {
        val error = assertThrows(SaleDataException::class.java) { bad.toVersionedSale() }
        assertEquals(bad.id, error.saleId)
        assertTrue(error.message!!.contains(bad.id))
        assertNotNull(error.cause)
    }

    @Test
    fun rejectsInvalidAmountAndRevision() {
        assertInvalid(row.copy(weightGrams = 500, priceKopecksPerKg = 1))
        assertInvalid(row.copy(revision = 0))
        assertInvalid(row.copy(revision = -1))
        assertInvalid(row.copy(integerFieldsValid = false))
    }

    @Test
    fun malformedKeysAndDatesRetainRowContext() {
        assertInvalid(row.copy(id = "bad-id"))
        assertInvalid(row.copy(cycleId = "1-2-3-4-5"))
        assertInvalid(row.copy(date = Long.MAX_VALUE))
        assertInvalid(row.copy(createdAt = "invalid"))
    }
}
