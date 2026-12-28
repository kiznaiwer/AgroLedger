package com.example.agroledger.feature.harvest

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.feature.operation.OperationOutcome
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import com.example.agroledger.feature.productioncycle.Read
import com.example.agroledger.feature.productioncycle.read
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.Serializable
import java.security.MessageDigest
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class HarvestMode { SEASON, CYCLE, EDIT }

private fun Harvest.version(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("$id|$cycleId|$weightGrams|$date|$createdAt|$updatedAt|".toByteArray())
    comment?.let {
        digest.update(1.toByte())
        digest.update(it.toByteArray())
    }
    return digest.digest().toHexString()
}

// Names, area and completion can change without redirecting the user's input.
data class HarvestTarget(val cycle: UUID, val crop: UUID, val variety: UUID?) : Serializable {
    constructor(c: ProductionCycle) : this(c.id, c.cropId, c.varietyId)
}

data class HarvestDraft(
    val mode: HarvestMode,
    val owner: UUID,
    val id: UUID,
    val season: UUID,
    val target: HarvestTarget?,
    val date: LocalDate,
    val mass: String = "",
    val unit: MassUnit = MassUnit.KILOGRAM,
    val comment: String = "",
    val baseVersion: String? = null,
    val changed: Boolean = false,
) : Serializable {
    val large get() = mass.length + comment.length > 32768
}

data class HarvestContext(
    val season: Season?,
    val positions: List<ProductionCycleDetails>,
    val existing: HarvestDetails?,
) {
    val version = existing?.harvest?.version()

    fun position(d: HarvestDraft) = positions.find {
        it.cycle.seasonId == d.season && HarvestTarget(it.cycle) == d.target
    }

    fun valid(d: HarvestDraft) = season?.id == d.season &&
        (d.mode != HarvestMode.EDIT || existing?.seasonId == d.season) &&
        (d.target == null || position(d) != null)
}

sealed interface HarvestAction {
    data class Save(val input: HarvestInput) : HarvestAction
    data class Delete(val row: HarvestDetails) : HarvestAction
}

// Identity distinguishes consecutive requests with identical content.
class HarvestPending(
    val draft: HarvestDraft,
    val action: HarvestAction,
    val accepted: HarvestConfirmations = HarvestConfirmations(),
    val request: HarvestResult<*>? = null,
)

data class HarvestFormState(
    val draft: HarvestDraft? = null,
    val context: Read<HarvestContext> = Read(),
    val pending: HarvestPending? = null,
    val writing: Boolean = false,
    val finished: Boolean = false,
    val outcome: OperationOutcome = OperationOutcome.Exit,
    val session: Any = Any(),
    val discard: Any? = null,
    val reload: Any? = null,
    val conflict: Boolean = false,
    val massSession: Any = Any(),
    val preview: Read<CycleHarvestSnapshot>? = null,
    val massError: MassError? = null,
    val dateError: Int? = null,
    val error: Int? = null,
) {
    private val confirmedOriginal = context.data?.let { data ->
        data.existing?.harvest?.takeIf {
            !conflict && draft?.mode == HarvestMode.EDIT && it.id == draft.id && data.version == draft.baseVersion
        }
    }

    internal val massInput = draft?.let { d ->
        val manual = ManualMass.parse(d.mass, d.unit)
        // Only the exact text of this saved revision may retain sub-kilogram precision.
        if (manual is MassInput.Invalid && manual.error == MassError.PRECISION &&
            confirmedOriginal != null && d.mass == d.unit.format(confirmedOriginal.weightGrams)) {
            MassInput.Valid(confirmedOriginal.weightGrams)
        } else manual
    }

    val previewGrams: java.math.BigInteger?
        get() {
            val d = draft ?: return null
            val data = context.data ?: return null
            if (conflict || finished || writing || !data.valid(d)) return null
            val target = d.target ?: return null
            val input = massInput as? MassInput.Valid ?: return null
            val snapshot = preview?.data?.takeIf { it.cycleId == target.cycle } ?: return null
            val list = snapshot.harvests
            if (list.items.any { it.seasonId != d.season || it.harvest.cycleId != target.cycle ||
                    it.cropId != target.crop || it.varietyId != target.variety }) return null
            val saved = list.items.singleOrNull { it.harvest.id == d.id }?.harvest
            val old = if (d.mode == HarvestMode.EDIT) {
                val original = confirmedOriginal ?: return null
                if (original.cycleId == target.cycle) {
                    if (saved != original) return null
                    original.weightGrams
                } else {
                    if (saved != null) return null
                    0L
                }
            } else {
                if (saved != null) return null
                0L
            }
            return list.totalGrams - old.toBigInteger() + input.grams.toBigInteger()
        }

    val idle get() = !writing && !finished && discard == null && reload == null
    val ready get() = idle && pending == null && !conflict && draft?.let { context.data?.valid(it) } == true
}

