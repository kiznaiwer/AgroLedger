package com.example.agroledger.feature.expense

import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.*

internal class ExpenseFake : ExpenseRepository {
    val lists = mutableMapOf<UUID, MutableStateFlow<Result<ExpenseList>>>()
    fun list(id: UUID) = lists.getOrPut(id) { MutableStateFlow(Result.success(ExpenseList(emptyList()))) }
    val record = MutableStateFlow<ExpenseDetails?>(null)
    val writes = mutableListOf<Pair<ExpenseInput?, Set<SeasonConfirmation>>>()
    var answer: suspend () -> ExpenseResult<Expense> = {
        val d = requireNotNull(writes.last().first)
        ExpenseResult.Success(Expense(d.id, d.cycleId, d.categoryId, d.type, d.amountKopecks, d.date,
            d.comment, Instant.EPOCH, Instant.EPOCH))
    }
    var deletion: suspend () -> ExpenseResult<Unit> = { ExpenseResult.Success(Unit) }
    override fun observeBySeason(seasonId: UUID) = list(seasonId).map { it.getOrThrow() }
    override fun observeByCycle(cycleId: UUID) = list(cycleId).map { it.getOrThrow() }
    override fun observeById(id: UUID) = observeDetailsById(id).map { it?.expense }
    override fun observeDetailsById(id: UUID) = record.map { it?.takeIf { it.expense.id == id } }
    override suspend fun create(input: ExpenseInput, confirmations: Set<SeasonConfirmation>): ExpenseResult<Expense> {
        writes += input to confirmations
        return answer()
    }
    override suspend fun update(input: ExpenseInput, confirmations: Set<SeasonConfirmation>): ExpenseResult<Expense> {
        check(input.id == record.value?.expense?.id)
        writes += input to confirmations
        return answer()
    }
    override suspend fun delete(id: UUID, confirmations: Set<SeasonConfirmation>): ExpenseResult<Unit> {
        check(id == record.value?.expense?.id)
        writes += null to confirmations
        return deletion()
    }
}
