package com.example.agroledger.data.repository

import androidx.room.withTransaction
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.VarietyEntity
import com.example.agroledger.data.mapper.toDomain
import com.example.agroledger.domain.model.Variety
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.repository.ProductionFailure.*
import com.example.agroledger.domain.repository.ProductionResult.*
import com.example.agroledger.domain.validation.CatalogName
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.map

class VarietyRepositoryImpl @Inject constructor(
    private val database: AgroLedgerDatabase,
) : VarietyRepository {
    private val dao = database.varietyDao()

    override fun observeVarieties(cropId: UUID) =
        dao.observeVarieties(cropId).map { rows -> rows.map { it.toDomain() } }

    override fun observeVarietyById(id: UUID) =
        dao.observeVarietyById(id).map { it?.toDomain() }

    override suspend fun create(id: UUID, cropId: UUID, name: String): ProductionResult<Variety> =
        database.withTransaction {
            val parsed = CatalogName.parse(name) ?: return@withTransaction Invalid(ProductionFieldError.NAME_BLANK)
            dao.findById(id)?.let { existing ->
                return@withTransaction if (existing.name == parsed.display && existing.cropId == cropId) {
                    Success(existing.toDomain())
                } else {
                    Failure(UUID_CONFLICT)
                }
            }
            if (database.cropDao().findById(cropId) == null) return@withTransaction Failure(CROP_NOT_FOUND)
            if (dao.ownerOf(cropId, parsed.key) != null) return@withTransaction Failure(DUPLICATE_NAME)
            val now = Instant.now()
            val entity = VarietyEntity(id, cropId, parsed.display, now, now, parsed.key)
            dao.insert(entity)
            Success(entity.toDomain())
        }

    override suspend fun update(id: UUID, name: String): ProductionResult<Variety> =
        database.withTransaction {
            val old = dao.findById(id) ?: return@withTransaction Failure(NOT_FOUND)
            val parsed = CatalogName.parse(name) ?: return@withTransaction Invalid(ProductionFieldError.NAME_BLANK)
            val owner = dao.ownerOf(old.cropId, parsed.key)
            if (owner != null && owner != id) return@withTransaction Failure(DUPLICATE_NAME)
            val entity = old.copy(name = parsed.display, normalizedName = parsed.key, updatedAt = Instant.now())
            dao.update(entity)
            Success(entity.toDomain())
        }
}
