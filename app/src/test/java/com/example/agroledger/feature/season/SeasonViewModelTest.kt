package com.example.agroledger.feature.season

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.model.SeasonStatus
import com.example.agroledger.domain.repository.SeasonMutationFailure
import com.example.agroledger.domain.repository.SeasonMutationResult
import com.example.agroledger.domain.repository.SeasonRepository
import com.example.agroledger.domain.repository.SelectedSeasonStore
import com.example.agroledger.domain.validation.SeasonFieldError
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SeasonViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val repository = FakeSeasonRepository()
    private val selection = FakeSelectedSeasonStore()
    private var handle = SavedStateHandle()
    private lateinit var model: SeasonViewModel
    private val state get() = model.uiState.value
    private val first = Season(
        UUID(0, 1), "Весна", LocalDate.of(2028, 2, 29), null,
        SeasonStatus.ACTIVE, "Теплица", Instant.EPOCH, Instant.EPOCH,
    )
    private val second = first.copy(id = UUID(0, 2), name = "Осень")
    private val seasons = listOf(first, second)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        model = SeasonViewModel(repository, selection, handle)
    }

    @After
    fun tearDown() {
        model.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun recreate() {
        model.viewModelScope.cancel()
        handle = SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) })
        model = SeasonViewModel(repository, selection, handle)
    }

    @Test
    fun loadsEmptyThenPopulatedListWithoutAutomaticSelection() {
        assertEquals(SeasonListState.Loading, state.list)
        assertEquals(SelectionLoad.LOADING, state.selectionLoad)
        dispatcher.scheduler.runCurrent()
        assertEquals(SeasonListState.Empty, state.list)
        repository.rows.value = Result.success(seasons)
        dispatcher.scheduler.runCurrent()
        assertEquals(SeasonListState.Content(seasons), state.list)
        assertNull(state.selectedSeasonId)
        assertTrue(selection.writes.isEmpty())
    }

    @Test
    fun roomFailureAndRepeatedRetryKeepOnePreferencesSubscription() = runTest(dispatcher) {
        repository.rows.value = Result.failure(IOException())
        selection.ids.value = Result.success(first.id)
        runCurrent()
        assertEquals(SeasonListState.Error, state.list)
        assertEquals(SelectionLoad.READY, state.selectionLoad)
        assertNull(state.selectedSeasonId)
        repository.rows.value = Result.success(seasons)
        repeat(2) { model.onAction(SeasonAction.RetryLoad) }
        assertEquals(SeasonListState.Loading, state.list)
        runCurrent()
        assertEquals(first.id, state.selectedSeasonId)
        assertEquals(2, repository.subscriptions)
        assertEquals(1, selection.subscriptions)
        assertEquals(1, repository.rows.subscriptionCount.value)
    }

    @Test
    fun selectionReadFailureAndRetryDoNotInterruptRoom() = runTest(dispatcher) {
        selection.ids.value = Result.failure(IOException())
        runCurrent()
        assertEquals(SelectionLoad.ERROR, state.selectionLoad)
        repository.rows.value = Result.success(seasons)
        runCurrent()
        assertEquals(SeasonListState.Content(seasons), state.list)
        selection.ids.value = Result.success(second.id)
        repeat(2) { model.onAction(SeasonAction.RetrySelection) }
        runCurrent()
        assertEquals(second.id, state.selectedSeasonId)
        assertEquals(SelectionLoad.READY, state.selectionLoad)
        assertEquals(1, repository.subscriptions)
        assertEquals(2, selection.subscriptions)
        assertEquals(1, selection.ids.subscriptionCount.value)
    }

    @Test
    fun selectingAfterReadFailureReopensTheSelectionStream() = runTest(dispatcher) {
        repository.rows.value = Result.success(seasons)
        selection.ids.value = Result.failure(IOException())
        runCurrent()
        model.onAction(SeasonAction.SelectSeason(second.id))
        runCurrent()
        assertEquals(SelectionLoad.READY, state.selectionLoad)
        assertEquals(second.id, state.selectedSeasonId)
        assertEquals(1, selection.ids.subscriptionCount.value)
    }

    @Test
    fun failedSelectionWriteKeepsPreviousSelectionAndAllowsRetry() = runTest(dispatcher) {
        repository.rows.value = Result.success(seasons)
        selection.ids.value = Result.success(first.id)
        selection.failWrites = true
        runCurrent()
        model.onAction(SeasonAction.SelectSeason(second.id))
        runCurrent()
        assertEquals(first.id, state.selectedSeasonId)
        assertEquals(SeasonMutationError.Unexpected, state.mutationError)
        assertFalse(state.isWriting)
        selection.failWrites = false
        model.onAction(SeasonAction.SelectSeason(second.id))
        runCurrent()
        assertEquals(second.id, state.selectedSeasonId)
        assertNull(state.mutationError)
    }

    @Test
    fun switchingAcrossStatusesDoesNotMutateSeasonsOrPickAFallback() = runTest(dispatcher) {
        val archived = second.copy(status = SeasonStatus.ARCHIVED)
        val rows = listOf(first, archived)
        repository.rows.value = Result.success(rows)
        runCurrent()
        for (season in rows) {
            model.onAction(SeasonAction.SelectSeason(season.id))
            runCurrent()
            assertEquals(season.id, state.selectedSeasonId)
            assertEquals(SeasonListState.Content(rows), state.list)
        }
        repository.rows.value = Result.success(listOf(first))
        runCurrent()
        assertNull(state.selectedSeasonId)
        model.onAction(SeasonAction.SelectSeason(archived.id))
        runCurrent()
        assertEquals(listOf(first.id, archived.id), selection.writes)
        assertTrue(repository.writes.isEmpty())
        assertTrue(repository.transitions.isEmpty())
    }

    @Test
    fun editingSendsTheOriginalIdAndAllChangedFields() = runTest(dispatcher) {
        repository.rows.value = Result.success(seasons)
        runCurrent()
        model.onAction(SeasonAction.OpenEdit(first.id))
        assertEquals(SeasonFormMode.EDIT, state.form?.mode)
        assertEquals(first.description, state.form?.description)
        assertEquals(first.name, state.form?.name)
        model.onAction(SeasonAction.ChangeName("Лето"))
        model.onAction(SeasonAction.ChangeStartDate(first.startDate.plusDays(2)))
        model.onAction(SeasonAction.ChangeEndDate(first.startDate.plusMonths(2)))
        model.onAction(SeasonAction.ChangeDescription(null))
        val expected = SeasonFormState(
            first.id, SeasonFormMode.EDIT, first.startDate.plusDays(2),
            "Лето", first.startDate.plusMonths(2), null,
        )
        model.onAction(SeasonAction.SaveForm)
        runCurrent()
        assertEquals(listOf(expected), repository.writes)
        assertNull(state.form)
        assertFalse(state.isWriting)
    }

    @Test
    fun invalidFieldsAreReportedAndClearedIndependently() = runTest(dispatcher) {
        repository.outcome = {
            SeasonMutationResult.Invalid(
                setOf(SeasonFieldError.NAME_BLANK, SeasonFieldError.END_DATE_BEFORE_START_DATE),
            )
        }
        model.onAction(SeasonAction.OpenCreate)
        model.onAction(SeasonAction.ChangeStartDate(first.startDate))
        model.onAction(SeasonAction.ChangeEndDate(first.startDate.minusDays(1)))
        model.onAction(SeasonAction.SaveForm)
        runCurrent()
        assertEquals(SeasonFieldError.NAME_BLANK, state.form?.nameError)
        assertEquals(SeasonFieldError.END_DATE_BEFORE_START_DATE, state.form?.endDateError)
        assertFalse(state.isWriting)
        model.onAction(SeasonAction.ChangeName("Исправлено"))
        assertNull(state.form?.nameError)
        assertEquals(SeasonFieldError.END_DATE_BEFORE_START_DATE, state.form?.endDateError)
        model.onAction(SeasonAction.ChangeEndDate(null))
        assertNull(state.form?.endDateError)
    }

    @Test
    fun failedCreateRetainsDraftAndRetriesTheSameUuidAfterRecreation() = runTest(dispatcher) {
        model.onAction(SeasonAction.OpenCreate)
        model.onAction(SeasonAction.ChangeName(first.name))
        model.onAction(SeasonAction.ChangeDescription(first.description))
        model.onAction(SeasonAction.ChangeStartDate(first.startDate))
        model.onAction(SeasonAction.ChangeEndDate(first.startDate.plusDays(5)))
        val draft = requireNotNull(state.form)
        assertEquals(SeasonFormMode.CREATE, draft.mode)
        repository.outcome = { throw IOException() }
        model.onAction(SeasonAction.SaveForm)
        runCurrent()
        assertEquals(SeasonMutationError.Unexpected, state.mutationError)
        assertEquals(draft, state.form)
        assertFalse(state.isWriting)
        recreate()
        assertEquals(draft, state.form)
        repository.outcome = null
        model.onAction(SeasonAction.SaveForm)
        runCurrent()
        assertEquals(listOf(draft, draft), repository.writes)
        assertNull(state.form)
        assertFalse(state.isWriting)
        recreate()
        assertNull(state.form)
    }

    @Test
    fun conflictLeavesCreateFormOpen() = runTest(dispatcher) {
        val reason = SeasonMutationFailure.UUID_CONFLICT
        repository.outcome = { SeasonMutationResult.Failure(reason) }
        model.onAction(SeasonAction.OpenCreate)
        model.onAction(SeasonAction.ChangeName("Повтор"))
        val draft = requireNotNull(state.form)
        model.onAction(SeasonAction.SaveForm)
        runCurrent()
        assertEquals(SeasonMutationError.Rejected(reason), state.mutationError)
        assertEquals(draft, state.form)
        assertFalse(state.isWriting)
    }

    @Test
    fun blockedWriteRejectsRepeatedAndCompetingActionsUntilComplete() = runTest(dispatcher) {
        repository.rows.value = Result.success(seasons)
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        repository.outcome = {
            gate.await()
            SeasonMutationResult.Success(first)
        }
        model.onAction(SeasonAction.OpenCreate)
        model.onAction(SeasonAction.ChangeName("Весна"))
        val draft = requireNotNull(state.form)
        model.onAction(SeasonAction.SaveForm)
        model.onAction(SeasonAction.SaveForm)
        runCurrent()
        assertTrue(state.isWriting)
        model.onAction(SeasonAction.CancelForm)
        model.onAction(SeasonAction.ChangeName("Замена"))
        model.onAction(SeasonAction.Complete(first.id))
        model.onAction(SeasonAction.Archive(second.id))
        model.onAction(SeasonAction.SelectSeason(second.id))
        runCurrent()
        assertEquals(draft, state.form)
        assertEquals(listOf(draft), repository.writes)
        assertTrue(repository.transitions.isEmpty())
        assertTrue(selection.writes.isEmpty())
        gate.complete(Unit)
        runCurrent()
        assertFalse(state.isWriting)
        assertNull(state.form)
    }

    @Test
    fun cancellationReleasesWriteLockWithoutReportingFailure() = runTest(dispatcher) {
        repository.outcome = { throw CancellationException() }
        model.onAction(SeasonAction.OpenCreate)
        model.onAction(SeasonAction.ChangeName("Посев"))
        val draft = requireNotNull(state.form)
        model.onAction(SeasonAction.SaveForm)
        assertTrue(state.isWriting)
        runCurrent()
        assertFalse(state.isWriting)
        assertNull(state.mutationError)
        assertEquals(draft, state.form)
        repository.outcome = null
        model.onAction(SeasonAction.SaveForm)
        runCurrent()
        assertNull(state.form)
    }

    @Test
    fun cancelClearsRestoredEditDraft() = runTest(dispatcher) {
        repository.rows.value = Result.success(seasons)
        runCurrent()
        model.onAction(SeasonAction.OpenEdit(first.id))
        model.onAction(SeasonAction.ChangeDescription("Черновик"))
        val draft = requireNotNull(state.form)
        recreate()
        assertEquals(draft, state.form)
        model.onAction(SeasonAction.CancelForm)
        recreate()
        assertNull(state.form)
    }

    @Test
    fun oversizedDraftIsNotRestoredButCanStillBeSavedInFull() = runTest(dispatcher) {
        val text = "я".repeat(32_767)
        model.onAction(SeasonAction.OpenCreate)
        model.onAction(SeasonAction.ChangeName("А"))
        model.onAction(SeasonAction.ChangeDescription(text))
        assertTrue(requireNotNull(state.form).canRestoreDraft)
        val draft = state.form
        recreate()
        assertEquals(draft, state.form)
        model.onAction(SeasonAction.ChangeName("АБ"))
        assertFalse(requireNotNull(state.form).canRestoreDraft)
        recreate()
        assertNull(state.form)
        model.onAction(SeasonAction.OpenCreate)
        model.onAction(SeasonAction.ChangeName("АБ"))
        model.onAction(SeasonAction.ChangeDescription(text))
        model.onAction(SeasonAction.SaveForm)
        runCurrent()
        assertEquals(text, repository.writes.single().description)
        assertNull(state.form)
    }
}

