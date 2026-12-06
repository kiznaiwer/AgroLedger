package com.example.agroledger.data.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.agroledger.domain.repository.SelectedSeasonStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.map

private val Context.seasonPreferences by preferencesDataStore(name = "season_settings")
private val selectedSeasonIdKey = stringPreferencesKey("selected_season_id")

class DataStoreSelectedSeasonStore @Inject constructor(
    @ApplicationContext context: Context,
) : SelectedSeasonStore {
    private val dataStore = context.seasonPreferences

    override val selectedSeasonId = dataStore.data.map { preferences ->
        preferences[selectedSeasonIdKey]?.let { value ->
            try {
                UUID.fromString(value)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    override suspend fun selectSeason(id: UUID) {
        dataStore.edit { preferences -> preferences[selectedSeasonIdKey] = id.toString() }
    }
}
