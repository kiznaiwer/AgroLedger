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
internal class SaleRecoveryTest : SaleFixture() {
    @Test fun completedCreateAndUnchangedEditRestoreExactVersionWithoutCommentOrReplay() = runTest(dispatcher) {
        val text = "private-sale-comment-413"
        for (mode in listOf(SaleMode.CYCLE, SaleMode.EDIT)) {
            val handle = SavedStateHandle()
            val original = sale.copy(comment = text)
            repo.record.value = row.copy(entry = SaleVersion(original, 37))
            val vm = form(mode, handle)
            if (mode == SaleMode.CYCLE) {
                vm.type("1")
                vm.comment(vm.s.session, text)
            }
            val stored = if (mode == SaleMode.EDIT) original else original.copy(id = vm.d.id, weightGrams = 1000)
            val existing = SaleVersion(stored, 37)
            repo.save = { SaleResult.Success(existing) }
            vm.save(vm.s)
            runCurrent()
            val operation = if (mode == SaleMode.EDIT) SaleOperation.UPDATED else SaleOperation.CREATED
            val expected = SaleOutcome.Completed(operation, stored.id, SaleSource(first), a.name,
                SaleRecord(existing, source).base())
            assertEquals(expected, vm.s.outcome)
            val snapshot = requireNotNull(handle.get<SaleSnapshot>("sale"))
            assertNull(snapshot.attempt)
            assertNull(snapshot.draft)
            val bytes = java.io.ByteArrayOutputStream()
            java.io.ObjectOutputStream(bytes).use { it.writeObject(snapshot) }
            assertFalse(bytes.toString("ISO-8859-1").contains(text))
            val reads = repo.reads.toList()
            val restored = form(mode, restore(handle))
            assertEquals(expected, restored.s.outcome)
            restored.save(restored.s)
            restored.retry(restored.s)
            runCurrent()
            assertEquals(reads, repo.reads)
            assertEquals(1, calls.size)
            calls.clear()
        }
    }

    @Test fun inconsistentSuccessCannotOpenAnotherSaleOrReplayWrite() = runTest(dispatcher) {
        for (foreign in listOf(sale.copy(id = randomUUID()), sale.copy(cycleId = second.id))) {
            val handle = SavedStateHandle()
            val vm = form(SaleMode.EDIT, handle)
            repo.save = { SaleResult.Success(SaleVersion(foreign, 9)) }
            vm.save(vm.s)
            runCurrent()
            assertEquals(SaleOutcome.Exit, vm.s.outcome)
            val restored = form(SaleMode.EDIT, restore(handle))
            restored.save(restored.s)
            runCurrent()
            assertEquals(SaleOutcome.Exit, restored.s.outcome)
            assertEquals(1, calls.size)
            calls.clear()
        }
    }

    @Test fun R2_restoreComparisonWhetherStockChangedBeforeOrAfterSnapshot() = runTest(dispatcher) {
        val before = SaleQuote(first.id, 1000, 1, 1)
        val after = before.copy(weightGrams = 1001)
        for (changedBefore in listOf(true, false)) {
            stock(1000)
            val handle = SavedStateHandle()
            val vm = form(handle = handle)
            vm.price(vm.s.session, "0,01")
            vm.all(vm.s.massSession, true)
            val shown = vm.s
            assertEquals(before, shown.preview!!.quote)
            if (changedBefore) {
                stock(1001)
                runCurrent()
            }
            val old = vm.s.comparison
            assertEquals(changedBefore, old != null)
            val id = vm.d.id
            val saved = restore(handle)
            vm.viewModelScope.cancel()
            stock(1001)
            val restored = form(handle = saved, drain = false)
            assertNull(restored.s.stock)
            assertNull(restored.s.preview?.quote)
            runCurrent()
            assertEquals(id, restored.d.id)
            assertNull(restored.s.prompt)
            assertFalse(restored.s.writing)
            val live = restored.s.comparison!!
            assertEquals(before, live.previous)
            assertEquals(after, live.current)
            restored.save(shown)
            restored.save(restored.s)
            if (old != null) restored.confirmQuote(old)
            runCurrent()
            assertTrue(calls.isEmpty())
            restored.confirmQuote(live)
            runCurrent()
            assertEquals(SaleInput(id, first.id, AllAvailable(after), 1, today, ""), calls.single().input)
            calls.clear()
        }
    }

