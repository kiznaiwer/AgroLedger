package com.example.agroledger.feature.navigation

import androidx.lifecycle.ViewModel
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
}
