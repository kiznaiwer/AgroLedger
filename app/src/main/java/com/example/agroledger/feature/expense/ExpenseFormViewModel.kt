package com.example.agroledger.feature.expense

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.feature.operation.OperationOutcome
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.feature.productioncycle.Read
import com.example.agroledger.feature.productioncycle.read
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.Serializable
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import com.example.agroledger.domain.validation.*
import java.time.Clock
import javax.inject.Provider

enum class ExpenseMode { SEASON, CYCLE, EDIT }

// Only Expense fields identify the revision. The sole free-text field comes last,
// with a presence marker so null and an empty comment have distinct encodings.
private fun Expense.version(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val fields = "$id|$cycleId|$categoryId|${type.name}|$amountKopecks|$date|$createdAt|$updatedAt|"
    digest.update(fields.toByteArray())
    comment?.let {
        digest.update(1.toByte())
        digest.update(it.toByteArray())
    }
    return digest.digest().toHexString()
}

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
    val baseVersion: String? = null,
) : Serializable {
    val large get() = amount.length + comment.length > 32768
}

data class ExpenseChoices(
    val seasons: List<Season>,
    val categories: List<ExpenseCategory>,
    val existing: ExpenseDetails?,
    val origin: ProductionCycle?,
) {
    val version = existing?.expense?.version()
}

sealed interface ExpenseAction {
    data class Save(val input: ExpenseInput) : ExpenseAction
    data class Delete(val row: ExpenseDetails) : ExpenseAction
}

data class ExpensePending(
    val draft: ExpenseDraft,
    val action: ExpenseAction,
    val accepted: Set<SeasonConfirmation> = emptySet(),
    val missing: Set<SeasonConfirmation> = emptySet(),
    val identity: Any = Any(),
) {
    // Deletion targets the record shown in its own dialog, independently of edits.
    fun matches(current: Expense?): Boolean = when (action) {
        is ExpenseAction.Delete -> current == action.row.expense
        is ExpenseAction.Save -> draft.mode != ExpenseMode.EDIT ||
            (current != null && current.version() == draft.baseVersion)
    }
}