private class FakeSelectedSeasonStore : SelectedSeasonStore {
    val ids = MutableStateFlow(Result.success<UUID?>(null))
    val writes = mutableListOf<UUID>()
    var subscriptions = 0
    var failWrites = false

    override val selectedSeasonId = ids.onStart { subscriptions++ }.map { it.getOrThrow() }

    override suspend fun selectSeason(id: UUID) {
        writes += id
        if (failWrites) throw IOException()
        ids.value = Result.success(id)
    }
}

private class FakeSeasonRepository : SeasonRepository {
    val rows = MutableStateFlow(Result.success(emptyList<Season>()))
    val writes = mutableListOf<SeasonFormState>()
    val transitions = mutableListOf<SeasonAction>()
    var subscriptions = 0
    var outcome: (suspend () -> SeasonMutationResult)? = null

    override fun observeSeasons() = rows.onStart { subscriptions++ }.map { it.getOrThrow() }

    override fun observeSeasonById(id: UUID): Flow<Season?> =
        observeSeasons().map { seasons -> seasons.find { it.id == id } }

    override suspend fun create(
        id: UUID, name: String, startDate: LocalDate, endDate: LocalDate?, description: String?,
    ) = record(SeasonFormState(id, SeasonFormMode.CREATE, startDate, name, endDate, description))

    override suspend fun update(
        id: UUID, name: String, startDate: LocalDate, endDate: LocalDate?, description: String?,
    ) = record(SeasonFormState(id, SeasonFormMode.EDIT, startDate, name, endDate, description))

    private suspend fun record(form: SeasonFormState): SeasonMutationResult {
        writes += form
        return outcome?.invoke() ?: SeasonMutationResult.Success(
            Season(
                form.id, form.name, form.startDate, form.endDate, SeasonStatus.ACTIVE,
                form.description, Instant.EPOCH, Instant.EPOCH,
            ),
        )
    }

    override suspend fun complete(id: UUID): SeasonMutationResult {
        transitions += SeasonAction.Complete(id)
        return SeasonMutationResult.Failure(SeasonMutationFailure.NOT_FOUND)
    }

    override suspend fun archive(id: UUID): SeasonMutationResult {
        transitions += SeasonAction.Archive(id)
        return SeasonMutationResult.Failure(SeasonMutationFailure.NOT_FOUND)
    }
}
