package com.example.agroledger.feature.expense

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.catalogCallback
import com.example.agroledger.data.repository.*
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.feature.navigation.*
import com.example.agroledger.feature.productioncycle.OverviewViewModel
import com.example.agroledger.feature.productioncycle.money
import com.example.agroledger.feature.season.displayText
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.AgroLedgerTheme
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class JournalLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val list = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)
    private val date = LocalDate.of(2028, 9, 20)
    private val cycle = UUID.randomUUID()
    private val season = UUID.randomUUID()
    private val name = "Сезон 2028"
    private val category = UUID.randomUUID()
    private val config = mutableStateOf(Triple(false, 360, 1f))
    private lateinit var readInsets: () -> List<Int>

    private fun fixture(
        large: Boolean, focus: State<Boolean>? = null, collision: Boolean = false,
        verify: (JournalViewModel) -> Unit,
    ) {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            AgroLedgerDatabase::class.java).addCallback(catalogCallback).build()
        val clock = Clock.systemUTC()
        val seasons = SeasonRepositoryImpl(db)
        val cycles = ProductionCycleRepositoryImpl(db) { clock }
        val store = object : SelectedSeasonStore {
            override val selectedSeasonId = flowOf(season)
            override suspend fun selectSeason(id: UUID) = error("unexpected")
        }
        val (crop, gala) = runBlocking {
            seasons.create(season, name, date.minusMonths(6), null, null)
            val id = CropRepositoryImpl(db).observeCrops().first().single { it.name == "Картофель" }.id
            val varieties = VarietyRepositoryImpl(db)
            val variety = varieties.observeVarieties(id).first().single { it.name == "Гала" }.id
            assertTrue(cycles.create(cycle, season, id, variety, 1500) is ProductionResult.Success)
            id to variety
        }
        val stamp = Instant.EPOCH
        val count = if (large) 150 else 5
        val variety = if (large) "Гала " + "северное поле ".repeat(7) else "Гала"
        val comment = "Земля ".repeat(110)
        val costs = ExpenseList(List(count) { i ->
            val item = Expense(UUID.randomUUID(), cycle, category, ExpenseType.PRODUCTION,
                if (large) Long.MAX_VALUE else 8000, LocalDate.of(2028, 5, 10).minusDays(i.toLong()),
                if (large) comment + "трактор" else "Топливо для посадки", stamp, stamp)
            ExpenseDetails(item, "Топливо", crop, "Картофель", gala, variety, season, name, SeasonStatus.ACTIVE)
        })
        val harvests = HarvestList(List(count) { i ->
            val item = Harvest(costs.items[i].expense.id, cycle, if (large) Long.MAX_VALUE else 350000,
                if (i == 0) date else date.minusDays(200L + i),
                if (large) comment + "мешки" else "Первый сбор", stamp, stamp)
            HarvestDetails(item, crop, "Картофель", gala, variety, season, name, SeasonStatus.ACTIVE)
        })
        val expenses = if (collision) {
            collisionExpenses(db, clock)
        } else {
            object : ExpenseRepository by ExpenseRepositoryImpl(db, { clock }) {
                override fun observeBySeason(seasonId: UUID) = flowOf(costs)
            }
        }
        val mass = object : HarvestRepository by HarvestRepositoryImpl(db, { clock }) {
            override fun observeBySeason(seasonId: UUID) = flowOf(harvests)
        }
        val overview = OverviewViewModel(seasons, store, cycles, expenses, mass)
        val journal = JournalViewModel(seasons, store, cycles, ExpenseCategoryRepositoryImpl(db),
            expenses, mass, SavedStateHandle())
        try {
            compose.waitUntil(15000) {
                overview.state.value.positions.data?.size == 1 && journal.state.value.rows.size == (if (collision) 4 + count else count * 2)
            }
            compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
            compose.setContent {
                val (dark, width, scale) = config.value
                val real = LocalWindowInfo.current
                val window = real.containerSize
                val info = remember(real) {
                    if (focus == null) real else object : WindowInfo by real {
                        override val isWindowFocused get() = focus.value
                    }
                }
                val density = Density(minOf(window.width / width.toFloat(), window.height / 760f), scale)
                CompositionLocalProvider(LocalDensity provides density, LocalWindowInfo provides info) {
                    AgroLedgerTheme(darkTheme = dark) {
                        val safe = WindowInsets.safeDrawing
                        val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
                        Box(Modifier.width(width.dp).height(760.dp).testTag("viewport")) {
                            key(config.value) {
                                RootShell(remember { Navigator(mutableStateListOf(Home), Section.Journal) },
                                    overview, journal)
                            }
                        }
                        SideEffect {
                            // Insets reach the window after composition. Sample at the same idle frame as the list.
                            readInsets = {
                                listOf(safe.getLeft(density, direction), safe.getTop(density),
                                    safe.getRight(density, direction), safe.getBottom(density))
                            }
                        }
                    }
                }
            }
            verify(journal)
        } finally {
            overview.viewModelScope.cancel()
            journal.viewModelScope.cancel()
            db.close()
        }
    }

    private fun touch(matcher: SemanticsMatcher) = compose.onNode(matcher).assertIsDisplayed().fetchSemanticsNode().also {
        val bounds = it.touchBoundsInRoot
        val min = with(it.layoutInfo.density) { 48.dp.roundToPx() }
        Log.i("UXI06", "touchNode=${it.id} bounds=$bounds min=$min matcher=${matcher.description}")
        assertTrue("$matcher $bounds min=$min", bounds.width >= min && bounds.height >= min)
    }

    @Test fun d05BothThemesMeasureCompleteInitialRowsInsideRootShell() = fixture(false) { vm ->
        for (dark in listOf(false, true)) {
            compose.runOnIdle { config.value = Triple(dark, 360, 1f) }
            val viewport = compose.onNodeWithTag("viewport").assertWidthIsEqualTo(360.dp)
                .assertHeightIsEqualTo(760.dp).fetchSemanticsNode()
            val density = viewport.layoutInfo.density
            assertEquals(1f, density.fontScale, 0f)
            val feed = compose.onNode(list).fetchSemanticsNode()
            val view = feed.boundsInWindow
            val bar = touch(hasText("Журнал") and isSelected()).boundsInWindow
            val rows = vm.state.value.rows.mapNotNull { row ->
                compose.onAllNodesWithTag(row.key).fetchSemanticsNodes().singleOrNull()
            }
            val full = rows.filter {
                val r = it.boundsInWindow
                r.top >= view.top && r.bottom <= view.bottom + 1 && r.height + 1 >= it.size.height &&
                    r.width + 1 >= it.size.width
            }
            val insets = compose.runOnIdle { readInsets() }
            assertTrue(insets[1] > 0 && insets[3] > 0)
            assertTrue(view.top >= viewport.boundsInWindow.top + insets[1] - 1)
            assertTrue(bar.bottom <= viewport.boundsInWindow.bottom - insets[3] + 1)
            Log.i("UXI06", "D05 dark=$dark density=$density box=${viewport.boundsInWindow} safeLTRB=$insets " +
                "view=$view tab=$bar full=${full.size} rows=${rows.map { it.boundsInWindow to it.size }}")
            assertEquals(0f, compose.runOnIdle { feed.config[SemanticsProperties.VerticalScrollAxisRange].value() }, 0f)
            assertTrue(view.bottom <= bar.top + 1)
            assertTrue(full.size >= 2)
            assertTrue(full[0].boundsInWindow.bottom <= full[1].boundsInWindow.top)
            val search = touch(hasText("Поиск операций") and hasSetTextAction())
            val filter = touch(hasText("Фильтры") and hasClickAction())
            assertTrue(search.boundsInWindow.bottom > filter.boundsInWindow.top)
            touch(hasText("Все") and isSelected())
            touch(hasText("+ Операция") and isEnabled())
            touch(hasText("Итоги выборки · 10 зап."))
            touch(hasTestTag(vm.state.value.rows[0].key) and hasText("Первый сбор") and hasText("0,35 т") and hasText("Картофель · Гала"))
            touch(hasTestTag(vm.state.value.rows[1].key) and hasText("Топливо для посадки") and hasText("80,00 BYN") and hasText("Топливо · Производственный"))
            assertTrue(compose.onNodeWithText(date.displayText()).fetchSemanticsNode()
                .config.contains(SemanticsProperties.Heading))
            val before = vm.state.value
            compose.onNodeWithText("Итоги выборки · 10 зап.").performClick()
            assertTrue(vm.state.value.expanded)
            assertSame(before.rows, vm.state.value.rows)
            compose.onNodeWithText("Итоги выборки · 10 зап.").performClick()
            assertEquals(before, vm.state.value)
        }
    }

    @Test fun delayedFilterFocusCannotCrossModeRoundTripOnTheSameButton() {
        val window = mutableStateOf(false)
        fixture(false, window) { vm ->
            val filter = compose.onNode(hasText("Фильтры") and hasClickAction())
            filter.performClick()
            compose.onNode(hasText("Отмена") and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(15000) { compose.runOnUiThread { compose.activity.hasWindowFocus() } }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB)
            val button = filter.fetchSemanticsNode().id
            compose.runOnIdle {
                vm.select(JournalMode.EXPENSES)
                vm.select(JournalMode.ALL)
            }
            assertEquals(button, filter.fetchSemanticsNode().id)
            val other = compose.onNodeWithText("+ Операция")
            other.performSemanticsAction(SemanticsActions.RequestFocus)
            other.assertIsFocused()
            compose.runOnIdle { window.value = true }
            compose.waitForIdle()
            filter.assertIsNotFocused()
            other.assertIsFocused()
        }
    }

    @Test fun threeHundredRowsLongValuesScaleThemesSearchAndIndependentDateChips() = fixture(true) { vm ->
        val total = Long.MAX_VALUE.toBigInteger() * 150.toBigInteger()
        val start = date.minusDays(400)
        val feed = compose.onNode(list)
        for (dark in listOf(false, true)) for ((width, scale) in listOf(360 to 1.5f, 360 to 2f, 320 to 2f)) {
            compose.runOnIdle {
                vm.search("")
                vm.edit()
                vm.change(ExpenseFilter(season, from = start, to = date))
                vm.apply()
                config.value = Triple(dark, width, scale)
            }
            compose.onNodeWithTag("viewport").assertWidthIsEqualTo(width.dp)
            for (bound in listOf("С " + start.displayText(), "По " + date.displayText())) {
                val chip = hasContentDescription("Снять фильтр $bound")
                compose.onNode(chip).performScrollTo()
                touch(chip)
                compose.onNode(chip).performClick()
                assertNull(vm.state.value.applied.from)
                assertEquals(if (bound.startsWith("С ")) date else null, vm.state.value.applied.to)
            }
            assertEquals(300, vm.state.value.rows.distinctBy { it.key }.size)
            for (text in listOf("Итоги выборки · 300 зап.", "Всего урожая: " + formatMass(total),
                "Всего расходов: " + money(total))) {
                compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            }
            val row = vm.state.value.rows.last()
            feed.performScrollToIndex(301 + vm.state.value.rows.distinctBy { it.date }.size)
            compose.onNodeWithTag(row.key).assertIsDisplayed().assert(hasText(formatMass(Long.MAX_VALUE)))
            feed.performScrollToIndex(0)
            val search = hasText("Поиск операций") and hasSetTextAction()
            compose.onNode(search).performScrollTo().performTextReplacement("ТРАКТОР")
            compose.waitForIdle()
            val state = vm.state.value
            assertEquals(150, state.rows.size)
            assertEquals(total, state.expenses.data!!.totals.totalKopecks)
            assertEquals(0.toBigInteger(), state.harvests.data!!.totalGrams)
            feed.performScrollToIndex(301)
            compose.onNodeWithTag(state.rows.last().key).assertIsDisplayed().assert(hasText(money(Long.MAX_VALUE.toBigInteger())))
            Log.i("UXI06", "large dark=$dark width=$width scale=$scale last=OK exact=OK chips=OK")
        }
    }

    private fun collisionExpenses(db: AgroLedgerDatabase, clock: Clock): ExpenseRepository = runBlocking {
        val categories = ExpenseCategoryRepositoryImpl(db)
        val other = categories.observeCategories().first().first().id
        assertTrue(categories.create(category, "Производственный") is CategoryResult.Success)
        val today = Clock.fixed(date.atStartOfDay(clock.zone).toInstant(), clock.zone)
        val expenses = ExpenseRepositoryImpl(db) { today }
        suspend fun add(id: UUID, type: ExpenseType, amount: Long, note: String) {
            val input = ExpenseInput(UUID.randomUUID(), cycle, id, type, amount, date, note)
            assertTrue(expenses.create(input) is ExpenseResult.Success)
        }
        add(category, ExpenseType.PRODUCTION, 100, "Поле один")
        add(category, ExpenseType.SELLING, 200, "Поле два")
        add(other, ExpenseType.PRODUCTION, 400, "Поле три")
        add(category, ExpenseType.PRODUCTION, 800, "Сад")
        expenses
    }

    @Test fun matchingCategoryAndTypeHaveDistinctWrappedChipsAndExactResults() =
        fixture(false, collision = true) { vm ->
            val filter = ExpenseFilter(season, cycle, category, ExpenseType.PRODUCTION, date, date)
            val labels = listOf("Категория: Производственный", "Тип: Производственный")
            val duplicates = mutableListOf<Boolean>()
            for (dark in listOf(false, true)) {
                for ((i, label) in labels.withIndex()) {
                    compose.runOnIdle {
                        vm.select(JournalMode.EXPENSES)
                        vm.search("поле")
                        vm.edit()
                        vm.change(filter)
                        vm.apply()
                        config.value = Triple(dark, 320, 2f)
                    }
                    compose.onNodeWithTag("viewport").assertWidthIsEqualTo(320.dp)
                    assertEquals(100L.toBigInteger(), vm.state.value.expenses.data!!.totals.totalKopecks)
                    val ambiguous = compose.onAllNodesWithContentDescription("Снять фильтр Производственный")
                        .fetchSemanticsNodes().size
                    val repeated = compose.onAllNodesWithText("Производственный ×").fetchSemanticsNodes().size
                    Log.i("UXRV", "F03 dark=$dark duplicateNames=$ambiguous duplicateLabels=$repeated")
                    if (ambiguous > 1 || repeated > 1) {
                        duplicates += dark
                        break
                    }
                    for (name in labels) {
                        val chip = hasContentDescription("Снять фильтр $name") and hasText("$name ×")
                        compose.onNode(chip).performScrollTo()
                        val node = touch(chip)
                        assertTrue(node.size.height > with(node.layoutInfo.density) { 48.dp.roundToPx() })
                        assertTrue(node.boundsInRoot.width + 1 >= node.size.width)
                        assertTrue(node.boundsInRoot.height + 1 >= node.size.height)
                    }
                    compose.onNodeWithContentDescription("Снять фильтр $label").performScrollTo().performClick()
                    compose.waitForIdle()
                    val state = vm.state.value
                    val expected = if (i == 0) setOf(100L, 400L) else setOf(100L, 200L)
                    assertEquals(if (i == 0) filter.copy(category = null) else filter.copy(type = null), state.applied)
                    assertEquals("поле", state.query)
                    assertEquals(expected, state.rows.map { (it as JournalRow.Cost).row.expense.amountKopecks }.toSet())
                    assertEquals(2, state.rows.size)
                    assertEquals(expected.sum().toBigInteger(), state.expenses.data!!.totals.totalKopecks)
                    compose.onNodeWithContentDescription("Снять фильтр ${labels[1 - i]}").assertExists()
                    val total = "Всего расходов: " + money(expected.sum().toBigInteger())
                    compose.onNode(list).performScrollToNode(hasText(total))
                    compose.onNodeWithText(total).assertIsDisplayed()
                    Log.i("UXRV", "F03 dark=$dark removed=$label result=$total")
                    compose.onNode(list).performScrollToIndex(0)
                }
            }
            assertTrue("Ambiguous chips in dark=$duplicates", duplicates.isEmpty())
        }
}
