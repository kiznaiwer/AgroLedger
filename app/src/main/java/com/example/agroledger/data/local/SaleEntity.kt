package com.example.agroledger.data.local

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Entity(
    tableName = "sales",
    foreignKeys = [
        ForeignKey(
            entity = ProductionCycleEntity::class,
            parentColumns = ["id"],
            childColumns = ["cycleId"],
            onUpdate = ForeignKey.RESTRICT,
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index(value = ["cycleId", "date"])],
)
data class SaleEntity(
    @PrimaryKey val id: UUID,
    val cycleId: UUID,
    val weightGrams: Long,
    val priceKopecksPerKg: Long,
    val date: LocalDate,
    val comment: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
    val revision: Long = 1,
)

// Keep the stored id available even when a UUID, epoch day or timestamp cannot be decoded.
data class SaleRow(
    val id: String,
    val cycleId: String,
    val weightGrams: Long,
    val priceKopecksPerKg: Long,
    val date: Long,
    val comment: String?,
    val createdAt: String,
    val updatedAt: String,
    val revision: Long,
    val integerFieldsValid: Boolean,
)

data class SaleDetailsRow(
    @Embedded val sale: SaleRow,
    @Embedded(prefix = "source_") val source: CycleRow?,
)
