package com.example.agroledger.feature.expense

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.feature.productioncycle.Read
import com.example.agroledger.feature.productioncycle.read
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.Serializable
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class CategoryDraft(
    val owner: String,
    val id: UUID,
    val editing: Boolean,
    val name: String,
    val changed: Boolean = false,
) : Serializable

data class CategoryState(
    val draft: CategoryDraft? = null,
    val writing: Boolean = false,
    val discard: Boolean = false,
    val error: Int? = null,
)

class CategoryEditor(
    private val handle: SavedStateHandle,
    private val repository: ExpenseCategoryRepository,
    private val scope: CoroutineScope,
    private val saved: (UUID) -> Unit = {},
) {
    private val ui = MutableStateFlow(CategoryState())
    val state = ui.asStateFlow()
    internal var session: Any? = null
        private set
    private lateinit var owner: String

    fun restore(route: String, inline: Boolean) {
        owner = route
        set(handle.get<CategoryDraft>("category")?.takeIf { it.owner == route && (!inline || !it.editing) })
    }

    private fun set(d: CategoryDraft?) {
        session = if (d == null) null else session ?: Any()
        handle["category"] = d?.takeIf { it.name.length <= 32768 }
        ui.value = CategoryState(d)
    }

    fun open(category: ExpenseCategory? = null) {
        if (ui.value.draft == null) set(CategoryDraft(owner, category?.id ?: UUID.randomUUID(),
            category != null, category?.name.orEmpty()))
    }

    fun change(name: String) {
        val s = ui.value
        if (!s.writing && !s.discard) s.draft?.let { set(it.copy(name = name, changed = true)) }
    }

    fun close(force: Boolean = false) {
        val s = ui.value
        if (s.writing) return
        if (s.draft?.changed == true && !(force && s.discard)) ui.value = s.copy(discard = true)
        else set(null)
    }

    fun keep() { ui.update { it.copy(discard = false) } }

    fun save() {
        val s = ui.value
        val d = s.draft ?: return
        if (s.writing || s.discard) return
        ui.value = CategoryState(d, writing = true)
        scope.launch {
            try {
                val result = if (d.editing) repository.update(d.id, d.name) else repository.create(d.id, d.name)
                val error = when (result) {
                    is CategoryResult.Success -> {
                        set(null)
                        saved(result.value.id)
                        return@launch
                    }
                    CategoryResult.NameBlank -> R.string.blank_name
                    is CategoryResult.Failure -> when (result.reason) {
                        CategoryFailure.NOT_FOUND -> R.string.missing_category
                        CategoryFailure.DUPLICATE_NAME -> R.string.duplicate_name
                        CategoryFailure.UUID_CONFLICT -> R.string.conflict
                    }
                }
                ui.value = CategoryState(d, error = error)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ui.value = CategoryState(d, error = R.string.season_error_unexpected)
            } finally {
                ui.update { it.copy(writing = false) }
            }
        }
    }
}

@HiltViewModel
class CategoriesViewModel @Inject constructor(
    private val repository: ExpenseCategoryRepository,
    handle: SavedStateHandle,
) : ViewModel() {
    val editor = CategoryEditor(handle, repository, viewModelScope).apply { restore("categories", false) }
    private val ui = MutableStateFlow(Read<List<ExpenseCategory>>())
    val state = ui.asStateFlow()
    private var job: Job? = null

    init { retry() }

    fun retry() {
        job?.cancel()
        job = viewModelScope.launch { read(repository::observeCategories).collect { ui.value = it } }
    }
}
