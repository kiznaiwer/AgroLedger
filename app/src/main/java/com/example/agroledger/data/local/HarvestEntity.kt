package com.example.agroledger.data.local

import androidx.room.*
import com.example.agroledger.domain.model.SeasonStatus
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Entity(
    tableName = "harvests",
    foreignKeys = [
        ForeignKey(
            entity = ProductionCycleEntity::class,
            parentColumns = ["id"],
            childColumns = ["cycleId"],
            onDelete = ForeignKey.RESTRICT,
            onUpdate = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index(value = ["cycleId", "date"])],
)
data class HarvestEntity(
    @PrimaryKey val id: UUID,
    val cycleId: UUID,
    val weightGrams: Long,
    val date: LocalDate,
    val comment: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class HarvestRow(
    @Embedded val harvest: HarvestEntity?,
    val harvestCompletedOn: LocalDate?,
    val cropId: UUID,
    val cropName: String,
    val varietyId: UUID?,
    val varietyName: String?,
    val seasonId: UUID,
    val seasonName: String,
    val seasonStatus: SeasonStatus,
)
