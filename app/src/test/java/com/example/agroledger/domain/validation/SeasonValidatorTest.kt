package com.example.agroledger.domain.validation

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeasonValidatorTest {

    private val startDate = LocalDate.of(2027, 3, 1)

    @Test
    fun `valid name and dates produce no errors`() {
        val result = SeasonValidator.validate(
            name = "Овощи 2027",
            startDate = startDate,
            endDate = LocalDate.of(2027, 10, 15),
        )

        assertTrue(result.isValid)
        assertTrue(result.errors.isEmpty())
    }

    @Test
    fun `missing end date is allowed`() {
        val result = SeasonValidator.validate(
            name = "Овощи 2027",
            startDate = startDate,
            endDate = null,
        )

        assertTrue(result.isValid)
    }

    @Test
    fun `end date equal to start date is allowed`() {
        val result = SeasonValidator.validate(
            name = "Теплица",
            startDate = startDate,
            endDate = startDate,
        )

        assertTrue(result.isValid)
    }

    @Test
    fun `empty name produces NAME_BLANK error`() {
        val result = SeasonValidator.validate(
            name = "",
            startDate = startDate,
            endDate = null,
        )

        assertFalse(result.isValid)
        assertEquals(setOf(SeasonFieldError.NAME_BLANK), result.errors)
        assertEquals(SeasonFieldError.NAME_BLANK, result.errorFor(SeasonField.NAME))
    }

    @Test
    fun `whitespace-only name produces NAME_BLANK error`() {
        val result = SeasonValidator.validate(
            name = "   \t \n ",
            startDate = startDate,
            endDate = null,
        )

        assertFalse(result.isValid)
        assertTrue(SeasonFieldError.NAME_BLANK in result.errors)
    }

    @Test
    fun `end date before start date produces date range error`() {
        val result = SeasonValidator.validate(
            name = "Овощи 2027",
            startDate = startDate,
            endDate = startDate.minusDays(1),
        )

        assertFalse(result.isValid)
        assertEquals(
            setOf(SeasonFieldError.END_DATE_BEFORE_START_DATE),
            result.errors,
        )
        assertEquals(
            SeasonFieldError.END_DATE_BEFORE_START_DATE,
            result.errorFor(SeasonField.DATE_RANGE),
        )
    }

    @Test
    fun `both violations are reported together`() {
        val result = SeasonValidator.validate(
            name = " ",
            startDate = startDate,
            endDate = startDate.minusDays(10),
        )

        assertFalse(result.isValid)
        assertEquals(2, result.errors.size)
        assertTrue(SeasonFieldError.NAME_BLANK in result.errors)
        assertTrue(SeasonFieldError.END_DATE_BEFORE_START_DATE in result.errors)
    }

    @Test
    fun `unrelated field has no error`() {
        val result = SeasonValidator.validate(
            name = "",
            startDate = startDate,
            endDate = null,
        )

        assertNull(result.errorFor(SeasonField.DATE_RANGE))
    }
}
