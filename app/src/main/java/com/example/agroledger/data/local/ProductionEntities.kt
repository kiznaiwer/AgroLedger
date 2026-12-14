package com.example.agroledger.data.local

import androidx.room.*
import com.example.agroledger.domain.model.SeasonStatus
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Entity(
    tableName = "crops",
    indices = [
        Index(value = ["normalizedName"], unique = true),
    ],
)
data class CropEntity(
    @PrimaryKey val id: UUID,
    val name: String,
    val createdAt: Instant,
    val updatedAt: Instant,
    val normalizedName: String,
)

@Entity(
    tableName = "varieties",
    foreignKeys = [
        ForeignKey(
            entity = CropEntity::class,
            parentColumns = ["id"],
            childColumns = ["cropId"],
            onDelete = ForeignKey.RESTRICT,
            onUpdate = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["cropId", "normalizedName"], unique = true),
        Index(value = ["cropId", "id"], unique = true),
    ],
)
data class VarietyEntity(
    @PrimaryKey val id: UUID,
    val cropId: UUID,
    val name: String,
    val createdAt: Instant,
    val updatedAt: Instant,
    val normalizedName: String,
)

@Entity(
    tableName = "production_cycles",
    foreignKeys = [
        ForeignKey(
            entity = SeasonEntity::class,
            parentColumns = ["id"],
            childColumns = ["seasonId"],
            onDelete = ForeignKey.RESTRICT,
            onUpdate = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = CropEntity::class,
            parentColumns = ["id"],
            childColumns = ["cropId"],
            onDelete = ForeignKey.RESTRICT,
            onUpdate = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = VarietyEntity::class,
            parentColumns = ["cropId", "id"],
            childColumns = ["cropId", "varietyId"],
            onDelete = ForeignKey.RESTRICT,
            onUpdate = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["seasonId", "cropId", "varietyId"], unique = true),
        Index(value = ["cropId", "varietyId"]),
    ],
)
data class ProductionCycleEntity(
    @PrimaryKey val id: UUID,
    val seasonId: UUID,
    val cropId: UUID,
    val varietyId: UUID?,
    val areaSquareMeters: Long,
    val harvestCompletedOn: LocalDate?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class CycleRow(
    @Embedded val cycle: ProductionCycleEntity,
    val cropName: String,
    val varietyName: String?,
    val seasonName: String,
    val seasonStatus: SeasonStatus,
)
