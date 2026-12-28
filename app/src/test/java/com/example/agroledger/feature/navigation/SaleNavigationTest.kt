package com.example.agroledger.feature.navigation

import androidx.lifecycle.ViewModel
import androidx.navigation3.runtime.NavKey
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.feature.expense.*
import com.example.agroledger.feature.harvest.HarvestMode
import com.example.agroledger.feature.operation.OperationOutcome
import com.example.agroledger.feature.productioncycle.Overview
import com.example.agroledger.feature.productioncycle.Read
import com.example.agroledger.feature.sale.SaleMode
import com.example.agroledger.feature.sale.SaleOperation
import com.example.agroledger.feature.sale.SaleOutcome
import com.example.agroledger.feature.sale.SaleSource
import java.time.Instant
import java.time.LocalDate
import java.util.UUID.randomUUID
import org.junit.Assert.*
import org.junit.Test

class SaleNavigationTest {
    private val stack = mutableListOf<NavKey>(Home)
    private val nav = Navigator(stack)
    private val id = randomUUID()
    private val source = SaleSource(randomUUID(), randomUUID(), randomUUID(), null)
    private val created = SaleOutcome.Completed(SaleOperation.CREATED, id, source, "Осень")
    private val edit = SaleFormRoute(SaleMode.EDIT, id.toString())

    private fun attach() = EntryOwner(stack.last() as Visit, object : ViewModel() {}) { nav.pop(it) }
        .also(nav::attach)

    @Test fun canonicalSaleVisitsRejectStaleOwnerModelAndResult() {
        nav.select(nav.root, Section.Journal)
        val root = nav.root
        for (invalid in listOf("", "1-1-1-1-1", "BAD", "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA")) {
            nav.open(root, edit.copy(owner = invalid))
            assertEquals(1, stack.size)
        }
        val panel = Panel(source.season, JournalMode.EXPENSES)
        nav.show(root, panel)
        val start = SaleFormRoute(SaleMode.SEASON, source.season.toString())
        nav.open(root, start, panel)
        nav.open(root, start, panel)
        assertEquals(2, stack.size)
        val old = attach()
        val active = attach()
        val oldModel = requireNotNull(old.model)
        val activeModel = requireNotNull(active.model)
        nav.complete(old, oldModel, created.operation())
        nav.complete(active, oldModel, created.operation())
        assertNull(nav.notice)
        assertTrue(nav.active(active))
        nav.complete(active, activeModel, created.operation())
        val notice = nav.notice!!
        assertSame(nav.root, notice.source)
        assertEquals(Section.Journal, nav.root.section)
        assertEquals(edit, notice.route)
        nav.open(nav.root, notice.route)
        val editor = attach()
        nav.complete(active, activeModel, created.operation())
        assertTrue(nav.active(editor))
        nav.complete(editor, editor.model!!, created.copy(operation = SaleOperation.UPDATED).operation())
        val next = nav.notice!!
        nav.dismissNotice(notice)
        assertSame(next, nav.notice)
        nav.open(nav.root, next.route)
        assertNotEquals(editor.visit.id, (stack.last() as Visit).id)
    }

    @Test fun saleNeverUsesJournalKindOrFilterForEqualIds() {
        val saved = OperationOutcome.Saved(id, source.season, source.cycle, LocalDate.EPOCH, OperationOutcome.Kind.Expense)
        assertEquals(ExpenseRoute(ExpenseMode.EDIT, id.toString()), SaveNotice(nav.root, saved).route)
        assertEquals(HarvestRoute(HarvestMode.EDIT, id.toString()),
            SaveNotice(nav.root, saved.copy(kind = OperationOutcome.Kind.Harvest)).route)
        val sale = SaveNotice(nav.root, created.operation() as OperationOutcome.SaleSaved)
        assertEquals(edit, sale.route)
        assertNull(sale.reason(source.season, JournalState(mode = JournalMode.EXPENSES), randomUUID()))
        assertEquals(R.string.sale_saved_other, sale.reason(randomUUID()))
        assertEquals("Осень", (sale.saved as OperationOutcome.SaleSaved).sale.seasonName)
        assertNull(sale.searchReason("текст", JournalLabels("Р", "У", "П", "С"), null))
    }

    @Test fun saleExitAndDeletionReturnToCardWithoutNotice() {
        nav.open(nav.root, Details(source.cycle.toString()))
        val card = attach()
        for (outcome in listOf(SaleOutcome.Exit, created.copy(operation = SaleOperation.DELETED))) {
            nav.open(card, edit)
            val owner = attach()
            nav.complete(owner, owner.model!!, outcome.operation())
            assertNull(nav.notice)
            assertTrue(nav.active(card))
        }
    }

    @Test fun emptySeasonPermitsOnlySaleAfterBothReads() {
        val season = Season(source.season, "Весна", LocalDate.EPOCH, null,
            SeasonStatus.ACTIVE, null, Instant.EPOCH, Instant.EPOCH)
        val summary = Overview(Read(listOf(season), false), Read(season.id, false), Read(emptyList(), false))
        val journal = JournalState(season = season, expenses = Read(ExpenseList(emptyList()), false),
            harvests = Read(HarvestList(emptyList()), false))
        val menu = Panel(season.id, JournalMode.ALL)
        assertTrue(menu.valid(summary, journal))
        assertFalse(menu.localActions(summary, journal))
        assertFalse(menu.valid(summary.copy(selection = Read()), journal))
        assertFalse(menu.valid(summary.copy(positions = Read(loading = false, failed = true)), journal))
        assertFalse(menu.valid(summary, journal.copy(expenses = Read())))
        assertFalse(menu.valid(summary, journal.copy(mode = JournalMode.HARVEST)))
        assertFalse(menu.valid(summary, journal.copy(season = season.copy(id = randomUUID()))))
    }
}
