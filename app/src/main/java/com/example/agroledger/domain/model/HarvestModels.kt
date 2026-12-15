package com.example.agroledger.domain.model

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class Harvest(
    val id: UUID,
    val cycleId: UUID,
    val weightGrams: Long,
    val date: LocalDate,
    val comment: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class HarvestDetails(
    val harvest: Harvest,
    val cropId: UUID,
    val cropName: String,
    val varietyId: UUID?,
    val varietyName: String?,
    val seasonId: UUID,
    val seasonName: String,
    val seasonStatus: SeasonStatus,
)

data class HarvestList(val items: List<HarvestDetails>) {
    val totalGrams: BigInteger = items.sumOf { BigInteger.valueOf(it.harvest.weightGrams) }
}

data class CycleHarvestSnapshot(
    val cycleId: UUID,
    val harvestCompletedOn: LocalDate?,
    val harvests: HarvestList,
)
