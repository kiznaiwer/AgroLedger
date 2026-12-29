package com.example.agroledger.feature.productioncycle

import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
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
import com.example.agroledger.domain.repository.SelectedSeasonStore
import com.example.agroledger.feature.expense.JournalViewModel
import com.example.agroledger.feature.navigation.*
import com.example.agroledger.ui.formatting.formatArea
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.AgroLedgerTheme
import java.math.BigInteger
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import com.example.agroledger.domain.repository.CropRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CultureLayoutTest {
    @get:Rule val compose = createComposeRule()

    private fun at360(content: @Composable () -> Unit, check: (Boolean, Float) -> Unit) {
        val config = mutableStateOf(false to 1f)
        compose.setContent {
            val (dark, scale) = config.value
            val window = LocalWindowInfo.current.containerSize
            val density = Density(minOf(window.width / 360f, window.height / 760f), scale)
            CompositionLocalProvider(LocalDensity provides density) {
                AgroLedgerTheme(darkTheme = dark) {
                    Box(Modifier.width(360.dp).height(760.dp).testTag("viewport")) {
                        key(dark, scale) { content() }
                    }
                }
            }
        }
        for (dark in listOf(false, true)) for (scale in listOf(1f, 1.5f, 2f)) {
            compose.runOnIdle { config.value = dark to scale }
            val viewport = compose.onNodeWithTag("viewport").assertWidthIsEqualTo(360.dp).assertHeightIsEqualTo(760.dp)
            assertEquals(scale, viewport.fetchSemanticsNode().layoutInfo.density.fontScale, 0.001f)
            check(dark, scale)
        }
    }

    private fun touch(label: String) = compose.onNode(hasText(label) and hasClickAction()).also {
        val node = it.assertIsDisplayed().fetchSemanticsNode()
        val bounds = node.touchBoundsInRoot
        val minimum = with(node.layoutInfo.density) { 48.dp.roundToPx() }
        assertTrue("$label $bounds minimum=$minimum", bounds.width >= minimum && bounds.height >= minimum)
    }

    @Test fun twoFullCardsWithRealHeaderInsetsAndBarAndReachableLastRow() {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            AgroLedgerDatabase::class.java).addCallback(catalogCallback).build()
        val clock = Clock.systemDefaultZone()
        val seasons = SeasonRepositoryImpl(db)
        val cycles = ProductionCycleRepositoryImpl(db) { clock }
        val expenses = ExpenseRepositoryImpl(db) { clock }
        val harvests = HarvestRepositoryImpl(db) { clock }
        val id = UUID.randomUUID()
        val store = object : SelectedSeasonStore {
            override val selectedSeasonId = flowOf(id)
            override suspend fun selectSeason(id: UUID) = error("No automatic choice")
        }
        runBlocking {
            seasons.create(id, "Весна", LocalDate.now(), null, null)
            val crops = CropRepositoryImpl(db).observeCrops().first().sortedBy { it.name.length }.take(8)
            crops.forEach { cycles.create(UUID.randomUUID(), id, it.id, null, 100) }
        }
        val overview = OverviewViewModel(seasons, store, cycles, expenses, harvests, SaleRepositoryImpl(db) { clock })
        val journal = JournalViewModel(seasons, store, cycles, ExpenseCategoryRepositoryImpl(db),
            expenses, harvests, SaleRepositoryImpl(db) { clock }, SavedStateHandle())
        try {
            compose.waitUntil(15000) {
                val s = overview.state.value
                s.positions.data?.size == 8 && s.costs.data != null && s.grams.data != null
            }
            val rows = overview.state.value.positions.data!!
            at360({
                RootShell(remember { Navigator(mutableStateListOf(Home), Section.Crops) }, overview, journal)
            }) { dark, scale ->
                val container = compose.onNodeWithTag("viewport").fetchSemanticsNode()
                val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
                val view = list.fetchSemanticsNode().boundsInWindow
                val bar = touch("Культуры").fetchSemanticsNode().boundsInWindow
                assertTrue(view.bottom <= bar.top + 1)
                if (scale == 1f) {
                    val cards = rows.take(2).map { touch(it.cropName).fetchSemanticsNode() }
                    Log.i("UXI04", "dark=$dark density=${container.layoutInfo.density} box=${container.boundsInWindow} " +
                        "list=$view tab=$bar cards=${cards.map { it.boundsInWindow to it.size }}")
                    for (card in cards) {
                        val rect = card.boundsInWindow
                        assertTrue(rect.top >= view.top && rect.bottom <= view.bottom + 1)
                        assertTrue(rect.height + 1 >= card.size.height && rect.width + 1 >= card.size.width)
                    }
                    assertTrue(cards.first().boundsInWindow.bottom <= cards.last().boundsInWindow.top)
                }
                touch("Добавить культуру")
                list.performScrollToNode(hasText("Поиск культуры или сорта"))
                touch("Поиск культуры или сорта")
                list.performScrollToIndex(rows.size)
                val last = touch(rows.last().cropName)
                last.assert(hasText("0,01 га") and hasText("0 т") and hasText("0,00 BYN") and hasText("Сбор открыт"))
                assertTrue(last.fetchSemanticsNode().boundsInWindow.bottom <= bar.top + 1)
            }
        } finally {
            overview.viewModelScope.cancel()
            journal.viewModelScope.cancel()
            db.close()
        }
    }

    @Test fun saleFiguresKeepExactUnitsAt360AndLargeFont() {
        val amount = BigInteger.valueOf(Long.MAX_VALUE) * 2.toBigInteger()
        val left = amount + BigInteger.ONE
        at360({
            androidx.compose.foundation.lazy.LazyColumn {
                item { SaleFigures(SaleTotals(amount, amount), left) }
            }
        }) { _, _ ->
            for ((label, value) in listOf("Продано" to formatMass(amount), "Остаток" to formatMass(left),
                "Выручка" to money(amount))) {
                val figure = hasAnyAncestor(hasTestTag("metric:$label"))
                compose.onNode(figure and hasText(label)).performScrollTo().assertIsDisplayed()
                compose.onNode(figure and (hasText(value) or hasContentDescription(value)), useUnmergedTree = true)
                    .performScrollTo().assertIsDisplayed()
            }
        }
    }

    @Test fun longNamesAndExactLargeAmountsHaveCompleteSemantics() {
        val name = "Картофель с очень длинным названием культуры"
        val variety = "Ранний сорт для северного поля"
        val cycle = ProductionCycle(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            Long.MAX_VALUE, LocalDate.now(), Instant.EPOCH, Instant.EPOCH)
        val row = ProductionCycleDetails(cycle, name, variety, "Весна", SeasonStatus.ACTIVE)
        val max = BigInteger.valueOf(Long.MAX_VALUE)
        val overview = Overview(grams = Read(mapOf(cycle.id to max + max), loading = false),
            costs = Read(mapOf(cycle.id to max), loading = false))
        at360({
            androidx.compose.foundation.lazy.LazyColumn {
                item { CultureCard(row, overview) {} }
            }
        }) { _, _ ->
            val card = compose.onNode(hasText(name) and hasClickAction())
            card.assert(hasText(variety) and hasText("Сбор завершён"))
            for (value in listOf(formatArea(Long.MAX_VALUE), formatMass(max + max),
                "92\u00a0233\u00a0720\u00a0368\u00a0547\u00a0758,07 BYN")) {
                compose.onNode(hasText(value) or hasContentDescription(value), useUnmergedTree = true)
                    .performScrollTo().assertIsDisplayed()
            }
        }
    }

    @Test fun formAndDetailTouchTargetsAndAreaErrorsAtAllScales() {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            AgroLedgerDatabase::class.java).addCallback(catalogCallback).build()
        val clock = Clock.systemDefaultZone()
        val seasons = SeasonRepositoryImpl(db)
        val cycles = ProductionCycleRepositoryImpl(db) { clock }
        val expenses = ExpenseRepositoryImpl(db) { clock }
        val harvests = HarvestRepositoryImpl(db) { clock }
        val crops = CropRepositoryImpl(db)
        val season = UUID.randomUUID()
        val id = UUID.randomUUID()
        runBlocking {
            seasons.create(season, "Весна", LocalDate.now(), null, null)
            val crop = crops.observeCrops().first().single { it.name == "Картофель" }
            cycles.create(id, season, crop.id, null, 1)
        }
        val form = CycleFormViewModel(cycles, seasons, crops, VarietyRepositoryImpl(db),
            expenses, harvests, SavedStateHandle())
        val details = DetailsViewModel(cycles, expenses, harvests, SaleRepositoryImpl(db) { clock }) { clock }
        val page = mutableStateOf<CultureSection?>(null)
        try {
            compose.runOnUiThread {
                form.start(Mode.EDIT, id)
                details.load(id)
            }
            compose.waitUntil(15000) {
                val s = form.state.value
                s.varieties.data != null && !s.locked && details.state.value.source != null &&
                    details.state.value.expenses.data != null
            }
            compose.runOnUiThread {
                form.area("0,00001")
                form.save()
            }
            at360({
                val screen = page.value
                if (screen == null) FormScreen(form, Mode.EDIT, id, { true }) {}
                else key(screen) {
                    DetailsScreen(details, id, screen, { true }, {}, {}, {}, {}, {}, {})
                }
            }) { _, _ ->
                compose.runOnIdle { page.value = null }
                for (label in listOf("Назад", "Сезон: Весна · Активный", "Культура: Картофель",
                    "Сорт: Без сорта", "Площадь", "м²", "Сотки", "Гектары")) {
                    compose.onNode(hasText(label) and hasClickAction()).performScrollTo()
                    touch(label)
                }
                compose.onNodeWithText("Нужны целые м², до 2 знаков в сотках или до 4 в гектарах")
                    .performScrollTo().assertIsDisplayed()
                touch("Сохранить")
                for (screen in listOf(CultureSection.Card, CultureSection.Manage)) {
                    compose.runOnIdle { page.value = screen }
                    val labels = if (screen == CultureSection.Card) listOf("Добавить урожай", "Добавить расход",
                        "Продать", "Финансы", "История", "Управление выращиванием")
                        else listOf("Изменить данные выращивания", "Завершить сбор")
                    for (label in labels) {
                        compose.onNode(hasText(label) and hasClickAction()).performScrollTo()
                        touch(label)
                    }
                }
            }
        } finally {
            form.viewModelScope.cancel()
            details.viewModelScope.cancel()
            db.close()
        }
    }

    @Test fun removedVarietyTriggerCannotReclaimFocusWhenWindowReturns() {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            AgroLedgerDatabase::class.java).addCallback(catalogCallback).build()
        val clock = Clock.systemDefaultZone()
        val seasons = SeasonRepositoryImpl(db)
        val catalog = CropRepositoryImpl(db)
        val season = UUID.randomUUID()
        val potato = runBlocking {
            seasons.create(season, "Весна", LocalDate.now(), null, null)
            catalog.observeCrops().first().single { it.name == "Картофель" }
        }
        val visible = MutableStateFlow<Boolean?>(true)
        val crops = object : CropRepository by catalog {
            override fun observeCrops() = visible.map {
                when (it) {
                    true -> listOf(potato)
                    false -> emptyList()
                    null -> throw java.io.IOException()
                }
            }
        }
        val form = CycleFormViewModel(ProductionCycleRepositoryImpl(db) { clock }, seasons,
            crops, VarietyRepositoryImpl(db), ExpenseRepositoryImpl(db) { clock },
            HarvestRepositoryImpl(db) { clock }, SavedStateHandle())
        val focused = mutableStateOf(true)
        try {
            compose.runOnUiThread {
                form.start(Mode.CREATE, season)
                form.crop(potato.id)
                form.area("10")
            }
            compose.waitUntil(15000) { form.state.value.varieties.data != null && form.state.value.choices.data != null }
            compose.setContent {
                val window = LocalWindowInfo.current
                val controlled = remember(window) {
                    object : WindowInfo by window {
                        override val isWindowFocused: Boolean get() = focused.value
                    }
                }
                CompositionLocalProvider(LocalWindowInfo provides controlled) {
                    AgroLedgerTheme(darkTheme = false) { FormScreen(form, Mode.CREATE, season, { true }) {} }
                }
            }
            val trigger = hasText("Сорт: Без сорта") and hasClickAction()
            compose.onNode(trigger).performClick()
            compose.runOnIdle { focused.value = false }
            compose.onNodeWithText("Отмена").performClick()
            compose.waitForIdle()
            visible.value = false
            compose.waitUntil(15000) { compose.onAllNodes(trigger).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText("Культура: Культура не найдена").assertExists()
            visible.value = true
            compose.waitUntil(15000) { compose.onAllNodes(trigger).fetchSemanticsNodes().size == 1 }
            val crop = compose.onNode(hasText("Культура: Картофель") and hasClickAction())
            crop.performSemanticsAction(SemanticsActions.RequestFocus)
            crop.assertIsFocused()
            compose.runOnIdle { focused.value = true }
            compose.waitForIdle()
            crop.assertIsFocused()
            compose.onNode(trigger).assertIsNotFocused()

            // This time return window focus while the entire form is still unavailable.
            crop.performClick()
            compose.runOnIdle { focused.value = false }
            compose.onNodeWithText("Отмена").performClick()
            compose.waitForIdle()
            visible.value = null
            compose.waitUntil(15000) { form.state.value.choices.failed }
            compose.onNodeWithText("Не удалось загрузить данные").assertIsDisplayed()
            crop.assertDoesNotExist()
            compose.runOnIdle { focused.value = true }
            compose.waitForIdle()
            visible.value = true
            compose.onNodeWithText("Повторить").performClick()
            compose.waitUntil(15000) { compose.onAllNodes(trigger).fetchSemanticsNodes().size == 1 }
            crop.assertIsNotFocused()
            assertEquals("10", form.state.value.draft!!.area)
        } finally {
            form.viewModelScope.cancel()
            db.close()
        }
    }
}
