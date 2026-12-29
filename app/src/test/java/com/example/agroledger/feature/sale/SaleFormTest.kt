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
internal class SaleFormTest : SaleFixture() {
    @Test fun B01_openSeasonCardAndVersionedEdit() = runTest(dispatcher) {
        val vm = form(SaleMode.SEASON, drain = false)
        assertEquals(SaleLoad.LOADING, vm.s.load)
        runCurrent()
        assertEquals(SaleDraft(vm.d.id, a.id, null, today), vm.d)
        val card = form()
        assertEquals(SaleDraft(card.d.id, a.id, SaleSource(first), today), card.d)
        val edit = form(SaleMode.EDIT)
        assertEquals(row, edit.s.original)
        assertEquals(7L, edit.d.base!!.revision)
        assertEquals(sale.id, edit.d.id)
        assertEquals(SaleSource(first), edit.d.base!!.source)
        assertEquals(MassUnit.TONNE, edit.d.unit)
        assertEquals("0,06", edit.d.mass)
        assertEquals("1,00", edit.d.price)
        assertEquals(KeepOriginal, edit.s.preview!!.mass)
        assertEquals(listOf(sale.id), repo.reads)
        assertTrue(calls.isEmpty())
    }

    @Test fun B01_readErrorRetryAndMissingNeverCreate() = runTest(dispatcher) {
        repo.byId = { flow { throw IOException() } }
        val vm = form(SaleMode.EDIT)
        assertEquals(SaleLoad.READ_ERROR, vm.s.load)
        repo.byId = { repo.record }
        repo.record.value = null
        vm.retry(vm.s)
        runCurrent()
        assertEquals(SaleLoad.MISSING, vm.s.load)
        assertNull(vm.s.draft)
        vm.save(vm.s)
        assertTrue(calls.isEmpty())
    }

    @Test fun B02_emptyWorkingSeasonAndCompletedArchive() = runTest(dispatcher) {
        rows.value = listOf(target)
        val vm = form(SaleMode.SEASON)
        assertTrue(vm.s.options.isEmpty())
        move(vm)
        assertEquals(b.id, vm.d.season)
        assertEquals(listOf(target), vm.s.options)
        vm.type("2")
        assertTrue(vm.s.canSave)
        stock(40000, 0)
        runCurrent()
        assertTrue(vm.s.options.isEmpty())
        assertEquals(SaleSource(second), vm.d.target)
        vm.save(vm.s)
        assertTrue(calls.isEmpty())
        rows.value = listOf(source, target)
        stock(0)
        val edit = form(SaleMode.EDIT)
        assertEquals(listOf(source), edit.s.options)
        assertTrue(edit.s.canSave)
        assertTrue(form().s.options.isEmpty())
    }

    @Test fun B03_lateStockAfterABAAndRetryCannotReviveOldContext() = runTest(dispatcher) {
        val oldFlow = MutableSharedFlow<Map<java.util.UUID, java.math.BigInteger>>()
        repo.balances = { oldFlow }
        val vm = form()
        vm.type("1")
        oldFlow.emit(mapOf(first.id to 3000.toBigInteger()))
        runCurrent()
        val stale = vm.s
        assertTrue(stale.canSave)
        vm.season(vm.s, b.id)
        assertNull(vm.s.stock)
        vm.season(vm.s, a.id)
        assertNull(vm.s.preview!!.quote)
        val fresh = MutableSharedFlow<Map<java.util.UUID, java.math.BigInteger>>()
        repo.balances = { fresh }
        runCurrent()
        oldFlow.emit(mapOf(first.id to 9999.toBigInteger()))
        runCurrent()
        assertNull(vm.s.stock)
        vm.position(stale, SaleSource(first))
        vm.comment(stale.session, "старый")
        vm.mass(stale.massSession, "77")
        vm.save(stale)
        assertNull(vm.d.target)
        assertEquals("", vm.d.comment)
        assertEquals("1", vm.d.mass)
        fresh.emit(mapOf(first.id to 4000.toBigInteger()))
        runCurrent()
        repo.balances = { flow { throw IOException() } }
        vm.position(vm.s, SaleSource(first))
        assertNull(vm.s.stock)
        runCurrent()
        assertEquals(SaleLoad.STOCK_ERROR, vm.s.load)
        val failed = vm.s
        repo.balances = { flowOf(mapOf(first.id to 5000.toBigInteger())) }
        vm.retry(failed)
        vm.retry(failed)
        runCurrent()
        assertEquals(5000.toBigInteger(), vm.s.preview!!.availableGrams)
        assertEquals("1", vm.d.mass)
        assertTrue(calls.isEmpty())
    }

    @Test fun B03_missingKeyChangedLinksAndDisappearanceBlockWrites() = runTest(dispatcher) {
        val vm = form()
        vm.type("1")
        val stale = vm.s
        val another = target.copy(cycle = second.copy(seasonId = a.id))
        repo.stock.value = mapOf(first.id to 2000.toBigInteger())
        rows.value = listOf(source, another)
        runCurrent()
        assertEquals(setOf(first.id, second.id), repo.requests.last())
        assertEquals(SaleLoad.STOCK_ERROR, vm.s.load)
        assertNull(vm.s.stock)
        vm.save(vm.s)
        stock(3000)
        runCurrent()
        assertTrue(vm.s.canSave)
        for (replacement in listOf(first.copy(cropId = randomUUID()), first.copy(varietyId = null), null)) {
            rows.value = listOfNotNull(replacement?.let { source.copy(cycle = it) }, another)
            runCurrent()
            assertEquals(SaleSource(first), vm.d.target)
            assertNull(vm.s.preview!!.quote)
            vm.save(vm.s)
            vm.save(stale)
        }
        runCurrent()
        assertTrue(calls.isEmpty())
    }

