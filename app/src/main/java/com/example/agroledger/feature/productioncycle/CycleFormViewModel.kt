package com.example.agroledger.feature.productioncycle

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.Serializable
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import com.example.agroledger.feature.crop.NameDraft
import com.example.agroledger.feature.crop.NameEditor
import kotlinx.coroutines.Job

enum class Mode { CREATE, EDIT }

data class Draft(
    val mode: Mode,
    val id: UUID,
    val season: UUID,
    val crop: UUID? = null,
    val variety: UUID? = null,
    val area: String = "",
    val unit: AreaUnit = AreaUnit.ARE,
    val changed: Boolean = false,
) : Serializable

data class Pending(
    val snapshot: Draft,
    val accepted: Set<SeasonConfirmation>,
    val missing: Set<SeasonConfirmation>,
)

data class Choices(
    val seasons: List<Season>,
    val crops: List<Crop>,
    val existing: ProductionCycle?,
)

data class HarvestLinks(val completed: Boolean, val hasHarvests: Boolean)

// Ephemeral one-use identity. A failed lookup can only be retried, never accepted.
class DuplicateOffer(val draft: Draft, val target: UUID?, val confirming: Boolean = false)

data class FormState(
    val draft: Draft? = null,
    val choices: Read<Choices> = Read(),
    val varieties: Read<List<Variety>> = Read(),
    val hasExpenses: Read<Boolean> = Read(),
    val harvest: Read<HarvestLinks?> = Read(),
    val writing: Boolean = false,
    val pending: Pending? = null,
    val error: Int? = null,
    val areaError: AreaError? = null,
    val areaSession: Any = Any(),
    val discardToken: Any? = null,
    val duplicate: DuplicateOffer? = null,
    val opening: UUID? = null,
    val finished: Boolean = false,
) {
    val discard get() = discardToken != null
    val prompting get() = discard || pending != null || duplicate?.confirming == true
    val completed get() = choices.data?.existing?.harvestCompletedOn != null || harvest.data?.completed == true
    val locked get() = draft?.mode == Mode.EDIT && (
        choices.data?.existing == null || completed || hasExpenses.data != false || harvest.data?.hasHarvests != false
    )
    val restoreRequired: Boolean get() {
        val row = choices.data?.existing ?: return false
        val d = draft ?: return false
        return locked && (row.seasonId != d.season || row.cropId != d.crop || row.varietyId != d.variety)
    }
}

