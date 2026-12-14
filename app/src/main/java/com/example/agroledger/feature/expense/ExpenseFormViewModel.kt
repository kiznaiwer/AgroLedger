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
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import com.example.agroledger.domain.validation.*
import java.time.Clock
import javax.inject.Provider

enum class ExpenseMode { SEASON, CYCLE, EDIT }

data class ExpenseDraft(
    val mode: ExpenseMode,
    val owner: UUID,
    val id: UUID,
    val season: UUID,
    val date: LocalDate,
    val cycle: UUID? = null,
    val category: UUID? = null,
    val type: ExpenseType? = null,
    val amount: String = "",
    val comment: String = "",
    val changed: Boolean = false,
) : Serializable {
    val large get() = amount.length + comment.length > 32768
}

data class ExpenseChoices(
    val seasons: List<Season>,
    val categories: List<ExpenseCategory>,
    val existing: ExpenseDetails?,
    val origin: ProductionCycle?,
)

sealed interface ExpenseAction {
    data class Save(val input: ExpenseInput) : ExpenseAction
    data class Delete(val row: ExpenseDetails) : ExpenseAction
}

data class ExpensePending(
    val draft: ExpenseDraft,
    val original: Expense?,
    val action: ExpenseAction,
    val accepted: Set<SeasonConfirmation> = emptySet(),
    val missing: Set<SeasonConfirmation> = emptySet(),
)

data class ExpenseFormState(
    val draft: ExpenseDraft? = null,
    val choices: Read<ExpenseChoices> = Read(),
    val positions: Read<List<ProductionCycleDetails>> = Read(),
    val pending: ExpensePending? = null,
    val writing: Boolean = false,
    val finished: Boolean = false,
    val discard: Boolean = false,
    val moneyError: MoneyError? = null,
    val error: Int? = null,
)

