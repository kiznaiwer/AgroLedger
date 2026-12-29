package com.example.agroledger.feature.sale

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@HiltViewModel
class SaleFormViewModel @Inject constructor(
    private val sales: SaleRepository,
    private val seasons: SeasonRepository,
    private val cycles: ProductionCycleRepository,
    private val clocks: Provider<Clock>,
    private val handle: SavedStateHandle,
) : ViewModel() {
    private val ui = MutableStateFlow(SaleFormState())
    val state = ui.asStateFlow()
    private val now get() = ui.value
    private lateinit var route: SaleRoute
    private lateinit var id: UUID
    private var attempt: CreateAttempt? = null
    private var contextJob: Job? = null
    private var positionsJob: Job? = null
    private var stockJob: Job? = null
    private var contextRequest = Any()
    private var positionsRequest = Any()
    private var stockRequest = Any()
    private var anchor: SaleQuote? = null
    private var serverGrams: Long? = null

    fun start(mode: SaleMode, owner: UUID) {
        if (::route.isInitialized) return
        route = SaleRoute(mode, owner)
        val saved = handle.get<SaleSnapshot>("sale")?.takeIf { it.route == route }
        id = if (mode == SaleMode.EDIT) owner else saved?.id ?: UUID.randomUUID()
        attempt = saved?.attempt
        anchor = saved?.baseline?.restore(saved.draft)
        ui.value = SaleFormState(draft = saved?.draft, outcome = saved?.outcome, conflict = saved?.conflict == true)
        if (now.outcome == null) observe()
    }

    private fun persist() {
        val d = now.draft
        val safe = if (d?.large == true) d.copy(mass = "", price = "", comment = "", omitted = true) else d
        val previous = anchor
        val baseline = if (safe?.all == true && safe.target != null && previous != null &&
            safe.target.cycle == previous.cycleId) {
            QuoteBaseline(safe.id, safe.target, previous.weightGrams, previous.priceKopecksPerKg)
        } else null
        handle["sale"] = SaleSnapshot(route, id, safe, attempt, now.outcome, now.conflict, baseline)
    }

    private fun publish(next: SaleFormState) {
        val preview = next.calculate(clocks.get(), serverGrams)
        var change: QuoteChange? = null
        val quote = preview?.quote
        if (next.draft?.all == true && quote != null) {
            val previous = anchor
            if (previous == null || previous.weightGrams == quote.weightGrams) {
                anchor = quote
            } else {
                change = next.comparison?.takeIf { it.previous == previous && it.current == quote }
                    ?: QuoteChange(previous, quote)
            }
        }
        val s = next.copy(preview = preview, comparison = change)
        val prompt = when (val p = s.prompt) {
            is SalePrompt.Season -> p.takeIf { expected(s, p.consent.input == null) == p.consent }
            is SalePrompt.Delete -> p.takeIf { !s.conflict && s.original == p.saved }
            else -> p
        }
        ui.value = s.copy(prompt = prompt)
        persist()
    }

    private fun stopPositions() {
        positionsRequest = Any()
        positionsJob?.cancel()
        positionsJob = null
        stopStock()
    }

    private fun stopStock() {
        stockRequest = Any()
        stockJob?.cancel()
        serverGrams = null
    }

    fun retry(shown: SaleFormState) {
        if (shown === now && now.idle && now.prompt == null) observe()
    }

    private fun observe(replace: Boolean = false) {
        val request = Any()
        contextRequest = request
        contextJob?.cancel()
        stopPositions()
        publish(now.copy(load = SaleLoad.LOADING, original = null, positions = emptyList(), stock = null, prompt = null,
            session = Any(), massSession = Any(), comparison = null))
        contextJob = viewModelScope.launch {
            try {
                val pending = attempt
                if (pending != null) {
                    val found = sales.observeById(id).first()
                    if (!isActive || contextRequest !== request) return@launch
                    if (found != null) {
                        if (pending.id == id && pending.matches(found)) finish(SaleOutcome.Completed(
                            SaleOperation.CREATED, id, pending.source, found.source.seasonName, found.base()))
                        else publish(now.copy(load = SaleLoad.UUID_CONFLICT,
                            problem = SaleProblem.Failure(SaleFailure.UUID_CONFLICT)))
                        return@launch
                    }
                    attempt = null
                }
                if (now.draft == null && route.mode != SaleMode.EDIT) {
                    val target = if (route.mode == SaleMode.CYCLE) {
                        val cycle = cycles.observeProductionCycleById(route.owner).first()
                        if (!isActive || contextRequest !== request) return@launch
                        if (cycle?.id != route.owner) {
                            publish(now.copy(load = SaleLoad.MISSING))
                            return@launch
                        }
                        SaleSource(cycle)
                    } else null
                    publish(now.copy(draft = SaleDraft(id, target?.season ?: route.owner, target, LocalDate.now(clocks.get()))))
                }
                val record = if (route.mode == SaleMode.EDIT) sales.observeById(id) else flowOf(null)
                var reload = replace
                combine(seasons.observeSeasons(), record) { list, row -> list to row }
                    .collect { (list, row) ->
                        if (!isActive || contextRequest !== request) return@collect
                        context(list, row, reload)
                        reload = false
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive && contextRequest === request) readFailed()
            }
        }
    }

    private fun context(list: List<Season>, row: SaleRecord?, reload: Boolean) {
        val s = now
        val edit = route.mode == SaleMode.EDIT
        if (edit && (row == null || row.entry.sale.id != id || row.entry.sale.cycleId != row.source.cycle.id)) {
            stopPositions()
            publish(s.copy(load = SaleLoad.MISSING, seasons = list, stock = null, conflict = s.draft != null,
                positions = emptyList(), prompt = null, session = Any(), massSession = Any()))
            return
        }
        if (row != null && (s.draft == null || reload)) {
            val sale = row.entry.sale
            val base = row.base()
            val draft = SaleDraft(id, base.source.season, base.source, sale.date, base, MassUnit.TONNE,
                MassUnit.TONNE.format(sale.weightGrams), price = Byn.format(sale.priceKopecksPerKg),
                comment = sale.comment.orEmpty())
            anchor = null
            watchPositions(SaleFormState(draft, row, list))
            return
        }
        val d = requireNotNull(s.draft)
        if (edit && (s.conflict || row?.base() != d.base)) {
            stopPositions()
            publish(s.copy(load = SaleLoad.READY, conflict = true, seasons = list, stock = null,
                positions = emptyList(), prompt = null, session = Any(), massSession = Any()))
            return
        }
        val affected = setOfNotNull(d.season, d.base?.source?.season)
        val changed = s.seasons.filter { it.id in affected } != list.filter { it.id in affected } || s.original != row
        val next = s.copy(seasons = list, original = row, prompt = s.prompt.takeUnless { changed })
        if (positionsJob == null || changed) watchPositions(next)
        else publish(next)
    }

    private fun readFailed() {
        stopPositions()
        publish(now.copy(load = SaleLoad.READ_ERROR, positions = emptyList(), stock = null, prompt = null,
            session = Any(), massSession = Any()))
    }

    private fun watchPositions(next: SaleFormState) {
        stopPositions()
        val key = positionsRequest
        val season = requireNotNull(next.draft).season
        publish(next.copy(positions = emptyList(), stock = null, load = SaleLoad.LOADING,
            session = Any(), massSession = Any(), prompt = null, comparison = null))
        positionsJob = viewModelScope.launch {
            try {
                cycles.observeDetails(season).distinctUntilChanged().collect { rows ->
                    if (!isActive || positionsRequest !== key || now.draft?.season != season) return@collect
                    require(rows.all { it.cycle.seasonId == season } && rows.distinctBy { it.cycle.id }.size == rows.size)
                    watchStock(now.copy(positions = rows))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive && positionsRequest === key) readFailed()
            }
        }
    }

    private fun watchStock(next: SaleFormState) {
        stopStock()
        val key = stockRequest
        val d = requireNotNull(next.draft)
        val ids = next.positions.map { it.cycle.id }.toSet() + setOfNotNull(d.base?.source?.cycle)
        val empty = ids.isEmpty()
        publish(next.copy(stock = if (empty) emptyMap() else null, prompt = null, comparison = null,
            load = if (empty) SaleLoad.READY else SaleLoad.LOADING, session = Any(), massSession = Any()))
        if (empty) return
        stockJob = viewModelScope.launch {
            fun current() = isActive && stockRequest === key && now.draft?.season == d.season &&
                now.draft?.target == d.target && now.positions == next.positions
            try {
                sales.observeStock(ids).distinctUntilChanged().collect { values ->
                    if (!current()) return@collect
                    serverGrams = null
                    if (values.keys != ids) {
                        publish(now.copy(stock = null, load = SaleLoad.STOCK_ERROR, prompt = null))
                    } else publish(now.copy(stock = values.toMap(), load = SaleLoad.READY))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current()) publish(now.copy(stock = null, load = SaleLoad.STOCK_ERROR, prompt = null))
            }
        }
    }

    fun season(shown: SaleFormState, season: UUID) {
        if (shown !== now || shown.seasons.none { it.id == season }) return
        change(shown.session) { if (it.season == season) it else it.copy(season = season, target = null, all = false) }
    }

    fun position(shown: SaleFormState, source: SaleSource) {
        if (shown !== now || shown.options.none { SaleSource(it.cycle) == source }) return
        change(shown.session) { if (it.target == source) it else it.copy(target = source, all = false) }
    }

    fun mass(token: Any, value: String) {
        if (token !== now.massSession || now.draft?.all == true) return
        change(now.session) { it.copy(mass = value) }
    }

    fun unit(token: Any, unit: MassUnit) {
        val s = now
        val d = s.draft ?: return
        if (!s.editable || s.conflict || token !== s.massSession || d.unit == unit || d.all || d.omitted) return
        val text = if (d.mass.isEmpty()) "" else when (val mass = s.preview?.mass) {
            is Manual -> unit.format(mass.grams)
            KeepOriginal -> unit.format(requireNotNull(s.originalSale()).weightGrams)
            else -> {
                publish(s.copy(showErrors = true))
                return
            }
        }
        change(s.session) { it.copy(unit = unit, mass = text) }
    }

    fun all(token: Any, value: Boolean) {
        if (token === now.massSession) change(now.session) { it.copy(all = value) }
    }

    fun date(token: Any, value: LocalDate) = change(token) { it.copy(date = value) }
    fun price(token: Any, value: String) = change(token) { it.copy(price = value) }
    fun comment(token: Any, value: String) = change(token) { it.copy(comment = value) }

    // Only an explicit action can resume an oversized draft. Recover stored text for edits.
    fun restoreFields(shown: SaleFormState) {
        val d = shown.draft ?: return
        if (shown !== now || !shown.editable || !d.omitted || shown.conflict || shown.load != SaleLoad.READY) return
        val old = shown.originalSale()
        if (d.base != null && old == null) return
        publish(shown.copy(draft = d.copy(omitted = false, mass = old?.let { d.unit.format(it.weightGrams) }.orEmpty(),
            price = old?.let { Byn.format(it.priceKopecksPerKg) }.orEmpty(), comment = old?.comment.orEmpty()),
            session = Any(), massSession = Any()))
    }

    private fun change(token: Any, transform: (SaleDraft) -> SaleDraft) {
        val s = now
        val d = s.draft ?: return
        if (s.session !== token || !s.editable || s.conflict || d.omitted || attempt != null) return
        val value = transform(d)
        if (value == d) return
        val sourceChanged = value.target != d.target || value.season != d.season
        if (sourceChanged || d.all != value.all) {
            anchor = null
            serverGrams = null
        }
        val next = s.copy(draft = value.copy(changed = true), problem = null, showErrors = false,
            comparison = null, massSession = if (value.unit != d.unit || value.all != d.all) Any() else s.massSession)
        when {
            d.season != value.season -> watchPositions(next)
            sourceChanged -> watchStock(next)
            else -> publish(next)
        }
    }

    private fun expected(s: SaleFormState, delete: Boolean): SaleConsent? {
        val d = s.draft ?: return null
        if (s.conflict || s.load == SaleLoad.MISSING || s.load == SaleLoad.READ_ERROR) return null
        fun status(season: UUID) = s.seasons.find { it.id == season }?.let { SeasonConfirmation(it.id, it.status) }
        val source = d.base?.let { status(it.source.season) ?: return null }
        if (delete) {
            val old = s.originalSale() ?: return null
            return SaleConsent(id, d.base?.revision, null, old.quote(), source, null)
        }
        val quote = s.preview?.quote ?: return null
        val mass = if (d.all) AllAvailable(quote) else s.preview.mass ?: return null
        val input = SaleInput(id, quote.cycleId, mass, quote.priceKopecksPerKg, d.date, d.comment)
        return SaleConsent(id, d.base?.revision, input, quote, source, status(d.season) ?: return null)
    }

    fun save(shown: SaleFormState) {
        if (shown !== now || !shown.editable || shown.comparison != null) return
        submit(shown, null)
    }

    fun confirmQuote(change: QuoteChange) {
        if (now.comparison !== change || !now.editable) return
        submit(now, change)
    }

    private fun submit(s: SaleFormState, change: QuoteChange?) {
        publish(s.copy(showErrors = true))
        val command = expected(now, false) ?: return
        if (command.quote != (change?.current ?: s.preview?.quote) || now.comparison !== change) return
        // The user accepted this weight even if the transaction next asks for season consent.
        if (change != null) anchor = command.quote
        execute(command)
    }

    fun delete(shown: SaleFormState) {
        if (shown !== now || !shown.canDelete) return
        execute(expected(shown, true) ?: return)
    }

    fun requestReload(shown: SaleFormState) {
        if (shown === now && shown.editable && shown.conflict && shown.draft?.base != null) {
            publish(shown.copy(prompt = SalePrompt.Reload()))
        }
    }

    fun cancel(prompt: SalePrompt) {
        if (now.prompt === prompt && now.idle) publish(now.copy(prompt = null, comparison = null))
    }

    fun confirm(prompt: SalePrompt) {
        if (now.prompt !== prompt || !now.idle) return
        when (prompt) {
            is SalePrompt.Discard -> finish(SaleOutcome.Exit)
            is SalePrompt.Reload -> observe(replace = true)
            is SalePrompt.Delete -> execute(expected(now, true) ?: return, prompt.deletion)
            is SalePrompt.Season -> {
                publish(now)
                if (now.prompt === prompt) execute(prompt.consent, prompt.deletion, prompt.consent)
            }
        }
    }

    fun leave() {
        if (!::route.isInitialized || !now.idle) return
        now.prompt?.let { return cancel(it) }
        if (now.draft?.changed == true) publish(now.copy(prompt = SalePrompt.Discard()))
        else finish(SaleOutcome.Exit)
    }

    private fun finish(result: SaleOutcome) {
        contextRequest = Any()
        contextJob?.cancel()
        stopPositions()
        attempt = null
        ui.value = SaleFormState(outcome = result)
        persist()
    }

    private fun execute(command: SaleConsent, deletion: SaleDeletion? = null, consent: SaleConsent? = null) {
        val s = now
        val d = s.draft ?: return
        if (!s.idle || attempt != null) return
        val input = command.input
        val revision = command.expectedRevision
        val source = requireNotNull(if (input == null) d.base?.source else d.target)
        val name = s.seasons.single { it.id == source.season }.name
        if (input != null && revision == null) attempt = CreateAttempt(input, source, command.quote)
        val session = Any()
        publish(s.copy(writing = true, prompt = null, problem = null, comparison = null,
            session = session, massSession = Any()))
        viewModelScope.launch {
            try {
                if (now.session !== session || expected(now, input == null) != command) {
                    attempt = null
                    publish(now.copy(problem = SaleProblem.ContextChanged))
                    return@launch
                }
                if (input == null) {
                    val result = sales.delete(id, requireNotNull(revision), deletion, consent)
                    if (result is SaleResult.Success) {
                        finish(SaleOutcome.Completed(SaleOperation.DELETED, id, source, name))
                    } else respond(result, command, deletion, session)
                    return@launch
                }
                val result = if (revision == null) sales.create(input, consent) else sales.update(input, revision, consent)
                attempt = null
                if (result is SaleResult.Success) {
                    val version = result.value
                    // A successful write must never be replayed, even if its identity is inconsistent.
                    if (version.sale.id != id || version.sale.cycleId != source.cycle) {
                        finish(SaleOutcome.Exit)
                        return@launch
                    }
                    val operation = if (revision == null) SaleOperation.CREATED else SaleOperation.UPDATED
                    finish(SaleOutcome.Completed(operation, id, source, name, version.base(source)))
                } else respond(result, command, deletion, session)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                publish(now.copy(problem = SaleProblem.Unexpected))
            } finally {
                if (now.writing) {
                    if (attempt != null) {
                        contextRequest = Any()
                        contextJob?.cancel()
                        stopPositions()
                        publish(now.copy(writing = false, stock = null, load = SaleLoad.CHECK_CREATE))
                    } else publish(now.copy(writing = false))
                }
            }
        }
    }

    private fun respond(result: SaleResult<*>, command: SaleConsent, deletion: SaleDeletion?, session: Any) {
        val s = now
        val delete = command.input == null
        val same = session === s.session && expected(s, delete) == command
        val changed = s.copy(problem = SaleProblem.ContextChanged)
        val next = when (result) {
            is SaleResult.Failure -> {
                val stale = result.reason == SaleFailure.STALE_REVISION || result.reason == SaleFailure.NOT_FOUND
                s.copy(problem = SaleProblem.Failure(result.reason), conflict = s.conflict || stale,
                    load = if (result.reason == SaleFailure.NOT_FOUND) SaleLoad.MISSING else s.load)
            }
            is SaleResult.Invalid -> s.copy(problem = SaleProblem.Invalid(result.reason))
            is SaleResult.DeleteRequired -> {
                val saved = s.original
                if (same && delete && saved != null && result.deletion == SaleDeletion(id, saved.entry.revision))
                    s.copy(prompt = SalePrompt.Delete(result.deletion, saved)) else changed
            }
            is SaleResult.SeasonRequired -> {
                if (same && result.consent == command && (!delete || deletion != null))
                    s.copy(prompt = SalePrompt.Season(result.consent, deletion)) else changed
            }
            is SaleResult.Reconfirm -> {
                if (same && command.input?.mass is AllAvailable && result.quote.cycleId == command.quote.cycleId &&
                    result.quote.priceKopecksPerKg == command.quote.priceKopecksPerKg) {
                    serverGrams = result.quote.weightGrams
                    s.copy(comparison = null)
                } else changed
            }
            is SaleResult.Success -> error("Success handled by execute")
        }
        publish(next)
    }
}
