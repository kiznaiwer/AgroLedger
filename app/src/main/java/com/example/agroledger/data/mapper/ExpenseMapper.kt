package com.example.agroledger.data.mapper

import com.example.agroledger.data.local.ExpenseCategoryEntity
import com.example.agroledger.data.local.ExpenseEntity
import com.example.agroledger.data.local.ExpenseRow
import com.example.agroledger.domain.model.Expense
import com.example.agroledger.domain.model.ExpenseCategory
import com.example.agroledger.domain.model.ExpenseDetails
import com.example.agroledger.domain.repository.ExpenseInput
import java.time.Instant

internal fun ExpenseCategoryEntity.toDomain() = ExpenseCategory(id, name, createdAt, updatedAt)

internal fun ExpenseEntity.toDomain() = Expense(
    id, cycleId, categoryId, type, amountKopecks, date, comment, createdAt, updatedAt,
)

internal fun ExpenseRow.toDomain() = ExpenseDetails(
    expense.toDomain(), categoryName, cropId, cropName, varietyId, varietyName, seasonId, seasonName, seasonStatus,
)

internal fun ExpenseInput.toEntity(createdAt: Instant, updatedAt: Instant) = ExpenseEntity(
    id, cycleId, categoryId, type, amountKopecks, date, comment?.takeUnless { it.isBlank() }, createdAt, updatedAt,
)
