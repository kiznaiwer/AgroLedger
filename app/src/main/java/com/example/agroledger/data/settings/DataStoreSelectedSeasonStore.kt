package com.example.agroledger.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.agroledger.domain.repository.SelectedSeasonStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.map

internal val seasonCorruptionHandler = ReplaceFileCorruptionHandler<Preferences> { emptyPreferences() }

private val Context.seasonPreferences by preferencesDataStore(
    name = "season_settings",
    corruptionHandler = seasonCorruptionHandler,
)
private val selectedSeasonIdKey = stringPreferencesKey("selected_season_id")

class DataStoreSelectedSeasonStore internal constructor(
    private val dataStore: DataStore<Preferences>,
) : SelectedSeasonStore {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.seasonPreferences)

    override val selectedSeasonId = dataStore.data.map { it.readSelectedSeasonId() }

    override suspend fun selectSeason(id: UUID) {
        dataStore.edit { preferences -> preferences[selectedSeasonIdKey] = id.toString() }
    }
}

internal fun Preferences.readSelectedSeasonId(): UUID? {
    val value = asMap()[selectedSeasonIdKey] as? String ?: return null
    return try {
        // UUID.fromString also accepts abbreviated groups, such as "1-2-3-4-5".
        UUID.fromString(value).takeIf { it.toString().equals(value, ignoreCase = true) }
    } catch (_: IllegalArgumentException) {
        null
    }
}
