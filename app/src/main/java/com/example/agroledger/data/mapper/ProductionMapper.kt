package com.example.agroledger.data.mapper

import com.example.agroledger.data.local.*
import com.example.agroledger.domain.model.*

internal fun CropEntity.toDomain() = Crop(
    id, name, createdAt, updatedAt,
)

internal fun VarietyEntity.toDomain() = Variety(
    id, cropId, name, createdAt, updatedAt,
)

internal fun ProductionCycleEntity.toDomain() = ProductionCycle(
    id, seasonId, cropId, varietyId, areaSquareMeters, harvestCompletedOn, createdAt, updatedAt,
)

internal fun CycleRow.toDomain() = ProductionCycleDetails(
    cycle.toDomain(), cropName, varietyName, seasonName, seasonStatus,
)
