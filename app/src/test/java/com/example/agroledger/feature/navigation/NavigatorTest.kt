package com.example.agroledger.feature.navigation

import com.example.agroledger.feature.operation.OperationOutcome
import androidx.lifecycle.ViewModel
import com.example.agroledger.feature.harvest.HarvestMode
import androidx.navigation3.runtime.NavKey
import com.example.agroledger.feature.expense.ExpenseMode
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class NavigatorTest {
    private val stack = mutableListOf<NavKey>(Home)
    private val nav = Navigator(stack)
    private val route = ExpenseRoute(ExpenseMode.SEASON, UUID.randomUUID().toString())

    @Test fun tabsAndOldSheetCannotReplayAfterReturningToSameRoot() {
        val first = nav.root
        nav.select(first, Section.Overview)
        assertSame(first, nav.root)
        nav.select(first, Section.Journal)
        nav.select(nav.root, Section.Overview)
        nav.open(first, Seasons)
        nav.select(first, Section.Crops)
        assertEquals(Section.Overview, nav.root.section)
        assertEquals(listOf(Home), stack)
        val current = nav.root
        val old = Panel()
        nav.show(current, old)
        nav.select(current, Section.Journal)
        assertSame(current, nav.root)
        assertTrue(nav.dismiss(current, old))
        val next = Panel()
        nav.show(current, next)
        nav.open(current, Seasons, old)
        assertFalse(nav.dismiss(current, old))
        assertSame(next, nav.panel)
        nav.open(current, Catalog, next)
        nav.open(current, Catalog, next)
        assertEquals(2, stack.size)
        assertSame(Catalog, (stack.last() as Visit).route)
    }

    @Test fun successRequiresCurrentVisitAndModelAndOnlyPopsOnce() {
        nav.select(nav.root, Section.Journal)
        val origin = nav.root
        nav.open(origin, route)
        val first = EntryOwner(stack.last() as Visit, object : ViewModel() {}) { nav.pop(it) }
        nav.attach(first)
        val replacement = EntryOwner(first.visit, object : ViewModel() {}) { nav.pop(it) }
        nav.attach(replacement)
        nav.detach(first)
        nav.pop(first, first.model)
        nav.pop(replacement, first.model)
        assertSame(first.visit, stack.last())
        nav.pop(replacement, replacement.model)
        assertEquals(Section.Journal, nav.root.section)
        nav.open(origin, route)
        assertEquals(1, stack.size)
        nav.open(nav.root, route)
        val next = EntryOwner(stack.last() as Visit, object : ViewModel() {}) { nav.pop(it) }
        nav.attach(next)
        nav.pop(replacement, replacement.model)
        nav.back(first.visit)
        replacement.back()
        assertTrue(nav.active(next))
        nav.back(next.visit)
        assertEquals(1, stack.size)
    }

    @Test fun backRechecksGuardAtCommitAndCannotCrossAnOwnerChange() {
        nav.open(nav.root, Seasons)
        var writing = false
        val entry = EntryOwner(stack.last() as Visit, null) { if (!writing) nav.pop(it) }
        nav.attach(entry)
        val commit = { nav.back(entry.visit) }
        writing = true
        commit()
        assertTrue(nav.active(entry))
        writing = false
        commit()
        nav.open(nav.root, Seasons)
        commit()
        assertEquals(2, stack.size)
        nav.dispose()
        assertFalse(nav.activeVisit(stack.last() as Visit))
    }

    @Test fun typedSuccessBelongsToExactSourceOnceEvenWhenIdsAreReused() {
        val id = UUID.randomUUID()
        val season = UUID.randomUUID()
        val saved = OperationOutcome.Saved(id, season, UUID.randomUUID(), java.time.LocalDate.now(),
            OperationOutcome.Kind.Expense)
        fun enter(): EntryOwner {
            val entry = EntryOwner(stack.last() as Visit, object : ViewModel() {}) { nav.pop(it) }
            nav.attach(entry)
            return entry
        }
        nav.select(nav.root, Section.Journal)
        nav.open(nav.root, route)
        val first = enter()
        nav.complete(first, first.model!!, saved)
        val result = nav.notice!!
        assertSame(nav.root, result.source)
        assertEquals(ExpenseRoute(ExpenseMode.EDIT, id.toString()), result.route)
        nav.complete(first, first.model, saved)
        assertSame(result, nav.notice)
        nav.open(nav.root, result.route)
        assertNull(nav.notice)
        val second = enter()
        nav.complete(second, second.model!!, OperationOutcome.Deleted)
        assertNull(nav.notice)
        nav.open(nav.root, Details(saved.cycle.toString()))
        val card = enter()
        nav.open(card, HarvestRoute(HarvestMode.CYCLE, saved.cycle.toString()))
        val harvest = enter()
        nav.complete(harvest, harvest.model!!, saved.copy(kind = OperationOutcome.Kind.Harvest))
        nav.dismissNotice(result)
        val next = nav.notice!!
        assertSame(card.visit, next.source)
        assertEquals(HarvestRoute(HarvestMode.EDIT, id.toString()), next.route)
        nav.open(card, next.route)
        val edit = enter()
        nav.complete(edit, edit.model!!, OperationOutcome.Exit)
        assertNull(nav.notice)
        assertSame(card.visit, stack.last())
    }
}
