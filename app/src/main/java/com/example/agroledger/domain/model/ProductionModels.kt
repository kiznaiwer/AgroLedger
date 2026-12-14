package com.example.agroledger.domain.model

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class Crop(
    val id: UUID,
    val name: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class Variety(
    val id: UUID,
    val cropId: UUID,
    val name: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class ProductionCycle(
    val id: UUID,
    val seasonId: UUID,
    val cropId: UUID,
    val varietyId: UUID?,
    val areaSquareMeters: Long,
    val harvestCompletedOn: LocalDate?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class ProductionCycleDetails(
    val cycle: ProductionCycle,
    val cropName: String,
    val varietyName: String?,
    val seasonName: String,
    val seasonStatus: SeasonStatus,
)
