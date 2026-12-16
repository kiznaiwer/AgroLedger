package com.example.agroledger.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.ui.theme.ThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ThemeState(
    val confirmed: ThemeMode? = null,
    val readFailed: Boolean = false,
    val writing: Boolean = false,
    val failedChoice: ThemeMode? = null,
)

@HiltViewModel
class ThemeViewModel @Inject constructor(private val store: ThemeStore) : ViewModel() {
    private val ui = MutableStateFlow(ThemeState())
    val state = ui.asStateFlow()

    init { read() }

    private fun read() {
        ui.update { it.copy(readFailed = false) }
        viewModelScope.launch {
            store.mode.catch {
                if (it is CancellationException) throw it
                ui.update { value -> value.copy(confirmed = null, readFailed = true) }
            }.collect { mode -> ui.update { it.copy(confirmed = mode) } }
        }
    }

    fun retry() {
        val current = ui.value
        if (current.writing) return
        if (current.readFailed) read() else current.failedChoice?.let(::choose)
    }

    // Only one edit at a time. The observed preference, never a click, selects a row.
    fun choose(mode: ThemeMode) {
        val current = ui.value
        if (current.writing || current.confirmed == null) return
        ui.value = current.copy(writing = true, failedChoice = null)
        viewModelScope.launch {
            try {
                store.save(mode)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ui.update { it.copy(failedChoice = mode) }
            } finally {
                ui.update { it.copy(writing = false) }
            }
        }
    }
}