    @Test fun R2_sameStockAllowsSaveAndLeavingAllOrSourceClearsHistory() = runTest(dispatcher) {
        stock(1000)
        val handle = SavedStateHandle()
        val vm = form(handle = handle)
        vm.price(vm.s.session, "0,01")
        vm.all(vm.s.massSession, true)
        val shown = vm.s
        val saved = restore(handle)
        vm.viewModelScope.cancel()
        val restored = form(handle = saved)
        assertNull(restored.s.comparison)
        assertEquals(shown.preview!!.quote, restored.s.preview!!.quote)
        restored.save(restored.s)
        runCurrent()
        assertEquals(AllAvailable(shown.preview!!.quote), calls.single().input!!.mass)

        val other = form()
        other.price(other.s.session, "0,01")
        other.all(other.s.massSession, true)
        stock(1001)
        runCurrent()
        val old = other.s.comparison!!
        other.all(other.s.massSession, false)
        other.all(other.s.massSession, true)
        assertNull(other.s.comparison)
        assertTrue(other.s.canSave)
        move(other)
        assertFalse(other.d.all)
        other.all(other.s.massSession, true)
        assertNull(other.s.comparison)
        assertEquals(second.id, other.s.preview!!.quote!!.cycleId)
        other.confirmQuote(old)
        runCurrent()
        assertEquals(1, calls.size)
    }

