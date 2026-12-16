package com.example.agroledger.feature.season

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.model.SeasonStatus
import com.example.agroledger.ui.theme.AgroLedgerTheme
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeasonSavedStateTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun restoredConfirmationResolvesCurrentNameAndTargetsOriginalId() {
        val season = Season(
            UUID.randomUUID(), "До изменения", LocalDate.of(2028, 2, 29), null,
            SeasonStatus.ACTIVE, null, Instant.EPOCH, Instant.EPOCH,
        )
        val rows = mutableStateOf(listOf(season))
        val actions = mutableListOf<SeasonAction>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            AgroLedgerTheme {
                SeasonScreen(SeasonUiState(list = SeasonListState.Content(rows.value)), { actions.add(it) })
            }
        }
        compose.onNodeWithText("Действия · До изменения").performClick()
        compose.onNodeWithText("Завершить").performClick()
        compose.onNodeWithText("Сезон «До изменения»", substring = true).assertIsDisplayed()
        val stale = compose.onNode(hasText("Завершить") and hasAnyAncestor(isDialog()))
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle { rows.value = listOf(season.copy(name = "После изменения")) }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { stale(); assertEquals(0, actions.size) }
        compose.onNodeWithText("Сезон «После изменения»", substring = true).assertIsDisplayed()
        compose.onNode(hasText("Завершить") and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertEquals(listOf(SeasonAction.Complete(season.id)), actions) }
    }

    @Test
    fun managementRejectsSelectionFromBeforeExternalRoundTrip() {
        val season = Season(
            UUID.randomUUID(), "Весна", LocalDate.of(2028, 2, 29), null,
            SeasonStatus.ACTIVE, null, Instant.EPOCH, Instant.EPOCH,
        )
        val target = season.copy(id = UUID.randomUUID(), name = "Осень")
        val state = mutableStateOf(SeasonUiState(list = SeasonListState.Content(listOf(season, target)),
            selectedSeasonId = season.id))
        val actions = mutableListOf<SeasonAction>()
        compose.setContent {
            AgroLedgerTheme {
                SeasonScreen(state.value, { actions.add(it) }, current = { state.value })
            }
        }
        val select = compose.onNodeWithText("Выбрать сезон")
        val stale = select.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle { state.value = state.value.copy(selectedSeasonId = null) }
        compose.runOnIdle { state.value = state.value.copy(selectedSeasonId = season.id) }
        compose.runOnIdle { stale(); assertEquals(0, actions.size) }
        select.performClick()
        compose.runOnIdle { assertEquals(listOf(SeasonAction.SelectSeason(target.id)), actions) }
    }

    @Test
    fun oversizedDraftWarnsWithoutDisablingSave() {
        val draft = SeasonFormState(
            id = UUID.randomUUID(),
            mode = SeasonFormMode.CREATE,
            startDate = LocalDate.of(2028, 2, 29),
            name = "А",
            description = "б".repeat(32_768),
        )
        compose.setContent {
            AgroLedgerTheme {
                SeasonFormDialog(draft, isWriting = false, mutationError = null, onAction = {})
            }
        }
        compose.onNodeWithText("Большой черновик", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Сохранить").assertIsEnabled()
    }
}
