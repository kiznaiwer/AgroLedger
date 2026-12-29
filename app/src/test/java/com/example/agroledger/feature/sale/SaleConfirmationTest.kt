package com.example.agroledger.feature.sale

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import java.io.IOException
import java.time.*
import java.util.UUID.randomUUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Test
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
internal class SaleConfirmationTest : SaleFixture() {
    private val closed = a.copy(status = SeasonStatus.COMPLETED)
    private fun Season.statusKey() = SeasonConfirmation(id, status)

    @Test fun R1_priceEditsKeepMassComparisonAndInvalidateOldButtons() = runTest(dispatcher) {
        stock(1000)
        val vm = form()
        vm.price(vm.s.session, "0,02")
        vm.all(vm.s.massSession, true)
        vm.price(vm.s.session, "0,01")
        val before = SaleQuote(first.id, 1000, 1, 1)
        val after = before.copy(weightGrams = 1001)
        assertEquals(before, vm.s.preview!!.quote)
        assertNull(vm.s.comparison)
        assertTrue(vm.s.canSave)
        stock(1001)
        runCurrent()
        val old = vm.s.comparison!!
        vm.price(vm.s.session, "0.01")
        val equivalent = vm.s.comparison!!
        assertEquals(before, equivalent.previous)
        assertEquals(after, equivalent.current)
        vm.save(vm.s)
        vm.confirmQuote(old)
        runCurrent()
        assertTrue(calls.isEmpty())
        vm.price(vm.s.session, "0,")
        assertNull(vm.s.preview!!.quote)
        vm.save(vm.s)
        vm.confirmQuote(equivalent)
        runCurrent()
        assertTrue(calls.isEmpty())
        vm.price(vm.s.session, "0,01")
        val current = vm.s.comparison!!
        assertEquals(before, current.previous)
        assertEquals(after, current.current)
        vm.save(vm.s)
        vm.confirmQuote(equivalent)
        runCurrent()
        assertTrue(calls.isEmpty())
        val id = vm.d.id
        vm.confirmQuote(current)
        runCurrent()
        assertEquals(SaleInput(id, first.id, AllAvailable(after), 1, today, ""), calls.single().input)
    }

    @Test fun R1_repriceRepositoryWeightWhileCollectorStillLags() = runTest(dispatcher) {
        stock(1000)
        val vm = form()
        vm.price(vm.s.session, "0,01")
        vm.all(vm.s.massSession, true)
        val next = SaleQuote(first.id, 1001, 1, 1)
        repo.save = { if (calls.size == 1) SaleResult.Reconfirm(next) else success(it) }
        vm.save(vm.s)
        runCurrent()
        val stale = vm.s.comparison!!
        vm.price(vm.s.session, "0.")
        vm.price(vm.s.session, "0,02")
        val revised = SaleQuote(first.id, 1001, 2, 2)
        val live = vm.s.comparison!!
        assertEquals(revised, live.current)
        assertNull(vm.s.preview!!.forecast)
        vm.confirmQuote(stale)
        vm.save(vm.s)
        runCurrent()
        assertEquals(1, calls.size)
        vm.confirmQuote(live)
        runCurrent()
        assertEquals(2, calls.size)
        assertEquals(AllAvailable(revised), calls.last().input!!.mass)
        assertEquals(2L, calls.last().input!!.priceKopecksPerKg)
    }