@HiltViewModel
class CycleFormViewModel @Inject constructor(
    private val cycles: ProductionCycleRepository,
    private val seasons: SeasonRepository,
    private val crops: CropRepository,
    private val varieties: VarietyRepository,
    private val expenses: ExpenseRepository,
    private val harvests: HarvestRepository,
    private val handle: SavedStateHandle,
) : ViewModel() {
    private val ui = MutableStateFlow(FormState())
    val state = ui.asStateFlow()
    private var reading: Job? = null
    private var readingOperations: Job? = null
    private var readingVarieties: Job? = null
    private lateinit var mode: Mode
    private lateinit var key: UUID
    val editor = NameEditor(handle, crops, varieties, viewModelScope) {
        if (it.parent == null) crop(it.id)
        else if (it.parent == ui.value.draft?.crop) variety(it.id)
    }

    fun start(mode: Mode, key: UUID) {
        if (reading != null) return
        this.mode = mode
        this.key = key
        if (handle.get<String>("completedCycleRoute") == "$mode/$key") {
            ui.value = FormState(finished = true)
            return
        }
        val restored = handle.get<Draft>("cycle")?.takeIf {
            it.mode == mode && (if (mode == Mode.CREATE) it.season else it.id) == key
        }
        val draft = restored ?: if (mode == Mode.CREATE) Draft(mode, UUID.randomUUID(), key) else null
        if (draft != null) store(draft)
        editor.restore("$mode/$key") { !it.editing && (it.parent == null || it.parent == draft?.crop) }
        retry()
    }

    fun retry() {
        if (ui.value.writing || ui.value.finished) return
        if (mode == Mode.EDIT) {
            readingOperations?.cancel()
            ui.update { it.copy(hasExpenses = Read(), harvest = Read(), pending = null) }
            readingOperations = viewModelScope.launch {
                val costs = read { expenses.observeByCycle(key).map { it.items.isNotEmpty() } }
                // A late first harvest clears completion and adds a row in one transaction.
                val links = read {
                    harvests.observeCycleSnapshot(key).map { snapshot ->
                        snapshot?.let { HarvestLinks(it.harvestCompletedOn != null, it.harvests.items.isNotEmpty()) }
                    }
                }
                costs.combine(links) { cost, harvest -> cost to harvest }.collect { (cost, harvest) ->
                    ui.update { it.copy(hasExpenses = cost, harvest = harvest).checkPending() }
                }
            }
        }
        reading?.cancel()
        reading = viewModelScope.launch {
            read {
                val record = if (mode == Mode.EDIT) cycles.observeProductionCycleById(key) else flowOf(null)
                combine(seasons.observeSeasons(), crops.observeCrops(), record, ::Choices)
            }.collect { result ->
                ui.update { it.copy(choices = result).checkPending() }
                val existing = result.data?.existing
                if (existing != null && ui.value.draft == null) {
                    store(Draft(mode, key, existing.seasonId, existing.cropId, existing.varietyId,
                        AreaUnit.HECTARE.format(existing.areaSquareMeters), AreaUnit.HECTARE))
                    loadVarieties(existing.cropId)
                }
            }
        }
        ui.value.draft?.crop?.let { if (readingVarieties == null || ui.value.varieties.failed) loadVarieties(it) }
    }

    private fun FormState.checkPending(): FormState {
        if (pending == null && duplicate == null) return this
        return if (choices.data == null || (mode == Mode.EDIT && choices.data.existing == null) || restoreRequired) {
            copy(pending = null, duplicate = null)
        } else this
    }

    private fun loadVarieties(id: UUID) {
        readingVarieties?.cancel()
        ui.update { it.copy(varieties = Read()) }
        readingVarieties = viewModelScope.launch {
            read { varieties.observeVarieties(id) }.collect { result ->
                if (ui.value.draft?.crop == id) ui.update { it.copy(varieties = result) }
            }
        }
    }

    private fun store(d: Draft) {
        handle["cycle"] = d.takeIf { it.area.length <= 32768 }
        // Publish the new unit and input identity together, even for A -> B -> A in one frame.
        ui.update { state ->
            val sameUnit = state.draft?.id == d.id && state.draft.unit == d.unit
            state.copy(draft = d, error = null, areaError = null, pending = null, duplicate = null,
                areaSession = if (sameUnit) state.areaSession else Any())
        }
    }

    private fun busy() = ui.value.writing || ui.value.finished || editor.state.value.draft != null

    private fun change(link: Boolean, transform: (Draft) -> Draft) {
        if (busy() || ui.value.discard || ui.value.duplicate?.confirming == true || (link && ui.value.locked)) return
        val old = ui.value.draft ?: return
        val next = transform(old)
        if (old == next) return
        store(next.copy(changed = true))
        if (old.crop != next.crop) next.crop?.let(::loadVarieties)
    }

    fun restoreLinks() {
        val s = ui.value
        val row = s.choices.data?.existing ?: return
        if (!s.restoreRequired) return
        change(false) { it.copy(season = row.seasonId, crop = row.cropId, variety = row.varietyId) }
    }

    fun season(id: UUID) = change(true) { if (it.mode == Mode.EDIT) it.copy(season = id) else it }
    fun crop(id: UUID) = change(true) { if (it.crop == id) it else it.copy(crop = id, variety = null) }
    fun variety(id: UUID?) = change(true) { it.copy(variety = id) }
    fun area(value: String) = change(false) { it.copy(area = value) }
    fun unit(unit: AreaUnit) = change(false) { d ->
        if (d.area.isEmpty()) d.copy(unit = unit)
        else when (val input = d.unit.parse(d.area)) {
            is AreaInput.Valid -> d.copy(area = unit.format(input.squareMeters), unit = unit)
            is AreaInput.Invalid -> {
                ui.update { it.copy(areaError = input.error) }
                d
            }
        }
    }

    fun addName(parent: UUID?) {
        val s = ui.value
        if (!busy() && !s.locked && !s.prompting && (parent == null || parent == s.draft?.crop)) {
            editor.open(NameDraft(parent))
        }
    }

    fun cancelConfirmation() { ui.update { it.copy(pending = null) } }
    fun keep() { ui.update { it.copy(discardToken = null) } }

    fun leave(force: Boolean = false) {
        if (busy() || ui.value.pending != null || ui.value.duplicate?.confirming == true || (!force && ui.value.discard)) return
        if (!force && ui.value.draft?.changed == true) ui.update { it.copy(discardToken = Any(), pending = null) }
        else {
            handle.remove<Draft>("cycle")
            ui.update { it.copy(finished = true, pending = null, discardToken = null, duplicate = null) }
        }
    }

    private suspend fun resolve(d: Draft, expected: UUID? = null) {
        val target = try {
            cycles.observeProductionCycles(d.season).first().singleOrNull {
                it.id != d.id && it.seasonId == d.season && it.cropId == d.crop && it.varietyId == d.variety
            }?.id
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val s = ui.value
        if (s.draft != d || s.finished || s.restoreRequired || s.choices.data == null ||
            (mode == Mode.EDIT && s.choices.data.existing == null) ||
            s.choices.data.seasons.none { it.id == d.season }) {
            ui.update { it.copy(error = R.string.culture_check_failed, duplicate = null) }
        } else if (expected != null && target == expected) {
            handle["completedCycleRoute"] = "$mode/$key"
            handle.remove<Draft>("cycle")
            ui.update { it.copy(opening = target, finished = true, duplicate = null) }
        } else {
            // A replacement row with identical links needs a new lookup and explicit consent.
            ui.update { it.copy(duplicate = DuplicateOffer(d, target.takeIf { expected == null })) }
        }
    }

    fun duplicateAction(offer: DuplicateOffer, cancel: Boolean = false) {
        val s = ui.value
        if (busy() || s.discard || s.duplicate !== offer || s.draft != offer.draft || s.restoreRequired) return
        if (cancel || (!offer.confirming && offer.target != null)) {
            ui.value = s.copy(duplicate = DuplicateOffer(offer.draft, offer.target, confirming = !cancel))
            return
        }
        ui.value = s.copy(duplicate = null, writing = true)
        viewModelScope.launch {
            try {
                resolve(offer.draft, offer.target)
            } finally {
                ui.update { it.copy(writing = false) }
            }
        }
    }

    fun save(confirm: Boolean = false) {
        val s = ui.value
        val d = s.draft ?: return
        if (busy() || s.discard || s.duplicate != null || s.choices.data == null || s.restoreRequired) return
        if (mode == Mode.EDIT && s.choices.data.existing == null) return
        val pending = s.pending
        if (confirm != (pending != null) || (pending != null && pending.snapshot != d)) return
        val accepted = if (pending == null) emptySet() else pending.accepted
            .filterNot { old -> pending.missing.any { it.seasonId == old.seasonId } }.toSet() + pending.missing
        val area = d.unit.parse(d.area)
        if (area is AreaInput.Invalid) {
            ui.update { it.copy(areaError = area.error) }
            return
        }
        val crop = d.crop
        if (crop == null) {
            ui.update { it.copy(error = R.string.choose_crop) }
            return
        }
        val meters = (area as AreaInput.Valid).squareMeters
        ui.value = s.copy(writing = true, error = null, pending = null)
        viewModelScope.launch {
            try {
                val result = if (d.mode == Mode.CREATE) {
                    cycles.create(d.id, d.season, crop, d.variety, meters, accepted)
                } else cycles.update(d.id, d.season, crop, d.variety, meters, accepted)
                when (result) {
                    is ProductionResult.Success -> {
                        // Keep the result in this entry until the back stack actually drops it.
                        handle["completedCycleRoute"] = "$mode/$key"
                        handle.remove<Draft>("cycle")
                        ui.update { it.copy(finished = true) }
                    }
                    is ProductionResult.ConfirmationRequired ->
                        ui.update { it.copy(pending = Pending(d, accepted, result.missing)).checkPending() }
                    is ProductionResult.Failure -> {
                        if (result.reason == ProductionFailure.DUPLICATE_CYCLE) resolve(d)
                        else ui.update { it.copy(error = result.message()) }
                    }
                    else -> ui.update { it.copy(error = result.message()) }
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
