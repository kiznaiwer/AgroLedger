package com.example.agroledger.domain.model

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class SeasonStatus {
    ACTIVE,
    COMPLETED,
    ARCHIVED,
}


data class Season(
    val id: UUID,
    val name: String,
    val startDate: LocalDate,
    val endDate: LocalDate?,
    val status: SeasonStatus,
    val description: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
)