@HiltViewModel
class ExpenseFormViewModel @Inject constructor(
    private val expenses: ExpenseRepository,
    private val categories: ExpenseCategoryRepository,
    private val seasons: SeasonRepository,
    private val cycles: ProductionCycleRepository,
    private val clocks: Provider<Clock>,
    private val handle: SavedStateHandle,
) : ViewModel() {
    private val ui = MutableStateFlow(ExpenseFormState())
    val state = ui.asStateFlow()
    val editor = CategoryEditor(handle, categories, viewModelScope) { category(it) }
    private lateinit var mode: ExpenseMode
    private lateinit var owner: UUID
    private val route get() = "$mode/$owner"
    private var reading: Job? = null
    private var positions: Job? = null

    fun start(mode: ExpenseMode, owner: UUID) {
        if (reading != null || ui.value.finished) return
        this.mode = mode
        this.owner = owner
        if (handle.get<String>("completedExpense") == route) {
            ui.value = ExpenseFormState(finished = true)
            return
        }
        val restored = handle.get<ExpenseDraft>("expense")?.takeIf {
            it.mode == mode && it.owner == owner && when (mode) {
                ExpenseMode.SEASON -> it.season == owner
                ExpenseMode.EDIT -> it.id == owner
                ExpenseMode.CYCLE -> true
            }
        }
        if (restored != null) {
            store(restored)
            editor.restore("$route/${restored.id}", true)
        }
        retry()
    }

    fun retry() {
        if (ui.value.writing || ui.value.finished) return
        reading?.cancel()
        reading = viewModelScope.launch {
            read {
                val original = if (mode == ExpenseMode.EDIT) expenses.observeDetailsById(owner) else flowOf(null)
                val origin = if (mode == ExpenseMode.CYCLE) cycles.observeProductionCycleById(owner) else flowOf(null)
                combine(seasons.observeSeasons(), categories.observeCategories(), original, origin, ::ExpenseChoices)
            }.collect { result ->
                val data = result.data
                ui.update { s ->
                    if (s.pending != null && (data == null || data.existing?.expense != s.pending.original)) {
                        s.copy(choices = result, pending = null, error = R.string.expense_changed)
                    } else s.copy(choices = result)
                }
                if (data != null && ui.value.draft == null && !ui.value.finished) {
                    val initial = initialDraft(data) ?: return@collect
                    store(initial)
                    editor.restore("$route/${initial.id}", true)
                    loadPositions(initial.season)
                }
            }
        }
        ui.value.draft?.let { if (positions == null || ui.value.positions.failed) loadPositions(it.season) }
    }

    private fun initialDraft(data: ExpenseChoices): ExpenseDraft? {
        if (mode == ExpenseMode.EDIT) {
            val row = data.existing ?: return null
            val e = row.expense
            return ExpenseDraft(mode, owner, e.id, row.seasonId, e.date, e.cycleId, e.categoryId,
                e.type, Byn.format(e.amountKopecks), e.comment.orEmpty())
        }
        val season = if (mode == ExpenseMode.CYCLE) data.origin?.seasonId ?: return null else owner
        if (data.seasons.none { it.id == season }) return null
        val id = handle.get<UUID>("expenseId")?.takeIf { handle.get<String>("expenseRoute") == route }
            ?: UUID.randomUUID()
        return ExpenseDraft(mode, owner, id, season, LocalDate.now(clocks.get()), data.origin?.id)
    }

    private fun loadPositions(season: UUID) {
        positions?.cancel()
        ui.update { it.copy(positions = Read()) }
        positions = viewModelScope.launch {
            read { cycles.observeDetails(season) }.collect { rows ->
                if (ui.value.draft?.season == season) ui.update { it.copy(positions = rows) }
            }
        }
    }

    private fun store(d: ExpenseDraft) {
        handle["expenseRoute"] = route
        handle["expenseId"] = d.id
        handle["expense"] = d.takeUnless { it.large }
        ui.update { it.copy(draft = d, error = null, moneyError = null, pending = null) }
    }

    private fun busy() = ui.value.writing || ui.value.finished || editor.state.value.draft != null

    private fun change(transform: (ExpenseDraft) -> ExpenseDraft) {
        if (busy() || ui.value.discard) return
        val d = ui.value.draft ?: return
        val next = transform(d)
        if (next == d) return
        store(next.copy(changed = true))
        if (next.season != d.season) loadPositions(next.season)
    }

    fun season(id: UUID) = change {
        if (mode == ExpenseMode.EDIT && it.season != id) it.copy(season = id, cycle = null) else it
    }
    fun cycle(id: UUID) = change { it.copy(cycle = id) }
    fun category(id: UUID) = change { it.copy(category = id) }
    fun type(value: ExpenseType) = change { it.copy(type = value) }
    fun amount(value: String) = change { it.copy(amount = value) }
    fun date(value: LocalDate) = change { it.copy(date = value) }
    fun comment(value: String) = change { it.copy(comment = value) }

    fun addCategory() {
        if (busy() || ui.value.draft == null || ui.value.discard) return
        cancel()
        editor.open()
    }

    fun cancel() { if (!busy()) ui.update { it.copy(pending = null, discard = false) } }

    fun leave(force: Boolean = false) {
        val s = ui.value
        if (!::owner.isInitialized || busy()) return
        when {
            s.pending != null -> cancel()
            s.discard && !force -> cancel()
            s.draft?.changed == true && !s.discard -> ui.value = s.copy(discard = true)
            else -> finish()
        }
    }

    private fun finish() {
        handle["completedExpense"] = route
        handle.remove<ExpenseDraft>("expense")
        ui.update { it.copy(finished = true, discard = false, pending = null) }
    }

    fun save() {
        val s = ui.value
        val d = s.draft ?: return
        val choices = s.choices.data ?: return
        if (busy() || s.discard || s.pending != null) return
        val money = Byn.parse(d.amount)
        val error = when {
            mode == ExpenseMode.EDIT && choices.existing == null -> R.string.missing
            mode == ExpenseMode.CYCLE && choices.origin?.seasonId != d.season -> R.string.missing_position
            choices.seasons.none { it.id == d.season } -> R.string.season_error_not_found
            d.cycle == null -> R.string.choose_position
            s.positions.data?.any { it.cycle.id == d.cycle } != true -> R.string.missing_position
            d.type == null -> R.string.choose_type
            d.category == null -> R.string.choose_category
            choices.categories.none { it.id == d.category } -> R.string.missing_category
            else -> null
        }
        if (money is MoneyInput.Invalid || error != null) {
            ui.value = s.copy(error = error, moneyError = (money as? MoneyInput.Invalid)?.error)
            return
        }
        val input = ExpenseInput(d.id, requireNotNull(d.cycle), requireNotNull(d.category),
            requireNotNull(d.type), (money as MoneyInput.Valid).kopecks, d.date, d.comment)
        execute(ExpensePending(d, choices.existing?.expense, ExpenseAction.Save(input)))
    }

    fun requestDelete() {
        val s = ui.value
        val row = s.choices.data?.existing ?: return
        val d = s.draft ?: return
        if (busy() || s.discard || s.pending != null || mode != ExpenseMode.EDIT) return
        ui.value = s.copy(pending = ExpensePending(d, row.expense, ExpenseAction.Delete(row)), error = null)
    }

    fun confirm(pending: ExpensePending) {
        val s = ui.value
        if (busy() || s.pending !== pending || pending.draft != s.draft || s.discard) return
        val accepted = pending.accepted.filterNot { old ->
            pending.missing.any { it.seasonId == old.seasonId }
        }.toSet() + pending.missing
        execute(pending.copy(accepted = accepted, missing = emptySet()))
    }

    private fun execute(intent: ExpensePending) {
        ui.update { it.copy(writing = true, pending = null, moneyError = null, error = null) }
        viewModelScope.launch {
            try {
                // A user may leave either dialog open while the record changes.
                if (intent.original != null && expenses.observeById(owner).first() != intent.original) {
                    ui.update { it.copy(error = R.string.expense_changed) }
                    return@launch
                }
                val result = when (val action = intent.action) {
                    is ExpenseAction.Delete -> expenses.delete(action.row.expense.id, intent.accepted)
                    is ExpenseAction.Save -> if (mode == ExpenseMode.EDIT) expenses.update(action.input, intent.accepted)
                        else expenses.create(action.input, intent.accepted)
                }
                when (result) {
                    is ExpenseResult.Success -> finish()
                    is ExpenseResult.ConfirmationRequired -> ui.update { s ->
                        if (s.choices.data?.existing?.expense != intent.original)
                            s.copy(error = R.string.expense_changed)
                        else s.copy(pending = intent.copy(missing = result.missing))
                    }
                    is ExpenseResult.Invalid -> ui.update { s ->
                        when (result.error) {
                            ExpenseFieldError.FUTURE_DATE -> s.copy(error = R.string.future_date)
                            ExpenseFieldError.NEGATIVE_AMOUNT -> s.copy(moneyError = MoneyError.NEGATIVE)
                        }
                    }
                    is ExpenseResult.Failure -> ui.update { it.copy(error = when (result.reason) {
                        ExpenseFailure.NOT_FOUND -> R.string.missing
                        ExpenseFailure.UUID_CONFLICT -> R.string.conflict
                        ExpenseFailure.CYCLE_NOT_FOUND -> R.string.missing_position
                        ExpenseFailure.CATEGORY_NOT_FOUND -> R.string.missing_category
                        ExpenseFailure.SEASON_NOT_FOUND -> R.string.season_error_not_found
                    }) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ui.update { it.copy(error = R.string.season_error_unexpected) }
            } finally {
                ui.update { it.copy(writing = false) }
            }
        }
    }
}
