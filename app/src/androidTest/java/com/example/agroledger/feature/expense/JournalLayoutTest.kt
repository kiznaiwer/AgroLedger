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
import com.example.agroledger.feature.analytics.AnalyticsViewModel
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
        large: Boolean, focus: State<Boolean>? = null, collision: Boolean = false, home: Boolean = false,
        names: Boolean = false, withSales: Boolean = false, verify: (JournalViewModel) -> Unit,
    ) {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            AgroLedgerDatabase::class.java).addCallback(catalogCallback).build()
        val clock = if (home) Clock.fixed(Instant.parse("2028-12-01T10:00:00Z"), java.time.ZoneOffset.UTC)
            else Clock.systemUTC()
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
            if (home) {
                val carrot = CropRepositoryImpl(db).observeCrops().first().single { it.name == "Морковь" }.id
                assertTrue(cycles.create(UUID.randomUUID(), season, carrot, null, 800) is ProductionResult.Success)
            }
            if (names) {
                val special = UUID.randomUUID()
                assertTrue(CropRepositoryImpl(db).create(special, "Все культуры") is ProductionResult.Success)
                for (title in listOf("Без сорта", "Все сорта")) {
                    assertTrue(varieties.create(UUID.randomUUID(), special, title) is ProductionResult.Success)
                }
            }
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
        val analytics = AnalyticsViewModel(seasons, store, CropRepositoryImpl(db), VarietyRepositoryImpl(db),
            cycles, expenses, mass, SavedStateHandle())
        val realSales = SaleRepositoryImpl(db) { clock }
        val sales = if (!withSales) realSales else object : SaleRepository by realSales {
            override fun observeBySeason(seasonId: UUID): Flow<Sales> {
                check(seasonId == season)
                val position = ProductionCycleDetails(ProductionCycle(cycle, season, crop, gala, 1500, null,
                    stamp, stamp), "Картофель", variety, name, SeasonStatus.ACTIVE)
                fun record(grams: Long, price: Long, day: LocalDate) = SaleRecord(SaleVersion(
                    Sale(UUID.randomUUID(), cycle, grams, price, day, "Оптовая партия", stamp, stamp), 1), position)
                val records = listOf(record(Long.MAX_VALUE, 1000, date), record(1000, Long.MAX_VALUE - 1, date.minusDays(1)))
                return flowOf(Sales(records, SaleTotals.calculate(records.map { it.entry.sale })))
            }
        }
        val overviewSales = if (!home) sales else object : SaleRepository by sales {
            override fun observeStock(cycleIds: Set<UUID>) = flowOf(cycleIds.associateWith {
                if (it == cycle) harvests.totalGrams else java.math.BigInteger.ZERO
            })
        }
        val overview = OverviewViewModel(seasons, store, cycles, expenses, mass, overviewSales)
        val journal = JournalViewModel(seasons, store, cycles, ExpenseCategoryRepositoryImpl(db),
            expenses, mass, sales, SavedStateHandle())
        try {
            compose.waitUntil(15000) {
                overview.state.value.positions.data?.size == (if (home) 2 else 1) &&
                    (!home || overview.state.value.latest?.size == 3) && journal.state.value.rows.size ==
                        (if (collision) 4 + count else count * 2) + (if (withSales) 2 else 0)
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
                                RootShell(remember { Navigator(mutableStateListOf(Home), if (home) Section.Overview else Section.Journal) },
                                    overview, journal) { analytics }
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
            analytics.viewModelScope.cancel()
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

    @Test fun analyticsNamesWrapAndStayReachableAt320dpDoubleScale() = fixture(false, names = true) {
        val crop = "Культура из справочника «Все культуры»"
        val variety = "Сорт из справочника «Без сорта»"
        val all = "Сорт из справочника «Все сорта»"
        fun verify(text: String, click: Boolean = true, wrap: Boolean = false) {
            val match = if (click) hasText(text) and hasClickAction() else hasText(text)
            compose.waitUntil(15000) { compose.onAllNodes(match).fetchSemanticsNodes().size == 1 }
            val action = compose.onNode(match).performScrollTo().assertIsDisplayed()
            val node = action.fetchSemanticsNode()
            val density = node.layoutInfo.density
            val bounds = node.touchBoundsInRoot
            val min = with(density) { 48.dp.roundToPx() }
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            val label = compose.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }.fetchSemanticsNode()
            val layout = layouts.single()
            Log.i("UXRV01", "dark=${config.value.first} text=$text touch=$bounds min=$min " +
                "density=$density lines=${layout.lineCount} visible=${label.boundsInWindow} size=${label.size}")
            assertEquals(2f, layout.layoutInput.density.fontScale, 0.001f)
            assertTrue(label.size.width <= with(density) { 320.dp.roundToPx() })
            if (click) assertTrue(bounds.width >= min && bounds.height >= min)
            if (wrap) assertTrue(layout.lineCount > 1)
            assertFalse(layout.hasVisualOverflow)
            assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
            for (line in 0 until layout.lineCount) assertFalse(layout.isLineEllipsized(line))
            assertTrue(label.boundsInWindow.width + 1 >= label.size.width)
            assertTrue(label.boundsInWindow.height + 1 >= label.size.height)
        }
        fun press(text: String) = compose.onNode(hasText(text) and hasClickAction())
            .performScrollTo().performClick()
        for (dark in listOf(false, true)) {
            compose.runOnIdle { config.value = Triple(dark, 320, 2f) }
            compose.onNodeWithTag("viewport").assertWidthIsEqualTo(320.dp)
            compose.onNodeWithText("Аналитика").performClick()
            val settings = "Параметры отчёта"
            compose.waitUntil(15000) { compose.onAllNodesWithText(settings).fetchSemanticsNodes().isNotEmpty() }
            press(settings)
            press("Культура: Все культуры")
            verify("Все культуры")
            verify(crop, wrap = true)
            press(crop)
            verify(crop, wrap = true)
            verify("Сорт: Все сорта")
            press("Сорт: Все сорта")
            verify("Без сорта")
            verify("Все сорта")
            verify(all, wrap = true)
            verify(variety, wrap = true)
            press(variety)
            verify(variety, wrap = true)
            press("Применить")
            verify("$crop · $variety", click = false, wrap = true)
            press(settings)
            press(crop)
            press("Все культуры")
            press("Применить")
            verify("Все культуры · Все сорта", click = false)
        }
    }

    @Test fun overviewD05InitialFullOperationWithInsetsAndFourTabs() = fixture(false, home = true) { vm ->
        for (dark in listOf(false, true)) {
            compose.runOnIdle { config.value = Triple(dark, 360, 1f) }
            val viewport = compose.onNodeWithTag("viewport").assertWidthIsEqualTo(360.dp)
                .assertHeightIsEqualTo(760.dp).fetchSemanticsNode()
            val density = viewport.layoutInfo.density
            val feed = compose.onNode(list).fetchSemanticsNode()
            val view = feed.boundsInWindow
            val bar = touch(hasText("Обзор") and isSelected()).boundsInWindow
            val insets = compose.runOnIdle { readInsets() }
            val offset = compose.runOnIdle { feed.config[SemanticsProperties.VerticalScrollAxisRange].value() }
            assertEquals(1f, density.fontScale, 0f)
            assertEquals(0f, offset, 0f)
            assertTrue(insets[1] > 0 && insets[3] > 0)
            assertTrue(view.top >= viewport.boundsInWindow.top + insets[1] - 1)
            assertTrue(bar.bottom <= viewport.boundsInWindow.bottom - insets[3] + 1)
            assertTrue(view.bottom <= bar.top + 1)
            val rows = vm.state.value.rows
            assertEquals(10, rows.size)
            compose.onNodeWithText("Позиции: 2").assertIsDisplayed()
            compose.onNodeWithText("0,23 га").assertIsDisplayed()
            compose.onNode(hasText("1,75 т") and hasAnyAncestor(hasTestTag("metric:Собрано"))).assertIsDisplayed()
            val first = touch(hasTestTag(rows.first().key) and hasText("Первый сбор") and hasText("0,35 т"))
            val shown = first.boundsInWindow
            val top = first.positionInWindow
            Log.i("UXI07", "F02 dark=$dark density=$density box=${viewport.boundsInWindow} safeLTRB=$insets " +
                "view=$view tab=$bar offset=$offset first=$top size=${first.size} visible=$shown")
            assertTrue(shown.top >= view.top && shown.bottom <= view.bottom + 1)
            assertTrue(shown.height + 1 >= first.size.height && shown.width + 1 >= first.size.width)
            compose.onNode(list).performScrollToNode(hasText("Весь журнал"))
            touch(hasText("Весь журнал"))
            touch(hasTestTag(rows[2].key))
            compose.onNodeWithTag(rows[3].key).assertDoesNotExist()
        }
    }

    @Test fun overviewFullPrecisionAtLargeFontsAndNarrowWidth() = fixture(true, home = true) { vm ->
        val total = Long.MAX_VALUE.toBigInteger() * 150.toBigInteger()
        for ((width, scale) in listOf(360 to 1.5f, 360 to 2f, 320 to 2f)) {
            compose.runOnIdle { config.value = Triple(true, width, scale) }
            val feed = compose.onNode(list)
            for ((label, value) in listOf("Расходы сезона" to money(total), "Собрано" to formatMass(total))) {
                val match = (hasContentDescription(value) or hasText(value)) and hasAnyAncestor(hasTestTag("metric:$label"))
                val target = compose.onNode(match).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
                Log.i("UXI07", "large $width $scale $value ${target.boundsInWindow}")
            }
            feed.performScrollToNode(hasTestTag(vm.state.value.rows.first().key))
            compose.onNodeWithTag(vm.state.value.rows.first().key).assertIsDisplayed()
            feed.performScrollToNode(hasText("Весь журнал"))
            touch(hasText("Весь журнал"))
            compose.onNodeWithText("Аналитика").performClick()
            fun reportValue(value: String) {
                val match = hasContentDescription(value) or hasText(value)
                compose.waitUntil(15000) { compose.onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
                val node = compose.onAllNodes(match)[0].performScrollTo().assertIsDisplayed().fetchSemanticsNode()
                val tab = touch(hasText("Культуры")).boundsInWindow
                val rect = node.boundsInWindow
                Log.i("UXI07", "report $width $scale $value $rect tab=$tab")
                assertTrue(rect.height + 1 >= node.size.height && rect.bottom <= tab.top + 1)
            }
            reportValue(money(total))
            compose.onNodeWithText("Производство").performScrollTo().performClick()
            reportValue(formatMass(total))
            compose.onNodeWithText("0,23 га").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Финансы").performScrollTo().performClick()
            reportValue(money(total))
        }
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

    @Test fun salesWrapAt320dpDoubleScaleWithExactTotalsAndEditTarget() = fixture(false, withSales = true) { vm ->
        val feed = compose.onNode(list)
        val max = Long.MAX_VALUE.toBigInteger()
        fun complete(field: String, index: Int?, value: String, wrap: Boolean = false) {
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            val node = compose.onNodeWithText(value, useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }.fetchSemanticsNode()
            val layout = layouts.single()
            val lines = (0 until layout.lineCount).joinToString { line ->
                "${layout.getLineStart(line)}..${layout.getLineEnd(line)} " +
                    "(${layout.getLineLeft(line)},${layout.getLineTop(line)}," +
                    "${layout.getLineRight(line)},${layout.getLineBottom(line)})"
            }
            val info = "dark=${config.value.first} index=$index field=$field value=$value " +
                "size=${layout.size} multiParagraph=${layout.multiParagraph.width} x ${layout.multiParagraph.height} constraints=${layout.layoutInput.constraints} " +
                "didOverflowWidth=${layout.didOverflowWidth} didOverflowHeight=${layout.didOverflowHeight} " +
                "lineCount=${layout.lineCount} lines=[$lines] node=${node.boundsInWindow} size=${node.size}"
            if (field == "mass" || field == "price") Log.i("FR05A08RV02", info)
            assertEquals(info, 2f, layout.layoutInput.density.fontScale, 0.001f)
            if (wrap) assertTrue(info, layout.lineCount > 1)
            assertFalse(info, layout.hasVisualOverflow)
            assertEquals(info, value.length, layout.getLineEnd(layout.lineCount - 1))
            for (line in 0 until layout.lineCount) assertFalse(info, layout.isLineEllipsized(line))
            assertTrue(info, node.boundsInWindow.width + 1 >= node.size.width)
            assertTrue(info, node.boundsInWindow.height + 1 >= node.size.height)
        }
        for (dark in listOf(false, true)) {
            compose.runOnIdle {
                vm.select(JournalMode.SALES)
                config.value = Triple(dark, 320, 2f)
            }
            compose.onNodeWithTag("viewport").assertWidthIsEqualTo(320.dp)
            feed.performScrollToIndex(1)
            complete("sold", null, "Продано: " + formatMass(max + 1000.toBigInteger()), wrap = true)
            complete("revenue", null, "Выручка: " + money(max + max - 1.toBigInteger()), wrap = true)
            val rows = vm.state.value.rows
            assertEquals(2, rows.size)
            for ((index, row) in rows.withIndex()) {
                feed.performScrollToIndex(3 + 2 * index)
                val tag = hasTestTag(row.key)
                val sale = (row as JournalRow.Sold).row.entry.sale
                val amount = money(sale.amountKopecks.toBigInteger())
                val target = touch(tag and hasClickAction() and hasText("Продажа") and
                    hasText("Картофель · Гала") and hasText("Оптовая партия") and hasText(amount))
                assertEquals("Редактировать продажу", target.config[SemanticsActions.OnClick].label)
                complete("amount", index, amount, wrap = true)
                complete("mass", index, formatMass(sale.weightGrams), wrap = index == 0)
                complete("price", index, "Цена: " + money(sale.priceKopecksPerKg.toBigInteger()) + "/кг", wrap = index == 1)
            }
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
