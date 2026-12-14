package com.example.agroledger.domain.repository

import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.validation.ExpenseFieldError
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow

data class ExpenseInput(
    val id: UUID,
    val cycleId: UUID,
    val categoryId: UUID,
    val type: ExpenseType,
    val amountKopecks: Long,
    val date: LocalDate,
    val comment: String? = null,
)

enum class ExpenseFailure { NOT_FOUND, UUID_CONFLICT, CYCLE_NOT_FOUND, CATEGORY_NOT_FOUND, SEASON_NOT_FOUND }

sealed interface ExpenseResult<out T> {
    data class Success<T>(val value: T) : ExpenseResult<T>
    data class Invalid(val error: ExpenseFieldError) : ExpenseResult<Nothing>
    data class Failure(val reason: ExpenseFailure) : ExpenseResult<Nothing>
    data class ConfirmationRequired(val missing: Set<SeasonConfirmation>) : ExpenseResult<Nothing>
}

enum class CategoryFailure { NOT_FOUND, UUID_CONFLICT, DUPLICATE_NAME }

sealed interface CategoryResult {
    data class Success(val value: ExpenseCategory) : CategoryResult
    data object NameBlank : CategoryResult
    data class Failure(val reason: CategoryFailure) : CategoryResult
}

interface ExpenseRepository {
    fun observeBySeason(seasonId: UUID): Flow<ExpenseList>
    fun observeByCycle(cycleId: UUID): Flow<ExpenseList>
    fun observeById(id: UUID): Flow<Expense?>
    fun observeDetailsById(id: UUID): Flow<ExpenseDetails?>

    suspend fun create(
        input: ExpenseInput,
        confirmations: Set<SeasonConfirmation> = emptySet(),
    ): ExpenseResult<Expense>

    suspend fun update(
        input: ExpenseInput,
        confirmations: Set<SeasonConfirmation> = emptySet(),
    ): ExpenseResult<Expense>

    suspend fun delete(
        id: UUID,
        confirmations: Set<SeasonConfirmation> = emptySet(),
    ): ExpenseResult<Unit>
}

interface ExpenseCategoryRepository {
    fun observeCategories(): Flow<List<ExpenseCategory>>
    fun observeById(id: UUID): Flow<ExpenseCategory?>
    suspend fun create(id: UUID, name: String): CategoryResult
    suspend fun update(id: UUID, name: String): CategoryResult
}
