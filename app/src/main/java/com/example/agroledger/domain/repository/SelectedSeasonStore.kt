package com.example.agroledger.domain.repository

import java.util.UUID
import kotlinx.coroutines.flow.Flow

interface SelectedSeasonStore {
    val selectedSeasonId: Flow<UUID?>

    suspend fun selectSeason(id: UUID)
}
