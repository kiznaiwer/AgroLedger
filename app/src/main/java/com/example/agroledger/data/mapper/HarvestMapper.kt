package com.example.agroledger.data.mapper

import com.example.agroledger.data.local.HarvestEntity
import com.example.agroledger.data.local.HarvestRow
import com.example.agroledger.domain.model.Harvest
import com.example.agroledger.domain.model.HarvestDetails
import com.example.agroledger.domain.repository.HarvestInput
import java.time.Instant

internal fun HarvestEntity.toDomain() = Harvest(
    id, cycleId, weightGrams, date, comment, createdAt, updatedAt,
)

internal fun HarvestRow.toDetails(): HarvestDetails? = harvest?.let {
    HarvestDetails(it.toDomain(), cropId, cropName, varietyId, varietyName, seasonId, seasonName, seasonStatus)
}

internal fun HarvestInput.toEntity(createdAt: Instant, updatedAt: Instant) = HarvestEntity(
    id, cycleId, weightGrams, date, comment?.takeUnless { it.isBlank() }, createdAt, updatedAt,
)
