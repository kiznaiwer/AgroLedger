package com.example.agroledger.data.repository

import androidx.room.withTransaction
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.ExpenseRow
import com.example.agroledger.data.mapper.toDomain
import com.example.agroledger.data.mapper.toEntity
import com.example.agroledger.domain.model.Expense
import com.example.agroledger.domain.model.ExpenseList
import com.example.agroledger.domain.model.SeasonStatus
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.repository.ExpenseFailure.*
import com.example.agroledger.domain.repository.ExpenseResult.*
import com.example.agroledger.domain.validation.validateExpense
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class ExpenseRepositoryImpl @Inject constructor(
    private val database: AgroLedgerDatabase,
    private val clocks: Provider<Clock>,
) : ExpenseRepository {
    private val dao = database.expenseDao()

    override fun observeBySeason(seasonId: UUID) = dao.observeBySeason(seasonId).toExpenseList()

    override fun observeByCycle(cycleId: UUID) = dao.observeByCycle(cycleId).toExpenseList()

    private fun Flow<List<ExpenseRow>>.toExpenseList() =
        map { rows -> ExpenseList(rows.map { it.toDomain() }) }

    override fun observeById(id: UUID) = dao.observeById(id).map { it?.toDomain() }

    override fun observeDetailsById(id: UUID) = dao.observeDetailsById(id).map { it?.toDomain() }

    override suspend fun create(input: ExpenseInput, confirmations: Set<SeasonConfirmation>) =
        save(input, confirmations, creating = true)

    override suspend fun update(input: ExpenseInput, confirmations: Set<SeasonConfirmation>) =
        save(input, confirmations, creating = false)

    private suspend fun save(
        input: ExpenseInput,
        confirmations: Set<SeasonConfirmation>,
        creating: Boolean,
    ): ExpenseResult<Expense> = database.withTransaction {
        val old = dao.findById(input.id)
        if (!creating && old == null) return@withTransaction Failure(NOT_FOUND)
        if (creating && old != null) {
            return@withTransaction if (input.toEntity(old.createdAt, old.updatedAt) == old) {
                Success(old.toDomain())
            } else {
                Failure(UUID_CONFLICT)
            }
        }

        // Resolve the device zone after entering the transaction, even if it changed since launch.
        val clock = clocks.get()
        validateExpense(input.amountKopecks, input.date, clock)?.let { return@withTransaction Invalid(it) }
        if (database.expenseCategoryDao().findById(input.categoryId) == null) {
            return@withTransaction Failure(CATEGORY_NOT_FOUND)
        }
        checkSeasons(setOfNotNull(old?.cycleId, input.cycleId), confirmations)?.let {
            return@withTransaction it
        }
        val now = clock.instant()
        val entity = input.toEntity(old?.createdAt ?: now, now)
        if (creating) dao.insert(entity) else dao.update(entity)
        Success(entity.toDomain())
    }

    override suspend fun delete(
        id: UUID,
        confirmations: Set<SeasonConfirmation>,
    ): ExpenseResult<Unit> = database.withTransaction {
        val old = dao.findById(id) ?: return@withTransaction Failure(NOT_FOUND)
        checkSeasons(setOf(old.cycleId), confirmations)?.let { return@withTransaction it }
        dao.delete(old)
        Success(Unit)
    }

    private suspend fun checkSeasons(
        cycleIds: Set<UUID>,
        confirmations: Set<SeasonConfirmation>,
    ): ExpenseResult<Nothing>? {
        val missing = mutableSetOf<SeasonConfirmation>()
        for (cycleId in cycleIds) {
            val cycle = database.productionCycleDao().findById(cycleId) ?: return Failure(CYCLE_NOT_FOUND)
            val season = database.seasonDao().findById(cycle.seasonId) ?: return Failure(SEASON_NOT_FOUND)
            if (season.status != SeasonStatus.ACTIVE) {
                val required = SeasonConfirmation(season.id, season.status)
                if (required !in confirmations) missing += required
            }
        }
        return if (missing.isEmpty()) null else ConfirmationRequired(missing)
    }
}
