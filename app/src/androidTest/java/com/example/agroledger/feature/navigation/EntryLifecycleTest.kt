package com.example.agroledger.feature.navigation

import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.example.agroledger.feature.expense.ExpenseMode
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class EntryLifecycleTest {
    @get:Rule val compose = createComposeRule()

    private class Probe : ViewModel() {
        var cleared = false
        override fun onCleared() { cleared = true }
    }

    @Test
    fun rootSurvivesTabsAndPopWhileEachVisitOwnsOneStore() {
        val restore = StateRestorationTester(compose)
        val route = ExpenseRoute(ExpenseMode.SEASON, UUID.randomUUID().toString())
        lateinit var stack: NavBackStack<NavKey>
        lateinit var root: Probe
        lateinit var form: Probe
        lateinit var select: (String) -> Unit
        lateinit var change: (String) -> Unit
        restore.setContent {
            stack = rememberNavBackStack(Home)
            NavDisplay(
                backStack = stack,
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
                entryProvider = entryProvider {
                    entry<Home> {
                        val vm = viewModel { Probe() }
                        var tab by rememberSaveable { mutableStateOf("overview") }
                        val holder = rememberSaveableStateHolder()
                        SideEffect { root = vm; select = { tab = it } }
                        holder.SaveableStateProvider(tab) {
                            var value by rememberSaveable { mutableStateOf("start") }
                            SideEffect { change = { value = it } }
                            Text("$tab/$value")
                        }
                    }
                    entry<Visit>(clazzContentKey = { it.id }) { visit ->
                        val vm = viewModel { Probe() }
                        SideEffect { form = vm }
                        Text(visit.id)
                    }
                },
            )
        }
        compose.waitForIdle()
        val initial = root
        compose.runOnIdle { select("journal") }
        compose.runOnIdle { change("filtered") }
        compose.runOnIdle { select("crops") }
        compose.onNodeWithText("crops/start").assertIsDisplayed()
        compose.runOnIdle { select("journal") }
        compose.onNodeWithText("journal/filtered").assertIsDisplayed()
        val visit = Visit(route)
        compose.runOnIdle {
            assertEquals(1, stack.size)
            assertSame(initial, root)
            stack.add(visit)
        }
        compose.onNodeWithText(visit.id).assertIsDisplayed()
        val first = form
        assertNotSame(initial, first)
        assertFalse(initial.cleared)
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText(visit.id).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(visit, stack.last())
            stack.removeAt(stack.lastIndex)
        }
        compose.onNodeWithText("journal/filtered").assertIsDisplayed()
        val retained = root
        val second = Visit(route)
        compose.runOnIdle {
            assertTrue(first.cleared)
            stack.add(second)
        }
        compose.onNodeWithText(second.id).assertIsDisplayed()
        val reopened = form
        assertNotSame(first, reopened)
        compose.runOnIdle { stack.removeAt(stack.lastIndex) }
        compose.onNodeWithText("journal/filtered").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(reopened.cleared)
            assertSame(retained, root)
            assertFalse(root.cleared)
        }
    }
}
