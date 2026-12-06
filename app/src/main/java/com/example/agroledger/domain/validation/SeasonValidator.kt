package com.example.agroledger.domain.validation

import java.time.LocalDate
enum class SeasonFieldError {
    NAME_BLANK,
    END_DATE_BEFORE_START_DATE,
}

data class SeasonValidationResult(
    val errors: Set<SeasonFieldError>,
) {
    val isValid: Boolean get() = errors.isEmpty()

    fun errorFor(field: SeasonField): SeasonFieldError? =
        errors.firstOrNull { it.field == field }

    companion object {
        val valid = SeasonValidationResult(errors = emptySet())
    }
}

enum class SeasonField {
    NAME,
    DATE_RANGE,
}

internal val SeasonFieldError.field: SeasonField
    get() = when (this) {
        SeasonFieldError.NAME_BLANK -> SeasonField.NAME
        SeasonFieldError.END_DATE_BEFORE_START_DATE -> SeasonField.DATE_RANGE
    }

object SeasonValidator {

    fun validate(
        name: String,
        startDate: LocalDate,
        endDate: LocalDate?,
    ): SeasonValidationResult {
        val errors = mutableSetOf<SeasonFieldError>()

        if (name.isBlank()) {
            errors += SeasonFieldError.NAME_BLANK
        }

        if (endDate != null && endDate.isBefore(startDate)) {
            errors += SeasonFieldError.END_DATE_BEFORE_START_DATE
        }

        return if (errors.isEmpty()) {
            SeasonValidationResult.valid
        } else {
            SeasonValidationResult(errors)
        }
    }
}
