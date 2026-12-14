package com.example.agroledger.data.repository

import androidx.room.withTransaction
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.ExpenseCategoryEntity
import com.example.agroledger.data.mapper.toDomain
import com.example.agroledger.domain.repository.CategoryFailure.*
import com.example.agroledger.domain.repository.CategoryResult
import com.example.agroledger.domain.repository.CategoryResult.*
import com.example.agroledger.domain.repository.ExpenseCategoryRepository
import com.example.agroledger.domain.validation.CatalogName
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.map

class ExpenseCategoryRepositoryImpl @Inject constructor(
    private val database: AgroLedgerDatabase,
) : ExpenseCategoryRepository {
    private val dao = database.expenseCategoryDao()

    override fun observeCategories() = dao.observeCategories().map { rows -> rows.map { it.toDomain() } }

    override fun observeById(id: UUID) = dao.observeById(id).map { it?.toDomain() }

    override suspend fun create(id: UUID, name: String) = save(id, name, creating = true)

    override suspend fun update(id: UUID, name: String) = save(id, name, creating = false)

    private suspend fun save(id: UUID, name: String, creating: Boolean): CategoryResult =
        database.withTransaction {
            val old = dao.findById(id)
            if (!creating && old == null) return@withTransaction Failure(NOT_FOUND)
            val parsed = CatalogName.parse(name) ?: return@withTransaction NameBlank
            if (creating && old != null) {
                return@withTransaction if (old.name == parsed.display) Success(old.toDomain()) else Failure(UUID_CONFLICT)
            }
            val owner = dao.ownerOf(parsed.key)
            if (owner != null && owner != id) return@withTransaction Failure(DUPLICATE_NAME)
            val now = Instant.now()
            val entity = ExpenseCategoryEntity(id, parsed.display, old?.createdAt ?: now, now, parsed.key)
            if (creating) dao.insert(entity) else dao.update(entity)
            Success(entity.toDomain())
        }
}
