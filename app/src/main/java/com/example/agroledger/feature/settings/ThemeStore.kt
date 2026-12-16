package com.example.agroledger.feature.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.agroledger.ui.theme.ThemeMode
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface ThemeStore {
    val mode: Flow<ThemeMode>
    suspend fun save(mode: ThemeMode)
}

private val Context.uiPreferences by preferencesDataStore(name = "ui_preferences")
private val themeKey = stringPreferencesKey("field_theme")

internal class PreferenceThemeStore(private val preferences: DataStore<Preferences>) : ThemeStore {
    override val mode = preferences.data.map { values ->
        when (values.asMap()[themeKey]) {
            "light" -> ThemeMode.Light
            "dark" -> ThemeMode.Dark
            else -> ThemeMode.System
        }
    }

    override suspend fun save(mode: ThemeMode) {
        preferences.edit {
            it[themeKey] = when (mode) {
                ThemeMode.System -> "system"
                ThemeMode.Light -> "light"
                ThemeMode.Dark -> "dark"
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object UiPreferencesModule {
    @Provides
    @Singleton
    fun provideThemeStore(@ApplicationContext context: Context): ThemeStore =
        PreferenceThemeStore(context.uiPreferences)
}
