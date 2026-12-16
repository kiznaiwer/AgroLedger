package com.example.agroledger.feature.settings

import androidx.lifecycle.viewModelScope
import com.example.agroledger.ui.theme.ThemeMode
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThemeViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val source = MutableStateFlow(Result.success(ThemeMode.System))
    private var failure: Exception? = null
    private val writes = mutableListOf<ThemeMode>()
    private lateinit var model: ThemeViewModel

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        model = ThemeViewModel(object : ThemeStore {
            override val mode = source.map { it.getOrThrow() }
            override suspend fun save(mode: ThemeMode) {
                writes += mode
                failure?.let { throw it }
                source.value = Result.success(mode)
            }
        })
    }

    @After fun reset() {
        model.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun readAndWriteErrorsRetryWithoutOptimisticSelection() = runTest(dispatcher) {
        source.value = Result.failure(IOException())
        runCurrent()
        assertTrue(model.state.value.readFailed)
        assertNull(model.state.value.confirmed)
        source.value = Result.success(ThemeMode.Light)
        model.retry()
        runCurrent()
        assertEquals(ThemeMode.Light, model.state.value.confirmed)
        failure = IOException()
        model.choose(ThemeMode.Dark)
        runCurrent()
        assertEquals(ThemeMode.Light, model.state.value.confirmed)
        assertEquals(ThemeMode.Dark, model.state.value.failedChoice)
        failure = null
        model.retry()
        runCurrent()
        assertEquals(ThemeState(ThemeMode.Dark), model.state.value)
        assertEquals(listOf(ThemeMode.Dark, ThemeMode.Dark), writes)
    }

    @Test fun concurrentClicksAreBlockedAndCancellationReleasesLock() = runTest(dispatcher) {
        runCurrent()
        failure = CancellationException()
        model.choose(ThemeMode.Dark)
        model.choose(ThemeMode.Light)
        assertTrue(model.state.value.writing)
        runCurrent()
        assertEquals(ThemeState(ThemeMode.System), model.state.value)
        failure = null
        model.choose(ThemeMode.Light)
        model.choose(ThemeMode.Dark)
        runCurrent()
        assertEquals(listOf(ThemeMode.Dark, ThemeMode.Light), writes)
        assertEquals(ThemeState(ThemeMode.Light), model.state.value)
    }
}