    @Test fun B04_manualTextBeforeConversionAndOldKilogramSetter() = runTest(dispatcher) {
        val vm = form()
        vm.price(vm.s.session, "0,01")
        vm.unit(vm.s.massSession, MassUnit.TONNE)
        assertEquals("", vm.d.mass)
        for ((text, other) in listOf("0,0010" to MassUnit.KILOGRAM, "1,0" to MassUnit.TONNE)) {
            vm.mass(vm.s.massSession, text)
            val bad = vm.d
            vm.unit(vm.s.massSession, other)
            vm.save(vm.s)
            runCurrent()
            assertEquals(bad, vm.d)
            assertTrue(vm.s.showErrors)
            assertEquals(MassError.PRECISION, vm.s.preview!!.massError)
            assertTrue(calls.isEmpty())
            vm.mass(vm.s.massSession, if (other == MassUnit.KILOGRAM) "0.001" else "1")
            vm.unit(vm.s.massSession, other)
            assertEquals(if (other == MassUnit.KILOGRAM) "1" else "0,001", vm.d.mass)
        }
        vm.unit(vm.s.massSession, MassUnit.KILOGRAM)
        val old = vm.s.massSession
        vm.unit(old, MassUnit.TONNE)
        vm.unit(vm.s.massSession, MassUnit.KILOGRAM)
        vm.mass(old, "30")
        assertEquals("1", vm.d.mass)
        val expected = SaleInput(vm.d.id, first.id, Manual(1000), 1, today, "")
        vm.save(vm.s)
        runCurrent()
        assertEquals(Write(expected.id, null, expected, null, null), calls.single())
    }

    @Test fun B04_pricePrecisionOverflowAndClockAtClick() = runTest(dispatcher) {
        val vm = form()
        vm.mass(vm.s.massSession, "1")
        for ((text, error) in listOf("0" to SalePrice.Zero, "1,001" to SalePrice.Invalid(MoneyError.PRECISION),
            "92233720368547758,08" to SalePrice.Invalid(MoneyError.OVERFLOW))) {
            vm.price(vm.s.session, text)
            vm.save(vm.s)
            assertEquals(error, vm.s.preview!!.price)
            assertEquals(text, vm.d.price)
        }
        vm.price(vm.s.session, "1.25")
        assertTrue(vm.s.canSave)
        clock = clock.withZone(ZoneOffset.UTC)
        vm.save(vm.s)
        assertEquals(SaleDecision.FutureDate, vm.s.preview!!.decision)
        assertTrue(calls.isEmpty())
        vm.date(vm.s.session, today.minusYears(10))
        vm.save(vm.s)
        runCurrent()
        assertEquals(125L, calls.single().input!!.priceKopecksPerKg)
        assertEquals(today.minusYears(10), calls.single().input!!.date)
    }

    @Test fun B05_editReturnsOriginalOnceAndReportsShortage() = runTest(dispatcher) {
        val vm = form(SaleMode.EDIT)
        vm.mass(vm.s.massSession, "0,101")
        assertEquals(SaleDecision.InsufficientStock(first.id, 100000.toBigInteger(), 1000.toBigInteger()),
            vm.s.preview!!.decision)
        vm.save(vm.s)
        assertTrue(calls.isEmpty())
        vm.mass(vm.s.massSession, "0,1")
        val preview = vm.s.preview!!
        assertEquals(100000.toBigInteger(), preview.availableGrams)
        assertEquals(10000L, preview.quote!!.amountKopecks)
        assertEquals(mapOf(first.id to 0.toBigInteger()), preview.forecast)
        vm.save(vm.s)
        runCurrent()
        assertEquals(Write(sale.id, 7, SaleInput(sale.id, first.id, Manual(100000), 100, today, "До"),
            null, null), calls.single())
    }

    @Test fun B06_moveResetsAllAndKeepsExactOriginalAcrossUnits() = runTest(dispatcher) {
        repo.record.value = row.copy(entry = SaleVersion(sale.copy(weightGrams = 500), 7))
        stock(0, 400)
        val vm = form(SaleMode.EDIT)
        vm.unit(vm.s.massSession, MassUnit.KILOGRAM)
        assertEquals("0,5", vm.d.mass)
        vm.all(vm.s.massSession, true)
        move(vm)
        assertFalse(vm.d.all)
        assertEquals(setOf(first.id, second.id), repo.requests.last())
        vm.price(vm.s.session, "2")
        vm.comment(vm.s.session, "После")
        assertEquals(SaleDecision.InsufficientStock(second.id, 400.toBigInteger(), 100.toBigInteger()),
            vm.s.preview!!.decision)
        vm.save(vm.s)
        assertEquals("0,5", vm.d.mass)
        stock(0)
        runCurrent()
        vm.mass(vm.s.massSession, "0,50")
        vm.save(vm.s)
        assertEquals(MassError.PRECISION, vm.s.preview!!.massError)
        assertTrue(calls.isEmpty())
        vm.mass(vm.s.massSession, "0,5")
        assertEquals(mapOf(first.id to 500.toBigInteger(), second.id to 9500.toBigInteger()), vm.s.preview!!.forecast)
        vm.save(vm.s)
        runCurrent()
        assertEquals(SaleInput(sale.id, second.id, KeepOriginal, 200, today, "После"), calls.single().input)
        val moved = sale.copy(cycleId = second.id, weightGrams = 500, priceKopecksPerKg = 200, comment = "После")
        assertEquals(SaleOutcome.Completed(SaleOperation.UPDATED, sale.id, SaleSource(second), b.name,
            SaleRecord(SaleVersion(moved, 8), target).base()), vm.s.outcome)
    }
}