    @Test fun R3_closedSeasonRequiresReverseComparisonAndFreshConsent() = runTest(dispatcher) {
        list.value = listOf(closed, b)
        stock(1000)
        val vm = form()
        val id = vm.d.id
        val initial = SaleQuote(first.id, 1000, 1, 1)
        val revised = initial.copy(weightGrams = 1001)
        fun consent(quote: SaleQuote) = SaleConsent(id, null,
            SaleInput(id, first.id, AllAvailable(quote), 1, today, ""), quote, null, closed.statusKey())
        val forB = consent(revised)
        val forA = consent(initial)
        repo.save = { call ->
            val required = if (call.input == forB.input) forB else forA
            if (call.consent == required) success(call) else SaleResult.SeasonRequired(required)
        }
        vm.price(vm.s.session, "0,01")
        vm.all(vm.s.massSession, true)
        stock(1001)
        runCurrent()
        val forward = vm.s.comparison!!
        vm.confirmQuote(forward)
        runCurrent()
        val stale = vm.s.prompt as SalePrompt.Season
        assertEquals(forB, stale.consent)
        assertNull(vm.s.comparison)
        stock(1000)
        runCurrent()
        assertNull(vm.s.prompt)
        val reverse = vm.s.comparison!!
        assertEquals(revised, reverse.previous)
        assertEquals(initial, reverse.current)
        vm.confirm(stale)
        vm.confirmQuote(forward)
        vm.save(vm.s)
        runCurrent()
        val firstCall = Write(id, null, forB.input, null, null)
        assertEquals(listOf(firstCall), calls)
        vm.confirmQuote(reverse)
        runCurrent()
        val fresh = vm.s.prompt as SalePrompt.Season
        assertEquals(forA, fresh.consent)
        assertNull(vm.s.comparison)
        vm.confirm(stale)
        runCurrent()
        val secondCall = Write(id, null, forA.input, null, null)
        assertEquals(listOf(firstCall, secondCall), calls)
        assertNull(vm.s.outcome)
        vm.confirm(fresh)
        runCurrent()
        assertEquals(listOf(firstCall, secondCall, secondCall.copy(consent = forA)), calls)
        val stored = SaleVersion(sale.copy(id = id, weightGrams = 1000, priceKopecksPerKg = 1, comment = null), 1)
        assertEquals(SaleOutcome.Completed(SaleOperation.CREATED, id, SaleSource(first), a.name,
            stored.base(SaleSource(first))), vm.s.outcome)
    }

    @Test fun B07_changedWeightEvenWithSameAmountNeedsFreshButton() = runTest(dispatcher) {
        stock(1000)
        val vm = form()
        vm.price(vm.s.session, "0,01")
        vm.all(vm.s.massSession, true)
        val shown = vm.s
        val quote = SaleQuote(first.id, 1000, 1, 1)
        assertEquals(quote, shown.preview!!.quote)
        stock(1001)
        runCurrent()
        val firstChange = vm.s.comparison!!
        assertEquals(quote, firstChange.previous)
        assertEquals(quote.copy(weightGrams = 1001), firstChange.current)
        vm.save(shown)
        vm.save(vm.s)
        stock(1002)
        runCurrent()
        vm.confirmQuote(firstChange)
        assertTrue(calls.isEmpty())
        val latest = vm.s.comparison!!
        vm.confirmQuote(latest)
        vm.confirmQuote(latest)
        runCurrent()
        assertEquals(AllAvailable(quote.copy(weightGrams = 1002)), calls.single().input!!.mass)
    }

    @Test fun B07_repositoryRequoteRequiresExplicitComparison() = runTest(dispatcher) {
        stock(1000)
        val vm = form()
        vm.type("", "0.01")
        vm.all(vm.s.massSession, true)
        val quote = SaleQuote(first.id, 1000, 1, 1)
        val revised = quote.copy(weightGrams = 1001)
        repo.save = { if (calls.size == 1) SaleResult.Reconfirm(revised) else success(it) }
        vm.save(vm.s)
        runCurrent()
        assertEquals(AllAvailable(quote), calls.single().input!!.mass)
        val change = vm.s.comparison!!
        assertEquals(quote, change.previous)
        assertEquals(revised, change.current)
        assertNull(vm.s.preview!!.forecast)
        vm.save(vm.s)
        assertEquals(1, calls.size)
        vm.confirmQuote(change)
        runCurrent()
        assertEquals(2, calls.size)
        assertEquals(AllAvailable(revised), calls.last().input!!.mass)
        assertEquals(calls.first().id, calls.last().id)
        assertNotNull(vm.s.outcome)
    }

