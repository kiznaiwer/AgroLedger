package com.example.agroledger.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectedSeasonStoreIntegrationTest {
    private lateinit var file: File
    private val id = UUID.randomUUID()

    @Before
    fun createPath() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        file = File(cache, "selection-${UUID.randomUUID()}.preferences_pb")
    }

    @After
    fun removeTemporaryPreferences() {
        file.delete()
    }

    private suspend fun withPreferences(block: suspend (DataStore<Preferences>) -> Unit) {
        val job = SupervisorJob()
        try {
            val preferences = PreferenceDataStoreFactory.create(
                corruptionHandler = seasonCorruptionHandler,
                scope = CoroutineScope(job + Dispatchers.IO),
                produceFile = { file },
            )
            block(preferences)
        } finally {
            job.cancelAndJoin()
        }
    }

    private suspend fun withStore(block: suspend (DataStoreSelectedSeasonStore) -> Unit) {
        withPreferences { block(DataStoreSelectedSeasonStore(it)) }
    }

    @Test
    fun emptyStoreThenSelectionSurvivesReopening() = runBlocking {
        withStore { store ->
            assertNull(store.selectedSeasonId.first())
            store.selectSeason(id)
            assertEquals(id, store.selectedSeasonId.first())
        }
        withStore { assertEquals(id, it.selectedSeasonId.first()) }
    }

    @Test
    fun malformedValuesOnDiskCanBeReplacedByAValidSelection() = runBlocking {
        val key = "selected_season_id"
        for (invalid in listOf(stringPreferencesKey(key) to "invalid", intPreferencesKey(key) to 123)) {
            withPreferences { preferences ->
                preferences.updateData { preferencesOf(invalid) }
            }
            withStore { store ->
                assertNull(store.selectedSeasonId.first())
                store.selectSeason(id)
                assertEquals(id, store.selectedSeasonId.first())
            }
        }
    }

    @Test
    fun corruptFileRecoversToNoSelectionAndAcceptsDurableWrite() = runBlocking {
        file.writeBytes(byteArrayOf(0x0a, 0x7f, 0x01))
        withStore { store ->
            assertNull(store.selectedSeasonId.first())
            store.selectSeason(id)
        }
        withStore { assertEquals(id, it.selectedSeasonId.first()) }
    }
}
