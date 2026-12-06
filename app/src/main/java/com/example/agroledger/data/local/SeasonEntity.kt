package com.example.agroledger.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.agroledger.domain.model.SeasonStatus
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Entity(tableName = "seasons")
data class SeasonEntity(
    @PrimaryKey val id: UUID,
    val name: String,
    val startDate: LocalDate,
    val endDate: LocalDate?,
    val status: SeasonStatus,
    val description: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
)
