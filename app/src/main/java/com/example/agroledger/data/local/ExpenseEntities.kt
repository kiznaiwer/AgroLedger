package com.example.agroledger.data.local

import androidx.room.*
import com.example.agroledger.domain.model.ExpenseType
import com.example.agroledger.domain.model.SeasonStatus
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Entity(
    tableName = "expense_categories",
    indices = [Index(value = ["normalizedName"], unique = true)],
)
data class ExpenseCategoryEntity(
    @PrimaryKey val id: UUID,
    val name: String,
    val createdAt: Instant,
    val updatedAt: Instant,
    val normalizedName: String,
)

@Entity(
    tableName = "expenses",
    foreignKeys = [
        ForeignKey(
            entity = ProductionCycleEntity::class,
            parentColumns = ["id"],
            childColumns = ["cycleId"],
            onDelete = ForeignKey.RESTRICT,
            onUpdate = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = ExpenseCategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.RESTRICT,
            onUpdate = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index(value = ["cycleId", "date"]), Index(value = ["categoryId"])],
)
data class ExpenseEntity(
    @PrimaryKey val id: UUID,
    val cycleId: UUID,
    val categoryId: UUID,
    val type: ExpenseType,
    val amountKopecks: Long,
    val date: LocalDate,
    val comment: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class ExpenseRow(
    @Embedded val expense: ExpenseEntity,
    val categoryName: String,
    val cropId: UUID,
    val cropName: String,
    val varietyId: UUID?,
    val varietyName: String?,
    val seasonId: UUID,
    val seasonName: String,
    val seasonStatus: SeasonStatus,
)
