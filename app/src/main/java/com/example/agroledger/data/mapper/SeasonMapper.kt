package com.example.agroledger.data.mapper

import com.example.agroledger.data.local.SeasonEntity
import com.example.agroledger.domain.model.Season

internal fun SeasonEntity.toDomain(): Season = Season(
    id = id,
    name = name,
    startDate = startDate,
    endDate = endDate,
    status = status,
    description = description,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun Season.toEntity(): SeasonEntity = SeasonEntity(
    id = id,
    name = name,
    startDate = startDate,
    endDate = endDate,
    status = status,
    description = description,
    createdAt = createdAt,
    updatedAt = updatedAt,
)
