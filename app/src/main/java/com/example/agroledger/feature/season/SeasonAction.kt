package com.example.agroledger.feature.season

import java.time.LocalDate
import java.util.UUID

sealed interface SeasonAction {
    data object RetryLoad : SeasonAction
    data object RetrySelection : SeasonAction
    data class SelectSeason(val id: UUID) : SeasonAction
    data object OpenCreate : SeasonAction
    data class OpenEdit(val id: UUID) : SeasonAction
    data object Later : SeasonAction
    data object CancelForm : SeasonAction
    data class ChangeName(val name: String) : SeasonAction
    data class ChangeStartDate(val date: LocalDate) : SeasonAction
    data class ChangeEndDate(val date: LocalDate?) : SeasonAction
    data class ChangeDescription(val description: String?) : SeasonAction
    data object SaveForm : SeasonAction
    data class Complete(val id: UUID) : SeasonAction
    data class Archive(val id: UUID) : SeasonAction
}
