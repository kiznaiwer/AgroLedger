package com.example.agroledger.feature.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.settings.DataStoreSelectedSeasonStore
import com.example.agroledger.ui.theme.ThemeMode
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class ThemeStoreTest {
    @Test fun missingUnknownAndAllModesRoundTripWithoutTouchingSeasonFile() = runBlocking {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val prefs = File(dir, "theme-${UUID.randomUUID()}.preferences_pb")
        val choice = File(dir, "choice-${UUID.randomUUID()}.preferences_pb")
        val id = UUID.randomUUID()
        val key = stringPreferencesKey("field_theme")
        val extra = stringPreferencesKey("unrelated")
        val job = SupervisorJob()
        try {
            val selection = DataStoreSelectedSeasonStore(PreferenceDataStoreFactory.create(
                scope = CoroutineScope(job + Dispatchers.IO), produceFile = { choice }))
            selection.selectSeason(id)
            val bytes = choice.readBytes()
            val modes = listOf(ThemeMode.System, ThemeMode.Light, ThemeMode.Dark, ThemeMode.System)
            for ((index, expected) in modes.withIndex()) {
                val owner = SupervisorJob()
                try {
                    val file = PreferenceDataStoreFactory.create(
                        scope = CoroutineScope(owner + Dispatchers.IO), produceFile = { prefs })
                    val store = PreferenceThemeStore(file)
                    assertEquals(expected, store.mode.first())
                    if (index == 0) {
                        file.edit { it[key] = "unknown"; it[extra] = "keep" }
                        assertEquals(ThemeMode.System, store.mode.first())
                    } else {
                        assertEquals(expected.name.lowercase(), file.data.first()[key])
                        assertEquals("keep", file.data.first()[extra])
                    }
                    modes.getOrNull(index + 1)?.let { store.save(it) }
                    assertArrayEquals(bytes, choice.readBytes())
                    assertEquals(id, selection.selectedSeasonId.first())
                } finally {
                    owner.cancelAndJoin()
                }
            }
        } finally {
            job.cancelAndJoin()
            choice.delete()
            prefs.delete()
        }
    }
}