@HiltViewModel
class HarvestFormViewModel @Inject constructor(
    private val harvests: HarvestRepository,
    private val seasons: SeasonRepository,
    private val cycles: ProductionCycleRepository,
    private val clocks: Provider<Clock>,
    private val handle: SavedStateHandle,
) : ViewModel() {
    private val ui = MutableStateFlow(HarvestFormState())
    val state = ui.asStateFlow()
    private lateinit var mode: HarvestMode
    private lateinit var owner: UUID
    private val route get() = "$mode/$owner"
    private var reading: Job? = null

    fun start(mode: HarvestMode, owner: UUID) {
        if (::owner.isInitialized) return
        this.mode = mode
        this.owner = owner
        if (handle.get<String>("completedHarvest") == route) {
            ui.value = HarvestFormState(finished = true, outcome = handle["HarvestOutcome"] ?: OperationOutcome.Exit)
            return
        }
        if (handle.get<String>("harvestRoute") == route) {
            val restored = handle.get<HarvestDraft>("harvest")?.takeIf {
                it.mode == mode && it.owner == owner && when (mode) {
                    HarvestMode.EDIT -> it.id == owner && it.baseVersion != null
                    HarvestMode.CYCLE -> it.target?.cycle == owner
                    HarvestMode.SEASON -> it.season == owner
                }
            }
            ui.value = HarvestFormState(draft = restored)
        }
        observe()
    }

    private fun initial(data: HarvestContext): HarvestDraft? {
        val season = data.season?.id ?: return null
        if (mode == HarvestMode.EDIT) {
            val row = data.existing ?: return null
            val h = row.harvest
            return HarvestDraft(mode, owner, owner, season, HarvestTarget(h.cycleId, row.cropId, row.varietyId),
                h.date, MassUnit.TONNE.format(h.weightGrams), MassUnit.TONNE, comment = h.comment.orEmpty(), baseVersion = data.version)
        }
        val target = if (mode == HarvestMode.CYCLE) {
            val row = data.positions.find { it.cycle.id == owner } ?: return null
            HarvestTarget(row.cycle)
        } else null
        val id = handle.get<UUID>("harvestId")?.takeIf { handle.get<String>("harvestRoute") == route }
            ?: UUID.randomUUID()
        return HarvestDraft(mode, owner, id, season, target, LocalDate.now(clocks.get()))
    }

    private fun persist(d: HarvestDraft) {
        handle["harvestRoute"] = route
        handle["harvestId"] = d.id
        handle["harvest"] = when {
            !d.large -> d
            d.mode == HarvestMode.CYCLE -> d.copy(mass = "", comment = "")
            else -> null
        }
    }

    fun retry() = observe()

    private fun context(): Flow<HarvestContext> = flow {
        val existing = if (mode == HarvestMode.EDIT) harvests.observeDetailsById(owner) else flowOf(null)
        // Pin the original season even if the global selection or cycle changes later.
        val season = ui.value.draft?.season ?: when (mode) {
            HarvestMode.SEASON -> owner
            HarvestMode.CYCLE -> cycles.observeProductionCycleById(owner).first()?.seasonId
            HarvestMode.EDIT -> existing.first()?.seasonId
        }
        if (season == null) emit(HarvestContext(null, emptyList(), null))
        else emitAll(combine(seasons.observeSeasonById(season), cycles.observeDetails(season), existing, ::HarvestContext))
    }

    private fun observe(replace: Boolean = false) {
        if (!ui.value.idle || ui.value.pending != null) return
        reading?.cancel()
        reading = viewModelScope.launch {
            var reloadOnce = replace
            read { context() }.collect { result ->
                val data = result.data
                val s = ui.value
                if (s.finished) return@collect
                val fresh = if (data != null && (reloadOnce || s.draft == null)) initial(data) else null
                if (!result.loading) reloadOnce = false
                if (fresh != null) {
                    persist(fresh)
                    ui.value = HarvestFormState(fresh, result)
                } else {
                    val d = s.draft
                    val conflict = s.conflict || (mode == HarvestMode.EDIT && d != null && data != null &&
                        data.version != d.baseVersion)
                    val valid = d != null && data?.valid(d) == true
                    ui.value = s.copy(context = result, conflict = conflict,
                        pending = s.pending?.takeIf { valid && !conflict },
                        reload = s.reload?.takeIf { data?.existing != null })
                }
                watchPreview(force = fresh != null)
            }
        }
    }

    // A snapshot belongs to exactly one selected cycle. Invalidate synchronously,
    // including A -> B -> A, before the next collector gets a chance to run.
    private var observing: HarvestTarget? = null
    private var previewJob: Job? = null

    fun retryPreview() {
        val s = ui.value
        if (s.ready && s.preview?.failed == true) watchPreview(force = true)
    }

    private fun watchPreview(force: Boolean = false) {
        val s = ui.value
        val target = s.draft?.takeIf {
            !s.conflict && !s.finished && s.context.data?.valid(it) == true
        }?.target
        if (!force && target == observing) return
        previewJob?.cancel()
        observing = target
        ui.update { it.copy(preview = if (target == null) null else Read()) }
        if (target == null) return
        previewJob = viewModelScope.launch {
            read { harvests.observeCycleSnapshot(target.cycle) }.collect { result ->
                if (!isActive || observing != target) return@collect
                val snapshot = result.data
                ui.update { it.copy(preview = when {
                    result.loading -> Read()
                    snapshot?.cycleId != target.cycle -> Read(loading = false, failed = true)
                    else -> Read(snapshot, loading = false)
                }) }
            }
        }
    }

    fun requestReload() {
        val s = ui.value
        if (s.idle && s.conflict && s.context.data?.existing != null) ui.value = s.copy(reload = Any())
    }

    fun confirmReload(token: Any) {
        if (ui.value.reload !== token) return
        cancel(token)
        observe(replace = true)
    }

    private fun change(transform: (HarvestDraft) -> HarvestDraft) {
        val s = ui.value
        val d = s.draft ?: return
        if (!s.idle) return
        val value = transform(d)
        if (value == d) return
        val next = value.copy(changed = true)
        persist(next)
        ui.value = s.copy(draft = next, pending = null, error = null,
            session = if (d.target != next.target) Any() else s.session,
            massSession = if (d.unit != next.unit || d.target != next.target) Any() else s.massSession,
            preview = s.preview.takeIf { d.target == next.target },
            massError = s.massError.takeIf { d.mass == next.mass && d.unit == next.unit },
            dateError = s.dateError.takeIf { d.date == next.date })
        watchPreview()
    }

    fun mass(token: Any, unit: MassUnit, value: String) {
        val s = ui.value
        if (s.massSession === token && s.draft?.unit == unit && s.idle && s.pending == null) mass(value)
    }

    fun mass(value: String) = change { it.copy(mass = value) }
    fun date(value: LocalDate) = change { it.copy(date = value) }
    fun comment(value: String) = change { it.copy(comment = value) }

    fun cycle(id: UUID) = change { d ->
        val row = ui.value.context.data?.positions?.find { it.cycle.id == id && it.cycle.seasonId == d.season }
        if (mode == HarvestMode.CYCLE || row == null) d else d.copy(target = HarvestTarget(row.cycle))
    }

    fun unit(unit: MassUnit) {
        val s = ui.value
        val d = s.draft ?: return
        if (!s.idle || d.unit == unit) return
        if (d.mass.isEmpty()) return change { it.copy(unit = unit) }
        when (val parsed = s.massInput ?: return) {
            is MassInput.Valid -> change { it.copy(unit = unit, mass = unit.format(parsed.grams)) }
            is MassInput.Invalid -> ui.value = s.copy(massError = parsed.error, pending = null)
        }
    }

    fun cancel(token: Any) {
        val s = ui.value
        if (token === s.pending || token === s.discard || token === s.reload)
            ui.value = s.copy(pending = null, discard = null, reload = null)
    }

    fun leave() {
        val s = ui.value
        if (!::owner.isInitialized || s.writing || s.finished) return
        val dialog = s.pending ?: s.discard ?: s.reload
        when {
            dialog != null -> cancel(dialog)
            s.draft?.changed == true -> ui.value = s.copy(discard = Any())
            else -> finish()
        }
    }

    fun discard(token: Any) {
        if (token === ui.value.discard) finish()
    }

    private fun finish(outcome: OperationOutcome = OperationOutcome.Exit) {
        previewJob?.cancel()
        handle["HarvestOutcome"] = outcome
        handle["completedHarvest"] = route
        handle.remove<HarvestDraft>("harvest")
        ui.update { it.copy(finished = true, outcome = outcome, discard = null, pending = null) }
    }

    fun save() {
        val s = ui.value
        val d = s.draft ?: return
        if (!s.ready) return
        val mass = s.massInput
        val target = d.target
        if (mass !is MassInput.Valid || target == null) {
            ui.value = s.copy(massError = (mass as? MassInput.Invalid)?.error,
                error = R.string.choose_position.takeIf { target == null })
            return
        }
        val input = HarvestInput(d.id, target.cycle, mass.grams, d.date, d.comment)
        execute(HarvestPending(d, HarvestAction.Save(input)))
    }

    fun requestDelete() {
        val s = ui.value
        val row = s.context.data?.existing ?: return
        if (!s.ready || mode != HarvestMode.EDIT) return
        ui.value = s.copy(pending = HarvestPending(requireNotNull(s.draft), HarvestAction.Delete(row)))
    }

    fun confirm(pending: HarvestPending) {
        val s = ui.value
        if (!s.idle || s.pending !== pending || pending.draft != s.draft || s.conflict) return
        val accepted = pending.request?.let { pending.accepted.accept(it) } ?: pending.accepted
        execute(HarvestPending(pending.draft, pending.action, accepted))
    }

    private suspend fun checkCurrent(d: HarvestDraft, action: HarvestAction): Boolean {
        if (action is HarvestAction.Save) {
            val cycle = cycles.observeProductionCycleById(action.input.cycleId).first()
            if (cycle == null || cycle.seasonId != d.season || HarvestTarget(cycle) != d.target ||
                seasons.observeSeasonById(d.season).first() == null) {
                ui.update { it.copy(error = R.string.harvest_context_changed) }
                return false
            }
        }
        if (mode == HarvestMode.EDIT) {
            val current = harvests.observeById(owner).first()
            if (current?.version() != d.baseVersion || (action is HarvestAction.Delete && current != action.row.harvest)) {
                ui.update { it.copy(conflict = true) }
                return false
            }
        }
        return !ui.value.conflict && ui.value.context.data?.valid(d) == true
    }

    private fun execute(intent: HarvestPending) {
        ui.update { it.copy(writing = true, pending = null, error = null, massError = null, dateError = null) }
        viewModelScope.launch {
            try {
                if (!checkCurrent(intent.draft, intent.action)) return@launch
                val result = when (val a = intent.action) {
                    is HarvestAction.Delete -> harvests.delete(a.row.harvest.id, intent.accepted)
                    is HarvestAction.Save -> if (mode == HarvestMode.EDIT) harvests.update(a.input, intent.accepted)
                        else harvests.create(a.input, intent.accepted)
                }
                when (result) {
                    is HarvestResult.Success -> finish(when (val action = intent.action) {
                        is HarvestAction.Save -> OperationOutcome.Saved(intent.draft.season, action.input)
                        is HarvestAction.Delete -> OperationOutcome.Deleted
                    })
                    is HarvestResult.Invalid -> ui.update {
                        if (result.error == HarvestFieldError.NON_POSITIVE_WEIGHT) it.copy(massError = MassError.ZERO)
                        else it.copy(dateError = harvestError(result))
                    }
                    is HarvestResult.Failure -> ui.update { it.copy(error = harvestError(result)) }
                    is HarvestResult.SeasonRequired, is HarvestResult.ReopenRequired,
                    is HarvestResult.ZeroHarvestRequired -> ui.update {
                        if (it.conflict || it.context.data?.valid(intent.draft) != true) it
                        else it.copy(pending = HarvestPending(intent.draft, intent.action, intent.accepted, result))
                    }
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
