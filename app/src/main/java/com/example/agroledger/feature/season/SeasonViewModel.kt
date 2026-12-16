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

private const val PENDING_CHOICE = "season_choice_awaiting_read"
private const val FORM_KEY = "season_form"

@HiltViewModel
class SeasonViewModel @Inject constructor(
    private val repository: SeasonRepository,
    private val selectedSeasonStore: SelectedSeasonStore,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private var original = savedStateHandle.get<SeasonFormState>("season_original")
    private val _uiState = MutableStateFlow(
        savedStateHandle.get<SeasonFormState>(FORM_KEY).let { restored ->
            SeasonUiState(form = restored, formSession = restored?.let { Any() },
                dirty = restored != null && restored.fields() != original,
                createdId = savedStateHandle["created_season"],
                pendingSelectionId = savedStateHandle[PENDING_CHOICE])
        }
    )
    val uiState: StateFlow<SeasonUiState> = _uiState.asStateFlow()

    // Room and preferences can emit in either order. Only expose IDs present in the list.
    private var storedSeasonId: UUID? = null

    init {
        observeSeasons()
        observeSelection()
    }

    // A direct creation Visit must not reopen an already completed form on recreation.
    internal fun startCreate() {
        if (savedStateHandle.get<Boolean>("started") == true) return
        savedStateHandle["started"] = true
        openCreateForm()
    }

    private fun SeasonFormState.fields() = copy(nameError = null, endDateError = null)

    private fun showCreated(id: UUID?) {
        savedStateHandle["created_season"] = id
        savedStateHandle.remove<UUID>(PENDING_CHOICE)
        _uiState.update {
            it.copy(createdId = id, retrySelectionId = null, pendingSelectionId = null, mutationError = null)
        }
    }

    @MainThread
    fun onAction(action: SeasonAction) {
        val current = _uiState.value
        if (current.isWriting && action != SeasonAction.RetryLoad) return
        if (current.pendingSelectionId != null && action != SeasonAction.RetryLoad &&
            action != SeasonAction.RetrySelection && action != SeasonAction.Later) return
        if (current.createdId != null && action !in listOf(SeasonAction.Later, SeasonAction.RetryLoad,
                SeasonAction.RetrySelection, SeasonAction.SelectSeason(current.createdId))) return
        when (action) {
            SeasonAction.Later -> showCreated(null)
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
                    reconcileSelection()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(list = SeasonListState.Error, selectedSeasonId = null) }
                reconcileSelection()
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
                    reconcileSelection()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                storedSeasonId = null
                _uiState.update { it.copy(selectedSeasonId = null, selectionLoad = SelectionLoad.ERROR) }
                reconcileSelection()
            }
        }
    }

    // A successful write is not evidence that a corresponding row has been observed.
    // Reconcile on both streams, including their retries, regardless of emission order.
    private fun reconcileSelection() {
        val state = _uiState.value
        val target = state.pendingSelectionId ?: return
        if (state.selectionLoad == SelectionLoad.READY && state.selectedSeasonId == target) {
            if (state.createdId == target) showCreated(null)
            else savedStateHandle.remove<UUID>(PENDING_CHOICE)
            _uiState.update { it.copy(pendingSelectionId = null, isWriting = false) }
        } else if (state.selectionLoad == SelectionLoad.ERROR || state.rows.none { it.id == target }) {
            // Release Back and read retries, but keep the target and reject all further writes.
            _uiState.update { it.copy(isWriting = false) }
        }
    }

    private fun selectSeason(id: UUID) {
        val state = _uiState.value
        if (state.rows.none { it.id == id }) return
        if (state.selectionLoad == SelectionLoad.READY && state.selectedSeasonId == id) {
            if (state.createdId == id) showCreated(null)
            else _uiState.update { it.copy(retrySelectionId = null, mutationError = null) }
            return
        }

        performWrite {
            try {
                selectedSeasonStore.selectSeason(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _uiState.update { it.copy(retrySelectionId = id) }
                throw failure
            }
            savedStateHandle[PENDING_CHOICE] = id
            _uiState.update { it.copy(pendingSelectionId = id) }
            if (state.selectionLoad == SelectionLoad.ERROR && uiState.value.selectionLoad == SelectionLoad.ERROR) {
                observeSelection()
            }
            reconcileSelection()
        }
    }

    private fun openCreateForm() {
        if (_uiState.value.form != null) return
        val today = LocalDate.now()
        setForm(
            SeasonFormState(
                id = UUID.randomUUID(),
                mode = SeasonFormMode.CREATE,
                startDate = today,
                name = "Сезон ${today.year}",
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
        val previous = _uiState.value
        if (previous.form == null || form == null) original = form
        val small = form?.takeIf { it.canRestoreDraft }
        savedStateHandle[FORM_KEY] = small
        savedStateHandle["season_original"] = original?.takeIf { small != null && it.canRestoreDraft }
        val session = if (form == null) null else previous.formSession ?: Any()
        _uiState.update {
            it.copy(form = form, formSession = session, dirty = form != null && form.fields() != original,
                mutationError = null, retrySelectionId = null)
        }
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
            is SeasonMutationResult.Success -> if (formSubmission) {
                val created = uiState.value.form?.mode == SeasonFormMode.CREATE
                setForm(null)
                if (created) showCreated(result.season.id)
            }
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
        _uiState.update { it.copy(isWriting = true, mutationError = null, retrySelectionId = null) }
        viewModelScope.launch {
            try {
                write()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(mutationError = SeasonMutationError.Unexpected) }
            } finally {
                _uiState.update { if (it.pendingSelectionId == null) it.copy(isWriting = false) else it }
            }
        }
    }
}
