package com.example.agroledger.feature.crop

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.Serializable
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import com.example.agroledger.feature.productioncycle.Read
import com.example.agroledger.feature.productioncycle.read
import com.example.agroledger.feature.productioncycle.message
import kotlinx.coroutines.CoroutineScope

data class NameDraft(
    val parent: UUID?,
    val id: UUID = UUID.randomUUID(),
    val editing: Boolean = false,
    val name: String = "",
    val changed: Boolean = false,
) : Serializable

data class NameState(
    val draft: NameDraft? = null,
    val writing: Boolean = false,
    val error: Int? = null,
    val discard: Boolean = false,
)

// Shared by the standalone directory and inline creation. Each owner has its own handle.
class NameEditor(
    private val handle: SavedStateHandle,
    private val crops: CropRepository,
    private val varieties: VarietyRepository,
    private val scope: CoroutineScope,
    private val saved: (NameDraft) -> Unit = {},
) {
    private val ui = MutableStateFlow(NameState())
    val state = ui.asStateFlow()
    internal var session: Any? = null
        private set

    fun restore(owner: String, allowed: (NameDraft) -> Boolean) {
        val draft = handle.get<NameDraft>("name")?.takeIf { handle.get<String>("owner") == owner && allowed(it) }
        handle["owner"] = owner
        set(draft)
    }

    private fun set(draft: NameDraft?) {
        session = if (draft == null) null else session ?: Any()
        handle["name"] = draft?.takeIf { it.name.length <= 32768 }
        ui.value = NameState(draft)
    }

    fun open(draft: NameDraft) {
        if (ui.value.draft == null) set(draft)
    }

    fun change(name: String) {
        if (!ui.value.writing && !ui.value.discard) ui.value.draft?.let { set(it.copy(name = name, changed = true)) }
    }

    fun close(force: Boolean = false) {
        if (ui.value.writing) return
        if (!force && ui.value.draft?.changed == true) ui.value = ui.value.copy(discard = true)
        else set(null)
    }

    fun keep() { ui.value = ui.value.copy(discard = false) }

    fun save() {
        val d = ui.value.draft ?: return
        if (ui.value.writing || ui.value.discard) return
        val name = CatalogName.parse(d.name)?.display
        if (name == null) {
            ui.value = ui.value.copy(error = R.string.blank_name)
            return
        }
        ui.value = NameState(d, writing = true)
        scope.launch {
            try {
                val result = when {
                    d.parent == null && d.editing -> crops.update(d.id, name)
                    d.parent == null -> crops.create(d.id, name)
                    d.editing -> varieties.update(d.id, name)
                    else -> varieties.create(d.id, d.parent, name)
                }
                if (result is ProductionResult.Success) {
                    set(null)
                    saved(d)
                } else ui.value = NameState(d, error = result.message())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ui.value = NameState(d, error = R.string.season_error_unexpected)
            } finally {
                ui.update { it.copy(writing = false) }
            }
        }
    }
}

data class CatalogState(
    val parent: Crop? = null,
    val rows: List<Pair<UUID, String>> = emptyList(),
)

@HiltViewModel
class CatalogViewModel @Inject constructor(
    private val crops: CropRepository,
    private val varieties: VarietyRepository,
    handle: SavedStateHandle,
) : ViewModel() {
    val editor = NameEditor(handle, crops, varieties, viewModelScope)
    private val ui = MutableStateFlow(Read<CatalogState>())
    val state = ui.asStateFlow()
    private var job: kotlinx.coroutines.Job? = null

    fun load(parent: UUID?) {
        if (job == null) editor.restore("catalog/$parent") { it.parent == parent }
        job?.cancel()
        job = viewModelScope.launch {
            read {
                if (parent == null) crops.observeCrops().map { list ->
                    CatalogState(rows = list.map { it.id to it.name })
                } else combine(crops.observeCropById(parent), varieties.observeVarieties(parent)) { crop, list ->
                    CatalogState(crop, list.map { it.id to it.name })
                }
            }.collect { ui.value = it }
        }
    }
}