    @Test fun B11_restoreEditAndDropDialogsAndAuthorizations() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(SaleMode.EDIT, handle)
        vm.unit(vm.s.massSession, MassUnit.KILOGRAM)
        vm.type("2", "1.25")
        vm.comment(vm.s.session, "Текст")
        vm.date(vm.s.session, today.minusDays(3))
        move(vm)
        vm.all(vm.s.massSession, true)
        val draft = vm.d
        val quote = vm.s.preview!!.quote!!
        repo.save = { call ->
            SaleResult.SeasonRequired(SaleConsent(sale.id, 7, call.input, quote,
                SeasonConfirmation(a.id, a.status), SeasonConfirmation(b.id, b.status)))
        }
        vm.save(vm.s)
        runCurrent()
        val old = vm.s.prompt!!
        val saved = restore(handle)
        vm.viewModelScope.cancel()
        val restored = form(SaleMode.EDIT, saved)
        assertEquals(draft, restored.d)
        assertEquals(quote, restored.s.preview!!.quote)
        assertFalse(restored.s.writing)
        assertNull(restored.s.prompt)
        restored.confirm(old)
        assertEquals(1, calls.size)
        restored.save(restored.s)
        runCurrent()
        assertEquals(listOf(calls.first(), calls.first()), calls)
        assertNull(calls.last().consent)
        repo.record.value = row.copy(entry = row.entry.copy(revision = 8))
        val stale = form(SaleMode.EDIT, restore(handle))
        assertTrue(stale.s.conflict)
        assertEquals(draft, stale.d)
        assertNull(stale.s.preview!!.quote)
        val other = form(SaleMode.SEASON, restore(handle))
        assertNotEquals(draft.id, other.d.id)
    }

    @Test fun B11_oversizedEditRequiresExplicitRecoveryOfStoredComment() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(SaleMode.EDIT, handle)
        vm.comment(vm.s.session, "я".repeat(32769))
        assertTrue(vm.d.large)
        assertEquals(32769, vm.d.comment.length)
        val restored = form(SaleMode.EDIT, restore(handle))
        assertTrue(restored.d.omitted)
        restored.type("1")
        restored.save(restored.s)
        runCurrent()
        assertTrue(calls.isEmpty())
        restored.restoreFields(restored.s)
        assertEquals("До", restored.d.comment)
        assertEquals(KeepOriginal, restored.s.preview!!.mass)
        assertFalse(restored.d.omitted)
    }

    @Test fun B11_uncertainCreateChecksExactAttemptEvenAtZeroStock() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(handle = handle)
        vm.type("", "2,50")
        vm.comment(vm.s.session, "Точный текст")
        vm.all(vm.s.massSession, true)
        val id = vm.d.id
        val gate = CompletableDeferred<Unit>()
        repo.save = { gate.await(); success(it) }
        vm.save(vm.s)
        runCurrent()
        assertTrue(vm.s.writing)
        val interrupted = restore(handle)
        vm.viewModelScope.cancel()
        runCurrent()
        val stored = sale.copy(id = id, weightGrams = 40000, priceKopecksPerKg = 250, comment = "Точный текст")
        stock(0)
        repo.byId = { flow { throw IOException() } }
        val error = form(handle = restore(interrupted))
        assertEquals(SaleLoad.READ_ERROR, error.s.load)
        error.save(error.s)
        repo.byId = { repo.record }
        for (different in listOf(stored.copy(comment = null), stored.copy(weightGrams = 40001),
            stored.copy(date = today.minusDays(2)), stored.copy(priceKopecksPerKg = 251))) {
            repo.record.value = row.copy(entry = SaleVersion(different, 1))
            val mismatch = form(handle = restore(interrupted))
            assertEquals(SaleLoad.UUID_CONFLICT, mismatch.s.load)
            assertNull(mismatch.s.outcome)
            mismatch.save(mismatch.s)
        }
        repo.record.value = null
        val absent = form(handle = restore(interrupted))
        assertEquals(SaleLoad.READY, absent.s.load)
        assertEquals(SaleDecision.NoStock(first.id), absent.s.preview!!.decision)
        assertEquals(id, absent.d.id)
        assertNull(absent.s.outcome)
        repo.record.value = row.copy(entry = SaleVersion(stored, 1))
        error.retry(error.s)
        runCurrent()
        assertEquals(SaleOutcome.Completed(SaleOperation.CREATED, id, SaleSource(first), a.name,
            SaleRecord(SaleVersion(stored, 1), source).base()), error.s.outcome)
        assertNull(error.s.draft)
        assertEquals(List(7) { id }, repo.reads)
        assertEquals(1, calls.size)
    }

    @Test fun B08_exceptionRetryChecksIdAndFinishedNeverRestarts() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        repo.record.value = null
        repo.save = { if (calls.size == 1) throw IOException() else success(it) }
        val vm = form(handle = handle)
        vm.type("1")
        val before = vm.d
        vm.save(vm.s)
        runCurrent()
        assertEquals(SaleProblem.Unexpected, vm.s.problem)
        assertEquals(SaleLoad.CHECK_CREATE, vm.s.load)
        assertFalse(vm.s.writing)
        vm.save(vm.s)
        vm.retry(vm.s)
        runCurrent()
        assertEquals(listOf(before.id), repo.reads)
        assertEquals(before, vm.d)
        assertEquals(1, calls.size)
        vm.save(vm.s)
        vm.save(vm.s)
        runCurrent()
        val restored = form(handle = restore(handle))
        restored.start(SaleMode.CYCLE, first.id)
        restored.save(restored.s)
        assertNull(restored.s.draft)
        val stored = sale.copy(id = before.id, weightGrams = 1000, comment = null)
        assertEquals(SaleOutcome.Completed(SaleOperation.CREATED, before.id, SaleSource(first), a.name,
            SaleRecord(SaleVersion(stored, 1), source).base()), restored.s.outcome)
        assertEquals(listOf(calls.first(), calls.first()), calls)
    }

    @Test fun B12_allRepositoryFailuresAndInvalidKeepDraft() = runTest(dispatcher) {
        for (reason in SaleFailure.entries) {
            repo.save = { SaleResult.Failure(reason) }
            val vm = form(SaleMode.EDIT)
            vm.comment(vm.s.session, "Правка")
            val draft = vm.d
            vm.save(vm.s)
            runCurrent()
            assertEquals(draft, vm.d)
            assertEquals(SaleProblem.Failure(reason), vm.s.problem)
            assertEquals(reason == SaleFailure.STALE_REVISION || reason == SaleFailure.NOT_FOUND, vm.s.conflict)
            assertFalse(vm.s.writing)
            assertNull(vm.s.outcome)
        }
        val rejected = SaleDecision.InsufficientStock(first.id, 0.toBigInteger(), 1000.toBigInteger())
        repo.save = { SaleResult.Invalid(rejected) }
        val vm = form()
        vm.type("1")
        vm.save(vm.s)
        runCurrent()
        assertEquals(SaleProblem.Invalid(rejected), vm.s.problem)
        assertEquals("1", vm.d.mass)
        assertEquals(SaleFailure.entries.size + 1, calls.size)
    }

    @Test fun B12_cancellationAndBackRequireCurrentConfirmation() = runTest(dispatcher) {
        repo.save = { throw CancellationException() }
        val vm = form(SaleMode.EDIT)
        vm.comment(vm.s.session, "Правка")
        vm.save(vm.s)
        runCurrent()
        assertFalse(vm.s.writing)
        assertNull(vm.s.problem)
        assertEquals("Правка", vm.d.comment)
        vm.leave()
        val old = vm.s.prompt!!
        vm.cancel(old)
        vm.leave()
        vm.confirm(old)
        assertNull(vm.s.outcome)
        vm.confirm(vm.s.prompt!!)
        assertEquals(SaleOutcome.Exit, vm.s.outcome)
        assertNull(vm.s.draft)
        assertEquals(1, calls.size)
        val clean = form()
        clean.leave()
        assertEquals(SaleOutcome.Exit, clean.s.outcome)
    }
}
