package com.example.agroledger.feature.navigation

import androidx.lifecycle.ViewModel
import androidx.navigation3.runtime.NavKey
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.SaleRecord
import com.example.agroledger.domain.repository.Sales
import com.example.agroledger.domain.repository.SaleVersion
import com.example.agroledger.feature.expense.*
import com.example.agroledger.feature.harvest.HarvestMode
import com.example.agroledger.feature.operation.OperationOutcome
import com.example.agroledger.feature.productioncycle.Overview
import com.example.agroledger.feature.productioncycle.Read
import com.example.agroledger.feature.sale.SaleMode
import com.example.agroledger.feature.sale.SaleOperation
import com.example.agroledger.feature.sale.SaleOutcome
import com.example.agroledger.feature.sale.SaleSource
import com.example.agroledger.feature.sale.base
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

    @Test fun equalIdsUseTypedEditRoutesAndSeasonCycleModePriority() {
        val season = Season(source.season, "Осень", LocalDate.EPOCH, null,
            SeasonStatus.ACTIVE, null, Instant.EPOCH, Instant.EPOCH)
        val cycle = ProductionCycle(source.cycle, season.id, source.crop, null, 1, null, Instant.EPOCH, Instant.EPOCH)
        val position = ProductionCycleDetails(cycle, "Лук", null, season.name, season.status)
        val cost = Expense(id, cycle.id, randomUUID(), ExpenseType.PRODUCTION, 100, LocalDate.EPOCH,
            null, Instant.EPOCH, Instant.EPOCH)
        val collection = Harvest(id, cycle.id, 1000, cost.date, null, Instant.EPOCH, Instant.EPOCH)
        val sold = Sale(id, cycle.id, 1000, 100, cost.date, null, Instant.EPOCH, Instant.EPOCH)
        val expenseRow = JournalRow.Cost(ExpenseDetails(cost, "Услуги", source.crop, "Лук", null, null,
            season.id, season.name, season.status))
        val harvestRow = JournalRow.Collection(HarvestDetails(collection, source.crop, "Лук", null, null,
            season.id, season.name, season.status))
        val saleRow = JournalRow.Sold(SaleRecord(SaleVersion(sold, 1), position))
        val saved = OperationOutcome.Saved(id, source.season, source.cycle, LocalDate.EPOCH, OperationOutcome.Kind.Expense)
        assertEquals(ExpenseRoute(ExpenseMode.EDIT, id.toString()), SaveNotice(nav.root, saved).route)
        assertEquals(HarvestRoute(HarvestMode.EDIT, id.toString()),
            SaveNotice(nav.root, saved.copy(kind = OperationOutcome.Kind.Harvest)).route)
        val sale = SaveNotice(nav.root, created.operation() as OperationOutcome.SaleSaved)
        assertEquals(edit, sale.route)
        val expense = SaveNotice(nav.root, saved)
        val harvest = SaveNotice(nav.root, saved.copy(kind = OperationOutcome.Kind.Harvest))
        assertEquals(expense.route, expenseRow.editRoute())
        assertEquals(harvest.route, harvestRow.editRoute())
        assertEquals(edit, saleRow.editRoute())
        val state = JournalState(season = season, mode = JournalMode.EXPENSES)
        for ((notice, mode) in listOf(expense to JournalMode.EXPENSES, harvest to JournalMode.HARVEST,
            sale to JournalMode.SALES)) {
            for (current in JournalMode.entries) {
                val expected = R.string.op_mode.takeUnless { current == JournalMode.ALL || current == mode }
                assertEquals(expected, notice.reason(season.id, state.copy(mode = current)))
            }
            val hidden = state.copy(mode = if (notice === sale) JournalMode.HARVEST else JournalMode.SALES)
            assertEquals(R.string.op_other_cycle, notice.reason(season.id, hidden, randomUUID()))
            assertEquals(if (notice === sale) R.string.sale_saved_other else R.string.op_other_season,
                notice.reason(randomUUID(), hidden, randomUUID()))
        }
        val conditions = ExpenseFilter(season.id, randomUUID(), randomUUID(), ExpenseType.SELLING,
            from = LocalDate.EPOCH.plusDays(2))
        assertEquals(R.string.op_filtered,
            sale.reason(season.id, state.copy(mode = JournalMode.SALES, filter = conditions, query = "нет")))
        assertNull(sale.reason(null, state))
        assertNull(sale.reason(season.id, state.copy(season = season.copy(id = randomUUID()))))
        assertEquals(R.string.op_mode, sale.reason(season.id, state.copy(filter = conditions)))
        val history = JournalState(fixed = position, mode = JournalMode.EXPENSES)
        assertEquals(R.string.op_mode, sale.reason(season.id, history, cycle.id))
        assertEquals(R.string.op_other_cycle, sale.reason(season.id, history, randomUUID()))
        assertNull(sale.reason(season.id, cycle = randomUUID()))
        assertEquals(R.string.sale_saved_other, sale.reason(randomUUID()))
        assertEquals("Осень", (sale.saved as OperationOutcome.SaleSaved).sale.seasonName)
        val labels = JournalLabels("Р", "У", "П", "С", "Продажа")
        val verified = SaveNotice(nav.root, OperationOutcome.SaleSaved(created.copy(base = saleRow.row.base())))
        val query = state.copy(mode = JournalMode.SALES, query = "текст")
        assertNull(verified.rowReason(query, labels, expenseRow))
        assertNull(verified.rowReason(query, labels, harvestRow))
        assertEquals(R.string.journal_outside_search, verified.rowReason(query, labels, saleRow))
        assertNull(sale.rowReason(query, labels, saleRow))
        assertNull(sale.searchReason("текст", labels, null))
        assertNull(expense.searchReason("текст", labels, saleRow))
        assertNull(harvest.searchReason("текст", labels, saleRow))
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
            harvests = Read(HarvestList(emptyList()), false),
            sales = Read(Sales(emptyList(), SaleTotals.calculate(emptyList())), false))
        val menu = Panel(season.id, JournalMode.ALL)
        assertTrue(menu.valid(summary, journal))
        assertFalse(menu.localActions(summary, journal))
        assertFalse(menu.valid(summary.copy(selection = Read()), journal))
        assertFalse(menu.valid(summary.copy(positions = Read(loading = false, failed = true)), journal))
        assertFalse(menu.valid(summary, journal.copy(expenses = Read())))
        assertFalse(menu.valid(summary, journal.copy(sales = Read())))
        assertFalse(menu.valid(summary, journal.copy(mode = JournalMode.HARVEST)))
        assertFalse(menu.valid(summary, journal.copy(season = season.copy(id = randomUUID()))))
    }
}
