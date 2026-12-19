package com.example.agroledger.feature.analytics

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.feature.productioncycle.Read
import com.example.agroledger.feature.productioncycle.read
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.Serializable
import java.math.BigInteger
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

internal enum class ReportMode { Finance, Production }

internal data class Conditions(
    val season: UUID? = null,
    val all: Boolean = false,
    val crop: UUID? = null,
    val variety: UUID? = null,
    val ungraded: Boolean = false,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
) : Serializable {
    val hasScope get() = all || season != null
    val inverted get() = from != null && to != null && from > to

    fun withCrop(id: UUID?) = if (id == crop) this else copy(crop = id, variety = null, ungraded = false)

    fun accepts(cycle: ProductionCycle) = (all || cycle.seasonId == season) &&
        (crop == null || crop == cycle.cropId) && (!ungraded || cycle.varietyId == null) &&
        (variety == null || variety == cycle.varietyId)

    fun includes(date: LocalDate) = (from == null || date >= from) && (to == null || date <= to)
}

internal data class Catalog(
    val seasons: List<Season>, val crops: List<Crop>, val varieties: List<Variety>,
) {
    fun contains(c: Conditions) = (c.all && c.season == null || !c.all && seasons.any { it.id == c.season }) &&
        (c.crop == null || crops.any { it.id == c.crop }) &&
        (c.variety == null || !c.ungraded && varieties.any { it.cropId == c.crop && it.id == c.variety })
}

internal data class SeasonRows(
    val id: UUID,
    val positions: List<ProductionCycleDetails>,
    val costs: ExpenseList? = null,
    val harvests: HarvestList? = null,
)

internal data class Report(
    val positions: Int,
    val area: BigInteger,
    val totals: ExpenseTotals?,
    val grams: BigInteger?,
    val empty: Boolean,
    val noMatches: Boolean,
)

// One mode at a time. Never pick an arbitrary winner when two season queries
// temporarily claim the same operation. The next Room emission can resolve it.
internal fun aggregate(c: Conditions, mode: ReportMode, rows: List<SeasonRows>): Report? {
    val positions = mutableMapOf<UUID, ProductionCycle>()
    val selected = mutableSetOf<UUID>()
    val seen = mutableSetOf<UUID>()
    val costs = mutableListOf<Expense>()
    val harvests = mutableListOf<HarvestDetails>()
    for (row in rows) {
        for ((cycle) in row.positions) {
            if (cycle.seasonId != row.id || positions.put(cycle.id, cycle) != null) return null
            if (c.accepts(cycle)) selected += cycle.id
        }
        fun consistent(id: UUID, season: UUID, cycle: UUID) =
            seen.add(id) && season == row.id && positions[cycle]?.seasonId == season
        when (mode) {
            ReportMode.Finance -> for (item in row.costs?.items ?: return null) {
                val e = item.expense
                if (!consistent(e.id, item.seasonId, e.cycleId)) return null
                if (e.cycleId in selected && c.includes(e.date)) costs += e
            }
            ReportMode.Production -> for (item in row.harvests?.items ?: return null) {
                val h = item.harvest
                if (!consistent(h.id, item.seasonId, h.cycleId)) return null
                if (h.cycleId in selected && c.includes(h.date)) harvests += item
            }
        }
    }
    return Report(
        selected.size, selected.sumOf { BigInteger.valueOf(positions.getValue(it).areaSquareMeters) },
        if (mode == ReportMode.Finance) ExpenseTotals.calculate(costs) else null,
        if (mode == ReportMode.Production) HarvestList(harvests).totalGrams else null,
        empty = seen.isEmpty(), noMatches = seen.isNotEmpty() && costs.isEmpty() && harvests.isEmpty(),
    )
}

internal data class ReportState(
    val mode: ReportMode,
    val applied: Conditions,
    val catalog: Read<Catalog> = Read(),
    val result: Read<Report> = Read(),
    val conflict: Boolean = false,
    val generation: Any = Any(),
) {
    val missing get() = applied.hasScope && catalog.data?.contains(applied) == false
}

