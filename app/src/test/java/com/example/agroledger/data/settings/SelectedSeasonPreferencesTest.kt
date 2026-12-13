package com.example.agroledger.data.settings

import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectedSeasonPreferencesTest {
    private val key = stringPreferencesKey("selected_season_id")

    @Test
    fun canonicalUuidIsReadRegardlessOfCase() {
        val id = UUID.fromString("233d040d-3930-4500-9e41-781f884ab218")
        assertEquals(id, preferencesOf(key to id.toString()).readSelectedSeasonId())
        assertEquals(id, preferencesOf(key to id.toString().uppercase()).readSelectedSeasonId())
    }

    @Test
    fun missingOrCorruptSelectionDoesNotSelectAnotherSeason() {
        assertNull(preferencesOf().readSelectedSeasonId())
        assertNull(preferencesOf(key to "invalid").readSelectedSeasonId())
        assertNull(preferencesOf(key to "1-2-3-4-5").readSelectedSeasonId())
        assertNull(preferencesOf(intPreferencesKey(key.name) to 1).readSelectedSeasonId())
    }
}