    @Test fun B07_zeroFractionAndBothOverflows() = runTest(dispatcher) {
        stock(0)
        val vm = form()
        vm.type("", "0,01")
        vm.all(vm.s.massSession, true)
        assertEquals(SaleDecision.NoStock(first.id), vm.s.preview!!.decision)
        vm.save(vm.s)
        stock(500)
        runCurrent()
        assertEquals(SaleDecision.InvalidAmount(SaleAmount.Error.ZeroAmount), vm.s.preview!!.decision)
        vm.save(vm.s)
        val huge = Long.MAX_VALUE.toBigInteger() + 1.toBigInteger()
        repo.stock.value = mapOf(first.id to huge)
        runCurrent()
        assertEquals(SaleDecision.WeightOverflow(huge), vm.s.preview!!.decision)
        vm.save(vm.s)
        stock(Long.MAX_VALUE)
        runCurrent()
        vm.price(vm.s.session, "10,01")
        assertEquals(SaleDecision.InvalidAmount(SaleAmount.Error.AmountOverflow), vm.s.preview!!.decision)
        vm.save(vm.s)
        assertTrue(calls.isEmpty())
        stock(500)
        runCurrent()
        vm.price(vm.s.session, "0,02")
        vm.save(vm.s)
        runCurrent()
        assertTrue(calls.isEmpty())
        val change = vm.s.comparison!!
        assertEquals(Long.MAX_VALUE, change.previous.weightGrams)
        assertEquals(500L, change.current.weightGrams)
        vm.confirmQuote(change)
        runCurrent()
        assertEquals(AllAvailable(SaleQuote(first.id, 500, 2, 1)), calls.single().input!!.mass)
    }

    @Test fun B08_lockBeforeLaunchAndOwnUpdateBeforeResponse() = runTest(dispatcher) {
        val vm = form(SaleMode.EDIT)
        vm.comment(vm.s.session, "Моё")
        val shown = vm.s
        val gate = CompletableDeferred<Unit>()
        val updated = SaleVersion(sale.copy(comment = "Моё"), 8)
        repo.save = {
            repo.record.value = row.copy(entry = updated)
            gate.await()
            SaleResult.Success(updated)
        }
        vm.save(shown)
        vm.save(shown)
        assertTrue(vm.s.writing)
        vm.comment(vm.s.session, "Нет")
        vm.leave()
        vm.delete(vm.s)
        assertEquals(shown.draft, vm.d)
        assertNull(vm.s.prompt)
        runCurrent()
        assertEquals(7L, calls.single().revision)
        assertNull(vm.s.outcome)
        gate.complete(Unit)
        runCurrent()
        assertEquals(SaleOutcome.Completed(SaleOperation.UPDATED, sale.id, SaleSource(first), a.name,
            row.copy(entry = updated).base()), vm.s.outcome)
        assertFalse(vm.s.writing)
    }

    @Test fun B08_staleVersionNeedsExplicitReloadAndMissingStaysEdit() = runTest(dispatcher) {
        val vm = form(SaleMode.EDIT)
        vm.comment(vm.s.session, "Моё")
        val before = vm.d
        val old = vm.s.massSession
        repo.record.value = row.copy(entry = SaleVersion(sale.copy(comment = "Чужое"), 8))
        runCurrent()
        vm.save(vm.s)
        assertTrue(vm.s.conflict)
        vm.requestReload(vm.s)
        val cancel = vm.s.prompt!!
        vm.cancel(cancel)
        vm.retry(vm.s)
        runCurrent()
        vm.requestReload(vm.s)
        vm.confirm(cancel)
        assertEquals(before, vm.d)
        vm.confirm(vm.s.prompt!!)
        runCurrent()
        vm.mass(old, "10")
        assertEquals("Чужое", vm.d.comment)
        assertEquals("0,06", vm.d.mass)
        assertEquals(8L, vm.d.base!!.revision)
        repo.record.value = null
        runCurrent()
        assertEquals(SaleLoad.MISSING, vm.s.load)
        vm.save(vm.s)
        vm.delete(vm.s)
        runCurrent()
        assertTrue(calls.isEmpty())
    }