data class ExpenseFormState(
    val draft: ExpenseDraft? = null,
    val choices: Read<ExpenseChoices> = Read(),
    val positions: Read<List<ProductionCycleDetails>> = Read(),
    val pending: ExpensePending? = null,
    val writing: Boolean = false,
    val finished: Boolean = false,
    val outcome: OperationOutcome = OperationOutcome.Exit,
    val session: Any = Any(),
    val discard: Boolean = false,
    val prompt: Any? = null,
    val conflict: Boolean = false,
    val reloadRequested: Boolean = false,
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
            ui.value = ExpenseFormState(finished = true, outcome = handle["ExpenseOutcome"] ?: OperationOutcome.Exit)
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

    fun requestReload() {
        val s = ui.value
        if (!busy() && s.conflict && !s.discard && s.pending == null && s.choices.data?.existing != null) {
            ui.value = s.copy(reloadRequested = true, prompt = Any())
        }
    }

    fun confirmReload() {
        if (busy() || !ui.value.reloadRequested) return
        ui.update { it.copy(reloadRequested = false, pending = null, prompt = null) }
        observe(reloadDraft = true)
    }

    fun retry() = observe(reloadDraft = false)

    private fun observe(reloadDraft: Boolean) {
        if (ui.value.writing || ui.value.finished) return
        reading?.cancel()
        reading = viewModelScope.launch {
            var replace = reloadDraft
            read {
                val original = if (mode == ExpenseMode.EDIT) expenses.observeDetailsById(owner) else flowOf(null)
                val origin = if (mode == ExpenseMode.CYCLE) cycles.observeProductionCycleById(owner) else flowOf(null)
                combine(seasons.observeSeasons(), categories.observeCategories(), original, origin, ::ExpenseChoices)
            }.collect { result ->
                val data = result.data
                val s = ui.value
                val initial = if (data != null && (replace || s.draft == null) && !s.finished) initialDraft(data) else null
                if (initial != null) {
                    store(initial, initialize = true)
                    editor.restore("$route/${initial.id}", true)
                    loadPositions(initial.season)
                }
                // A failed or missing read must never authorize a later, silent reload.
                if (!result.loading) replace = false
                ui.update { current ->
                    val draft = current.draft
                    val stale = draft?.mode == ExpenseMode.EDIT && data?.existing != null &&
                        data.version != draft.baseVersion
                    val pending = current.pending?.takeIf { data != null && it.matches(data.existing?.expense) }
                    current.copy(choices = result, conflict = current.conflict || stale, pending = pending,
                        reloadRequested = current.reloadRequested && data?.existing != null,
                        prompt = current.prompt.takeIf { current.discard || data?.existing != null })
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
                e.type, Byn.format(e.amountKopecks), e.comment.orEmpty(), baseVersion = data.version)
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

    private fun store(d: ExpenseDraft, initialize: Boolean = false) {
        handle["expenseRoute"] = route
        handle["expenseId"] = d.id
        handle["expense"] = d.takeUnless { it.large }
        ui.update { it.copy(draft = d, error = null, moneyError = null, pending = null,
            session = if (initialize || d.season != it.draft?.season || d.cycle != it.draft?.cycle) Any() else it.session,
            conflict = !initialize && it.conflict) }
    }

    private fun busy() = ui.value.writing || ui.value.finished || editor.state.value.draft != null

    private fun change(transform: (ExpenseDraft) -> ExpenseDraft) {
        if (busy() || ui.value.discard || ui.value.reloadRequested) return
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
        if (busy() || ui.value.draft == null || ui.value.discard || ui.value.reloadRequested) return
        cancel()
        editor.open()
    }

    fun cancel() { if (!busy()) ui.update { it.copy(pending = null, discard = false, reloadRequested = false, prompt = null) } }

    fun leave(force: Boolean = false) {
        val s = ui.value
        if (!::owner.isInitialized || busy()) return
        when {
            s.pending != null || s.reloadRequested -> cancel()
            s.discard && !force -> cancel()
            s.draft?.changed == true && !s.discard -> ui.value = s.copy(discard = true, prompt = Any())
            else -> finish()
        }
    }

    private fun finish(outcome: OperationOutcome = OperationOutcome.Exit) {
        handle["ExpenseOutcome"] = outcome
        handle["completedExpense"] = route
        handle.remove<ExpenseDraft>("expense")
        ui.update { it.copy(finished = true, outcome = outcome, discard = false, pending = null) }
    }

    fun save() {
        val s = ui.value
        val d = s.draft ?: return
        val choices = s.choices.data ?: return
        if (busy() || s.discard || s.pending != null || s.conflict || s.reloadRequested) return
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
        execute(ExpensePending(d, ExpenseAction.Save(input)))
    }

    fun requestDelete() {
        val s = ui.value
        val row = s.choices.data?.existing ?: return
        val d = s.draft ?: return
        if (busy() || s.discard || s.pending != null || s.reloadRequested || mode != ExpenseMode.EDIT) return
        ui.value = s.copy(pending = ExpensePending(d, ExpenseAction.Delete(row)), error = null)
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
                if (intent.action is ExpenseAction.Save) {
                    val d = intent.draft
                    val target = cycles.observeProductionCycleById(intent.action.input.cycleId).first()
                    val origin = if (mode == ExpenseMode.CYCLE) cycles.observeProductionCycleById(owner).first() else target
                    if (target?.seasonId != d.season || origin?.seasonId != d.season ||
                        seasons.observeSeasonById(d.season).first() == null) {
                        ui.update { it.copy(error = R.string.missing_position) }
                        return@launch
                    }
                    if (ui.value.conflict) return@launch
                }
                // A user may leave either dialog open while the record changes.
                if (mode == ExpenseMode.EDIT && !intent.matches(expenses.observeById(owner).first())) {
                    ui.update { it.copy(conflict = true) }
                    return@launch
                }
                val result = when (val action = intent.action) {
                    is ExpenseAction.Delete -> expenses.delete(action.row.expense.id, intent.accepted)
                    is ExpenseAction.Save -> if (mode == ExpenseMode.EDIT) expenses.update(action.input, intent.accepted)
                        else expenses.create(action.input, intent.accepted)
                }
                when (result) {
                    is ExpenseResult.Success -> finish(when (val action = intent.action) {
                        is ExpenseAction.Save -> OperationOutcome.Saved(intent.draft.season, action.input)
                        is ExpenseAction.Delete -> OperationOutcome.Deleted
                    })
                    is ExpenseResult.ConfirmationRequired -> ui.update { s ->
                        if (!intent.matches(s.choices.data?.existing?.expense))
                            s.copy(conflict = true)
                        else s.copy(pending = intent.copy(missing = result.missing, identity = Any()))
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
