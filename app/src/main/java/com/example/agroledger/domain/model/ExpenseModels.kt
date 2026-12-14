package com.example.agroledger.domain.model

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class ExpenseType { PRODUCTION, SELLING }

data class Expense(
    val id: UUID,
    val cycleId: UUID,
    val categoryId: UUID,
    val type: ExpenseType,
    val amountKopecks: Long,
    val date: LocalDate,
    val comment: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class ExpenseCategory(
    val id: UUID,
    val name: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class ExpenseDetails(
    val expense: Expense,
    val categoryName: String,
    val cropId: UUID,
    val cropName: String,
    val varietyId: UUID?,
    val varietyName: String?,
    val seasonId: UUID,
    val seasonName: String,
    val seasonStatus: SeasonStatus,
)

data class ExpenseTotals(
    val productionKopecks: BigInteger,
    val sellingKopecks: BigInteger,
) {
    val totalKopecks: BigInteger = productionKopecks + sellingKopecks

    companion object {
        fun calculate(expenses: Iterable<Expense>): ExpenseTotals {
            var production = BigInteger.ZERO
            var selling = BigInteger.ZERO
            for (expense in expenses) {
                val amount = BigInteger.valueOf(expense.amountKopecks)
                when (expense.type) {
                    ExpenseType.PRODUCTION -> production += amount
                    ExpenseType.SELLING -> selling += amount
                }
            }
            return ExpenseTotals(production, selling)
        }
    }
}

data class ExpenseList(val items: List<ExpenseDetails>) {
    val totals = ExpenseTotals.calculate(items.map { it.expense })
}
