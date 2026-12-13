package com.example.agroledger.feature.season

import androidx.annotation.MainThread
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.domain.repository.SeasonMutationFailure
import com.example.agroledger.domain.repository.SeasonMutationResult
import com.example.agroledger.domain.repository.SeasonRepository
import com.example.agroledger.domain.repository.SelectedSeasonStore
import com.example.agroledger.domain.validation.SeasonField
import com.example.agroledger.domain.validation.SeasonValidationResult
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.util.Collections
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val FORM_KEY = "season_form"
// Keep the saved instance state small even when a large description is pasted.
private const val MAX_SAVED_FORM_CHARS = 32_768

@HiltViewModel
class SeasonViewModel @Inject constructor(
    private val repository: SeasonRepository,
    private val selectedSeasonStore: SelectedSeasonStore,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val _uiState = MutableStateFlow(SeasonUiState(form = savedStateHandle[FORM_KEY]))
    val uiState: StateFlow<SeasonUiState> = _uiState.asStateFlow()

    // Room and preferences can emit in either order. Only expose IDs present in the list.
    private var storedSeasonId: UUID? = null

    init {
        observeSeasons()
        observeSelection()
    }

    @MainThread
    fun onAction(action: SeasonAction) {
        if (_uiState.value.isWriting && action != SeasonAction.RetryLoad) return

        when (action) {
            SeasonAction.RetryLoad -> {
                if (_uiState.value.list == SeasonListState.Error) observeSeasons()
            }
            SeasonAction.RetrySelection -> {
                if (_uiState.value.selectionLoad == SelectionLoad.ERROR) observeSelection()
            }
            is SeasonAction.SelectSeason -> selectSeason(action.id)
            SeasonAction.OpenCreate -> openCreateForm()
            is SeasonAction.OpenEdit -> openEditForm(action.id)
            SeasonAction.CancelForm -> setForm(null)
            is SeasonAction.ChangeName -> editForm {
                it.copy(name = action.name, nameError = null)
            }
            is SeasonAction.ChangeStartDate -> editForm {
                it.copy(startDate = action.date, endDateError = null)
            }
            is SeasonAction.ChangeEndDate -> editForm {
                it.copy(endDate = action.date, endDateError = null)
            }
            is SeasonAction.ChangeDescription -> editForm {
                it.copy(description = action.description)
            }
            SeasonAction.SaveForm -> saveForm()
            is SeasonAction.Complete -> writeSeason { repository.complete(action.id) }
            is SeasonAction.Archive -> writeSeason { repository.archive(action.id) }
        }
    }

    private fun observeSeasons() {
        _uiState.update { it.copy(list = SeasonListState.Loading) }
        viewModelScope.launch {
            try {
                repository.observeSeasons().collect { seasons ->
                    val list = if (seasons.isEmpty()) {
                        SeasonListState.Empty
                    } else {
                        SeasonListState.Content(Collections.unmodifiableList(seasons.toList()))
                    }
                    _uiState.update { it.copy(list = list, selectedSeasonId = list.resolveSelection()) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(list = SeasonListState.Error, selectedSeasonId = null) }
            }
        }
    }

    private fun SeasonListState.resolveSelection(): UUID? {
        val id = storedSeasonId ?: return null
        return id.takeIf { this is SeasonListState.Content && seasons.any { it.id == id } }
    }

    private fun observeSelection() {
        _uiState.update { it.copy(selectionLoad = SelectionLoad.LOADING) }
        viewModelScope.launch {
            try {
                selectedSeasonStore.selectedSeasonId.collect { id ->
                    storedSeasonId = id
                    _uiState.update {
                        it.copy(
                            selectedSeasonId = it.list.resolveSelection(),
                            selectionLoad = SelectionLoad.READY,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                storedSeasonId = null
                _uiState.update { it.copy(selectedSeasonId = null, selectionLoad = SelectionLoad.ERROR) }
            }
        }
    }

    private fun selectSeason(id: UUID) {
        val list = _uiState.value.list as? SeasonListState.Content ?: return
        if (list.seasons.none { it.id == id }) return

        performWrite {
            selectedSeasonStore.selectSeason(id)
            if (_uiState.value.selectionLoad == SelectionLoad.ERROR) observeSelection()
        }
    }

    private fun openCreateForm() {
        if (_uiState.value.form != null) return
        setForm(
            SeasonFormState(
                id = UUID.randomUUID(),
                mode = SeasonFormMode.CREATE,
                startDate = LocalDate.now(),
            ),
        )
    }

    private fun openEditForm(id: UUID) {
        if (_uiState.value.form != null) return
        val list = when (val state = _uiState.value.list) {
            is SeasonListState.Content -> state.seasons
            SeasonListState.Empty -> emptyList()
            SeasonListState.Loading, SeasonListState.Error -> return
        }
        val season = list.firstOrNull { it.id == id }
        if (season == null) {
            _uiState.update {
                it.copy(mutationError = SeasonMutationError.Rejected(SeasonMutationFailure.NOT_FOUND))
            }
            return
        }

        setForm(
            SeasonFormState(
                id = season.id,
                mode = SeasonFormMode.EDIT,
                startDate = season.startDate,
                name = season.name,
                endDate = season.endDate,
                description = season.description,
            ),
        )
    }

    private fun setForm(form: SeasonFormState?) {
        savedStateHandle[FORM_KEY] = form?.takeIf {
            it.name.length + it.description.orEmpty().length <= MAX_SAVED_FORM_CHARS
        }
        _uiState.update { it.copy(form = form, mutationError = null) }
    }

    private fun editForm(edit: (SeasonFormState) -> SeasonFormState) {
        val form = _uiState.value.form ?: return
        setForm(edit(form))
    }

    private fun saveForm() {
        val form = _uiState.value.form ?: return
        writeSeason(formSubmission = true) {
            when (form.mode) {
                SeasonFormMode.CREATE -> repository.create(
                    form.id, form.name, form.startDate, form.endDate, form.description,
                )
                SeasonFormMode.EDIT -> repository.update(
                    form.id, form.name, form.startDate, form.endDate, form.description,
                )
            }
        }
    }

    private fun writeSeason(
        formSubmission: Boolean = false,
        mutation: suspend () -> SeasonMutationResult,
    ) = performWrite {
        when (val result = mutation()) {
            is SeasonMutationResult.Success -> if (formSubmission) setForm(null)
            is SeasonMutationResult.Failure -> _uiState.update {
                it.copy(mutationError = SeasonMutationError.Rejected(result.reason))
            }
            is SeasonMutationResult.Invalid -> {
                if (formSubmission) {
                    val validation = SeasonValidationResult(result.errors)
                    editForm {
                        it.copy(
                            nameError = validation.errorFor(SeasonField.NAME),
                            endDateError = validation.errorFor(SeasonField.DATE_RANGE),
                        )
                    }
                } else {
                    _uiState.update { it.copy(mutationError = SeasonMutationError.InvalidData) }
                }
            }
        }
    }

    private fun performWrite(write: suspend () -> Unit) {
        _uiState.update { it.copy(isWriting = true, mutationError = null) }
        viewModelScope.launch {
            try {
                write()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(mutationError = SeasonMutationError.Unexpected) }
            } finally {
                _uiState.update { it.copy(isWriting = false) }
            }
        }
    }
}