    @Test fun B09_twoClosedSeasonsSameSeasonAndStatusChange() = runTest(dispatcher) {
        list.value = listOf(closed, b)
        val vm = form(SaleMode.EDIT)
        repo.save = { call ->
            val input = call.input!!
            val season = list.value.first { it.id == a.id }.statusKey()
            val dest = if (input.cycleId == first.id) season else b.statusKey()
            val key = SaleConsent(sale.id, 7, input, sale.quote().copy(cycleId = input.cycleId), season, dest)
            if (call.consent == key) success(call) else SaleResult.SeasonRequired(key)
        }
        vm.save(vm.s)
        runCurrent()
        val one = vm.s.prompt as SalePrompt.Season
        assertEquals(setOf(closed.statusKey()), one.consent.required)
        vm.cancel(one)
        stock(40000, 80000)
        move(vm)
        vm.save(vm.s)
        runCurrent()
        val two = vm.s.prompt as SalePrompt.Season
        assertEquals(setOf(closed.statusKey(), b.statusKey()), two.consent.required)
        vm.confirm(one)
        val archived = closed.copy(status = SeasonStatus.ARCHIVED)
        list.value = listOf(archived, b)
        runCurrent()
        assertNull(vm.s.prompt)
        vm.confirm(two)
        assertEquals(2, calls.size)
        vm.save(vm.s)
        runCurrent()
        val current = vm.s.prompt as SalePrompt.Season
        assertEquals(archived.statusKey(), current.consent.source)
        vm.confirm(current)
        vm.confirm(current)
        runCurrent()
        assertEquals(4, calls.size)
        assertEquals(calls[2].copy(consent = current.consent), calls.last())
        assertNotNull(vm.s.outcome)
    }

    @Test fun B09_quoteChangeInvalidatesSeasonAndOldConsent() = runTest(dispatcher) {
        list.value = listOf(closed, b)
        val vm = form()
        vm.type("")
        vm.all(vm.s.massSession, true)
        repo.save = { call ->
            val quote = (call.input!!.mass as AllAvailable).confirmed!!
            SaleResult.SeasonRequired(SaleConsent(call.id, null, call.input, quote, null, closed.statusKey()))
        }
        vm.save(vm.s)
        runCurrent()
        val old = vm.s.prompt!!
        stock(40500)
        runCurrent()
        assertNull(vm.s.prompt)
        vm.confirm(old)
        assertEquals(1, calls.size)
        vm.confirmQuote(vm.s.comparison!!)
        runCurrent()
        assertEquals(2, calls.size)
        assertNull(calls.last().consent)
        assertNotSame(old, vm.s.prompt)
    }

    @Test fun B10_deleteSavedRowThenConsentWithoutUnsavedFields() = runTest(dispatcher) {
        list.value = listOf(closed, b)
        val vm = form(SaleMode.EDIT)
        vm.type("0,0005", "0")
        vm.comment(vm.s.session, "Не сохранено")
        val deletion = SaleDeletion(sale.id, 7)
        val consent = SaleConsent(sale.id, 7, null, sale.quote(), closed.statusKey(), null)
        repo.remove = { when {
            it.deletion == null -> SaleResult.DeleteRequired(deletion)
            it.consent == null -> SaleResult.SeasonRequired(consent)
            else -> SaleResult.Success(Unit)
        } }
        vm.delete(vm.s)
        runCurrent()
        val old = vm.s.prompt as SalePrompt.Delete
        assertEquals(row, old.saved)
        assertEquals(6000L, old.saved.entry.sale.amountKopecks)
        vm.cancel(old)
        vm.delete(vm.s)
        runCurrent()
        vm.confirm(old)
        val live = vm.s.prompt!!
        vm.confirm(live)
        vm.confirm(live)
        runCurrent()
        assertEquals(consent, (vm.s.prompt as SalePrompt.Season).consent)
        vm.confirm(vm.s.prompt!!)
        runCurrent()
        val initial = Write(sale.id, 7, null, null, null)
        assertEquals(listOf(initial, initial, initial.copy(deletion = deletion),
            initial.copy(deletion = deletion, consent = consent)), calls)
        assertEquals(SaleOutcome.Completed(SaleOperation.DELETED, sale.id, SaleSource(first), a.name), vm.s.outcome)
    }

    @Test fun B10_revisionChangeRevokesDelete() = runTest(dispatcher) {
        repo.remove = { SaleResult.DeleteRequired(SaleDeletion(sale.id, 7)) }
        val vm = form(SaleMode.EDIT)
        vm.delete(vm.s)
        runCurrent()
        val old = vm.s.prompt!!
        repo.record.value = row.copy(entry = row.entry.copy(revision = 8))
        runCurrent()
        vm.confirm(old)
        assertTrue(vm.s.conflict)
        assertNull(vm.s.prompt)
        assertEquals(1, calls.size)
    }
}