internal class Draft(val value: Conditions, val varieties: Read<List<Variety>>)

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
internal class AnalyticsViewModel @Inject constructor(
    private val seasons: SeasonRepository,
    private val store: SelectedSeasonStore,
    private val crops: CropRepository,
    private val varieties: VarietyRepository,
    private val cycles: ProductionCycleRepository,
    private val expenses: ExpenseRepository,
    private val harvests: HarvestRepository,
    private val handle: SavedStateHandle,
) : ViewModel() {
    private val current = MutableStateFlow(ReportState(
        handle["mode"] ?: ReportMode.Finance, handle["conditions"] ?: Conditions(),
    ))
    val state = current.asStateFlow()
    private val editing = MutableStateFlow<Draft?>(null)
    val draft = editing.asStateFlow()
    private var reader: Job? = null
    private var choices: Job? = null
    private var owner: Any? = null

    fun enter(token: Any) {
        owner = token
        cancel()
        load()
    }

    fun leave(token: Any) {
        if (owner !== token) return
        owner = null
        cancel()
        reader?.cancel()
    }

    private fun varietiesFor(crop: UUID?): Flow<Read<List<Variety>>> =
        if (crop == null) flowOf(Read(emptyList(), loading = false))
        else read { varieties.observeVarieties(crop).map { list -> list.filter { it.cropId == crop } } }

    fun edit(c: Conditions, retry: Boolean = false) {
        val old = editing.value
        if (!retry && old != null && c.crop == old.value.crop) {
            editing.value = Draft(c, old.varieties)
            return
        }
        choices?.cancel()
        editing.value = Draft(c, Read())
        choices = viewModelScope.launch {
            varietiesFor(c.crop).collect { names ->
                editing.value?.let { editing.value = Draft(it.value, names) }
            }
        }
    }

    fun cancel() {
        choices?.cancel()
        editing.value = null
    }

    fun apply(d: Draft): Boolean {
        val c = d.value
        val names = d.varieties.data ?: return false
        if (editing.value !== d || c.inverted ||
            state.value.catalog.data?.copy(varieties = names)?.contains(c) != true) return false
        cancel()
        handle["conditions"] = c
        load(state.value.mode, c)
        return true
    }

    fun load(mode: ReportMode = state.value.mode, filter: Conditions = state.value.applied) {
        reader?.cancel()
        handle["mode"] = mode
        current.value = ReportState(mode, filter)
        reader = viewModelScope.launch {
            // A stored empty choice means R07 has already been resolved.
            val c = handle.get<Conditions>("conditions") ?: run {
                val first = read { combine(seasons.observeSeasons(), store.selectedSeasonId, ::Pair) }
                    .first { !it.loading }
                if (first.failed) {
                    current.value = current.value.copy(catalog = Read(loading = false, failed = true))
                    return@launch
                }
                val (list, id) = requireNotNull(first.data)
                Conditions(season = list.find { it.id == id }?.id).also { handle["conditions"] = it }
            }
            val base = ReportState(mode, c)
            combine(read(seasons::observeSeasons), read(crops::observeCrops), varietiesFor(c.crop)) { s, names, v ->
                val failed = s.failed || names.failed || v.failed
                val catalog = if (s.data != null && names.data != null && v.data != null)
                    Catalog(s.data, names.data, v.data) else null
                base.copy(catalog = Read(catalog, !failed && catalog == null, failed))
            }.flatMapLatest { screen ->
                val catalog = screen.catalog.data
                if (catalog == null || !c.hasScope || screen.missing) flowOf(screen)
                else {
                    val ids = catalog.seasons.map { it.id }.distinct().filter { c.all || it == c.season }
                    observe(ids, mode).map { data ->
                        val result = data.data?.let { aggregate(c, mode, it) }
                        screen.copy(result = Read(result, data.loading, data.failed),
                            conflict = data.data != null && result == null)
                    }
                }
            }.buffer(0).collect { current.value = it }
        }
    }

    private fun observe(ids: List<UUID>, mode: ReportMode): Flow<Read<List<SeasonRows>>> = read {
        if (ids.isEmpty()) flowOf(emptyList())
        else combine(ids.map { id ->
            val positions = cycles.observeDetails(id)
            when (mode) {
                ReportMode.Finance -> combine(positions, expenses.observeBySeason(id)) { p, e ->
                    SeasonRows(id, p, costs = e)
                }
                ReportMode.Production -> combine(positions, harvests.observeBySeason(id)) { p, h ->
                    SeasonRows(id, p, harvests = h)
                }
            }
        }) { it.toList() }
    }
}
