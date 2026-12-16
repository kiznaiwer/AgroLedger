package com.example.agroledger.feature.season

import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.repository.SeasonMutationFailure
import com.example.agroledger.domain.validation.SeasonFieldError
import java.io.Serializable
import java.time.LocalDate
import java.util.UUID

data class SeasonUiState(
    val list: SeasonListState = SeasonListState.Loading,
    val form: SeasonFormState? = null,
    val formSession: Any? = null,
    val dirty: Boolean = false,
    val createdId: UUID? = null,
    val retrySelectionId: UUID? = null,
    val pendingSelectionId: UUID? = null,
    val isWriting: Boolean = false,
    val mutationError: SeasonMutationError? = null,
    val selectedSeasonId: UUID? = null,
    val selectionLoad: SelectionLoad = SelectionLoad.READY,
)

internal val SeasonUiState.rows get() = (list as? SeasonListState.Content)?.seasons.orEmpty()
internal val SeasonUiState.writesBlocked get() = isWriting || pendingSelectionId != null

enum class SelectionLoad { LOADING, READY, ERROR }

sealed interface SeasonListState {
    data object Loading : SeasonListState
    data object Empty : SeasonListState
    data class Content(val seasons: List<Season>) : SeasonListState
    data object Error : SeasonListState
}

enum class SeasonFormMode {
    CREATE,
    EDIT,
}

private const val MAX_SAVED_FORM_CHARS = 32_768

data class SeasonFormState(
    val id: UUID,
    val mode: SeasonFormMode,
    val startDate: LocalDate,
    val name: String = "",
    val endDate: LocalDate? = null,
    val description: String? = null,
    val nameError: SeasonFieldError? = null,
    val endDateError: SeasonFieldError? = null,
) : Serializable {
    val canRestoreDraft: Boolean
        get() = name.length <= MAX_SAVED_FORM_CHARS - description.orEmpty().length
}

sealed interface SeasonMutationError {
    data class Rejected(val reason: SeasonMutationFailure) : SeasonMutationError
    data object InvalidData : SeasonMutationError
    data object Unexpected : SeasonMutationError
}
