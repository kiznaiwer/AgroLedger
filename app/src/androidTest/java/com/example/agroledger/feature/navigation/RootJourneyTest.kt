package com.example.agroledger.feature.navigation

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.example.agroledger.feature.settings.*
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.WindowInsets
import androidx.activity.BackEventCompat
import android.view.KeyEvent
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.room.Room
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.MainActivity
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.catalogCallback
import com.example.agroledger.data.repository.*
import com.example.agroledger.di.SeasonDataModule
import com.example.agroledger.domain.model.ExpenseType
import com.example.agroledger.domain.repository.*
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource

@HiltAndroidTest
@UninstallModules(SeasonDataModule::class, UiPreferencesModule::class)
class RootJourneyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AgroLedgerDatabase::class.java)
        .addCallback(catalogCallback).build()
    private val job = SupervisorJob()
    private val themeFile = File(context.cacheDir, "theme-${UUID.randomUUID()}.preferences_pb")
    @BindValue @JvmField val theme: ThemeStore = PreferenceThemeStore(
        PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO), produceFile = { themeFile })
    )
    private val selection = MutableStateFlow<UUID?>(null)
    @BindValue @JvmField val store: SelectedSeasonStore = object : SelectedSeasonStore {
        override val selectedSeasonId = selection
        override suspend fun selectSeason(id: UUID) { selection.value = id }
    }
    @BindValue @JvmField val clock: Clock = Clock.systemDefaultZone()
    @BindValue @JvmField val seasons: SeasonRepository = SeasonRepositoryImpl(db)
    @BindValue @JvmField val crops: CropRepository = CropRepositoryImpl(db)
    @BindValue @JvmField val varieties: VarietyRepository = VarietyRepositoryImpl(db)
    @BindValue @JvmField val cycles: ProductionCycleRepository = ProductionCycleRepositoryImpl(db) { clock }
    @BindValue @JvmField val categories: ExpenseCategoryRepository = ExpenseCategoryRepositoryImpl(db)
    private val realExpenses = ExpenseRepositoryImpl(db) { clock }
    private var gate: CompletableDeferred<Unit>? = null
    private val started = CompletableDeferred<Unit>()
    @BindValue @JvmField val expenses: ExpenseRepository = object : ExpenseRepository by realExpenses {
        override suspend fun create(input: ExpenseInput, confirmations: Set<SeasonConfirmation>):
            ExpenseResult<com.example.agroledger.domain.model.Expense> {
            started.complete(Unit)
            gate?.await()
            return realExpenses.create(input, confirmations)
        }
    }
    @BindValue @JvmField val harvests: HarvestRepository = HarvestRepositoryImpl(db) { clock }

    @get:Rule(order = 0)
    val storage: ExternalResource = object : ExternalResource() {
        override fun after() {
            runBlocking { job.cancelAndJoin() }
            db.close()
            themeFile.delete()
        }
    }
    @get:Rule(order = 1) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 2) val compose = createAndroidComposeRule<MainActivity>()

    private val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val action = hasText("+ Операция") and hasClickAction()
    private val list = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)
    private fun selected(name: String) = find(tab and hasText(name) and isSelected()).assertIsDisplayed()

    private fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        try {
            compose.waitUntil(15000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        } catch (timeout: ComposeTimeoutException) {
            compose.onAllNodes(hasClickAction() or hasText("", substring = true)).printToLog("Journey")
            throw AssertionError("Missing or ambiguous: $matcher", timeout)
        }
        return compose.onNode(matcher)
    }

    private fun see(text: String) = find(hasText(text)).assertExists()
    private fun tap(text: String) = find(hasText(text) and hasClickAction()).performClick()
    private fun dialog(text: String) =
        find(hasText(text) and hasClickAction() and !hasSetTextAction() and hasAnyAncestor(isDialog())).performClick()

    private fun type(label: String, value: String) {
        find(hasText(label) and hasSetTextAction()).performTextReplacement(value)
        Espresso.closeSoftKeyboard()
    }

    private fun seed(name: String = "Поле", count: Int = 1, costs: Int = 0): UUID = runBlocking {
        val season = UUID.randomUUID()
        val date = LocalDate.now(clock)
        seasons.create(season, name, date, null, null)
        val catalog = crops.observeCrops().first().sortedBy { it.name != "Картофель" }
        val category = categories.observeCategories().first().first().id
        repeat(count) { index ->
            val cycle = UUID.randomUUID()
            cycles.create(cycle, season, catalog[index].id, null, 100)
            if (index == 0 && costs > 0) {
                repeat(costs + 1) {
                    val type = if (it < costs) ExpenseType.PRODUCTION else ExpenseType.SELLING
                    val input = ExpenseInput(UUID.randomUUID(), cycle, category, type, 100, date, "Строка $it")
                    assertTrue(expenses.create(input) is ExpenseResult.Success)
                }
            }
        }
        season
    }

    private fun capture(button: SemanticsMatcher) =
        requireNotNull(find(button).fetchSemanticsNode().config[SemanticsActions.OnClick].action)

    @Test fun noAutomaticSelectionAndStaleRootAndSheetClicksCannotOpenForms() {
        see("Сезонов пока нет")
        find(action).assertIsNotEnabled()
        val full = seed()
        val empty = seed("Пустой", 0)
        see("Сезон не выбран")
        assertNull(selection.value)
        selection.value = empty
        see("Позиции: 0")
        find(action).assertIsNotEnabled()
        tap("Добавить культуру")
        see("Культура: Выберите культуру")
        tap("Назад")
        selected("Обзор")
        tap("Культуры")
        selected("Культуры")
        find(hasText("Добавить культуру") and hasClickAction()).assertIsEnabled()
        selection.value = full
        see("Культуры: 1")
        val old = capture(hasText("Без сорта") and hasClickAction())
        tap("Обзор")
        selected("Обзор")
        tap("Культуры")
        selected("Культуры")
        compose.runOnIdle { old() }
        selected("Культуры")
        tap("Журнал")
        find(action and isEnabled()).performClick()
        val choose = capture(hasText("Расход") and hasClickAction())
        selection.value = empty
        see("Пустой · Активный")
        see("В этом сезоне пока нет позиций")
        compose.onNodeWithText("Что добавить?").assertDoesNotExist()
        find(action).assertIsNotEnabled()
        selection.value = full
        find(action and isEnabled()).performClick()
        see("Что добавить?")
        compose.runOnIdle { choose() }
        see("Что добавить?")
        tap("Отмена")
        selected("Журнал")
        runBlocking {
            assertTrue(expenses.observeBySeason(full).first().items.isEmpty())
            assertTrue(harvests.observeBySeason(full).first().items.isEmpty())
        }
    }

    @Test fun overviewOpensBothSeasonFormsOnceAndRetainsDraftOnError() {
        val season = seed()
        selection.value = season
        find(action and isEnabled()).performClick()
        val expense = capture(hasText("Расход") and hasClickAction())
        compose.runOnIdle { expense(); expense() }
        see("Новый расход")
        see("Поле · Активный")
        compose.onAllNodes(tab).assertCountEquals(0)
        tap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        type("Сумма, BYN", "2,05")
        tap("На выращивание")
        tap("Категория: Выберите категорию")
        type("Поиск по названию", "Топливо")
        dialog("Топливо")
        val release = CompletableDeferred<Unit>()
        compose.runOnIdle { gate = release }
        val save = capture(hasText("Сохранить") and hasClickAction())
        try {
            compose.runOnIdle {
                beginBack()
                save()
            }
            compose.waitUntil(15000) { started.isCompleted }
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            see("Новый расход")
            find(hasText("Назад")).assertIsNotEnabled()
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            see("Новый расход")
        } finally {
            release.complete(Unit)
        }
        selected("Обзор")
        runBlocking { assertEquals(205L, expenses.observeBySeason(season).first().items.single().expense.amountKopecks) }
        tap("+ Операция")
        tap("Урожай")
        see("Новый сбор")
        see("Поле · Активный")
        tap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        type("Сколько собрали?", "0")
        tap("Сохранить")
        see("Введите массу больше нуля")
        see("0")
        type("Сколько собрали?", "1,23")
        compose.activityRule.scenario.recreate()
        see("1,23")
        see("Позиция: Картофель · Без сорта")
        tap("Сохранить")
        selected("Обзор")
        runBlocking { assertEquals(1230L, harvests.observeBySeason(season).first().items.single().harvest.weightGrams) }
        tap("Журнал")
        see("Всего расходов: 2,05 BYN")
        see("Всего урожая: 1,23 кг")
    }

    private fun offset(): Float {
        val range = find(list).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        return compose.runOnIdle { range.value() }
    }

    @Test fun independentScrollAndModeSurviveReselectionAndRecreation() {
        selection.value = seed(count = 22, costs = 24)
        see("Позиции: 22")
        tap("Культуры")
        find(list).performScrollToIndex(8)
        val cropsOffset = offset()
        assertTrue(cropsOffset > 0f)
        tap("Журнал")
        tap("Расходы")
        tap("Фильтры")
        dialog("Производственный")
        dialog("Применить")
        see("Всего расходов: 24,00 BYN")
        find(list).performScrollToIndex(14)
        val journalOffset = offset()
        assertTrue(journalOffset > cropsOffset)
        tap("Журнал")
        assertEquals(journalOffset, offset(), 0.001f)
        tap("Культуры")
        assertEquals(cropsOffset, offset(), 0.001f)
        tap("Журнал")
        assertEquals(journalOffset, offset(), 0.001f)
        compose.activityRule.scenario.recreate()
        selected("Журнал")
        assertEquals(journalOffset, offset(), 0.001f)
        find(list).performScrollToIndex(0)
        find(hasText("Расходы") and isSelected())
        see("Всего расходов: 24,00 BYN")
        tap("Культуры")
        assertEquals(cropsOffset, offset(), 0.001f)
    }

    @Test fun seasonChangeClearsOnlyInvalidCycleAndCancelsTransientEditors() {
        val first = seed(costs = 2)
        val second = seed("Второй", costs = 4)
        selection.value = first
        see("Позиции: 1")
        tap("Журнал")
        tap("Расходы")
        tap("Фильтры")
        dialog("Позиция: Все")
        dialog("Картофель · Без сорта")
        dialog("Производственный")
        dialog("Применить")
        see("Всего расходов: 2,00 BYN")
        tap("Фильтры")
        dialog("Сбросить фильтры")
        compose.activityRule.scenario.recreate()
        selected("Журнал")
        compose.onNodeWithText("Применить").assertDoesNotExist()
        see("Всего расходов: 2,00 BYN")
        tap("Все")
        see("Всего расходов: 3,00 BYN")
        tap("Культуры")
        selection.value = second
        see("Второй · Активный")
        tap("Журнал")
        see("Всего расходов: 5,00 BYN")
        compose.onNodeWithText("Всего расходов: 3,00 BYN").assertDoesNotExist()
        tap("Расходы")
        see("Всего расходов: 4,00 BYN")
        tap("Фильтры")
        see("Позиция: Все")
        dialog("Отмена")
        tap("Хозяйство")
        see("Справочники")
        compose.activityRule.scenario.recreate()
        selected("Журнал")
        compose.onNodeWithText("Справочники").assertDoesNotExist()
        see("Всего расходов: 4,00 BYN")
    }

    private fun dialogAction(label: String) = hasText(label) and hasClickAction() and hasAnyAncestor(isDialog())

    private fun openProductionFilter(season: UUID) {
        selection.value = season
        see("Позиции: 1")
        tap("Журнал")
        tap("Расходы")
        tap("Фильтры")
        dialog("Производственный")
        dialog("Применить")
        see("Всего расходов: 2,00 BYN")
        tap("Фильтры")
        find(dialogAction("Производственный")).assertIsSelected()
    }

    private fun captureFilterActions() = listOf("Производственный", "Сбросить фильтры", "Применить", "Отмена")
        .map { capture(dialogAction(it)) }

    private fun verifyReopenedFilter(old: List<() -> Boolean>, production: Int = 2) {
        val total = "Всего расходов: $production,00 BYN"
        see(total)
        tap("Фильтры")
        find(dialogAction("Производственный")).assertIsSelected()
        dialog("Реализационный")
        for (callback in old) {
            compose.runOnIdle { assertTrue(callback()) }
            compose.onNode(dialogAction("Применить")).assertExists()
            compose.onNode(dialogAction("Реализационный")).assertIsSelected()
            compose.onNode(dialogAction("Производственный")).assertIsNotSelected()
            compose.onNodeWithText(total).assertExists()
            compose.onNodeWithText("Реализационные: 0,00 BYN").assertExists()
        }
        dialog("Отмена")
        see(total)
        tap("Фильтры")
        find(dialogAction("Производственный")).assertIsSelected()
        // The current opening remains valid across several draft changes.
        val apply = capture(dialogAction("Применить"))
        dialog("Сбросить фильтры")
        find(dialogAction("Производственный")).assertIsNotSelected()
        dialog("Реализационный")
        compose.runOnIdle { assertTrue(apply()) }
        see("Всего расходов: 1,00 BYN")
        see("Производственные: 0,00 BYN")
    }

    @Test fun oldFilterActionsCannotReachNewDraftAfterRootRoundTrip() {
        openProductionFilter(seed(costs = 2))
        val old = captureFilterActions()
        dialog("Отмена")
        tap("Культуры")
        selected("Культуры")
        tap("Журнал")
        selected("Журнал")
        verifyReopenedFilter(old)
    }

    @Test fun oldFilterActionsCannotReachReopenedDraftOnSameRoot() {
        openProductionFilter(seed(costs = 2))
        val old = captureFilterActions()
        dialog("Применить")
        verifyReopenedFilter(old)
    }

    @Test fun seasonChangeInvalidatesOpenFilterActions() {
        val first = seed(costs = 2)
        val second = seed("Второй", costs = 4)
        openProductionFilter(first)
        val old = captureFilterActions()
        selection.value = second
        see("Второй · Активный")
        see("Всего расходов: 4,00 BYN")
        compose.onNode(dialogAction("Применить")).assertDoesNotExist()
        verifyReopenedFilter(old, production = 4)
    }

    @Test fun recreatedJournalRejectsCallbacksFromPreviousComposition() {
        openProductionFilter(seed(costs = 2))
        val old = captureFilterActions()
        compose.activityRule.scenario.recreate()
        selected("Журнал")
        compose.onNode(dialogAction("Применить")).assertDoesNotExist()
        tap("Все")
        see("Всего расходов: 3,00 BYN")
        tap("Расходы")
        verifyReopenedFilter(old)
    }

    private fun beginBack() {
        val dispatcher = compose.activity.onBackPressedDispatcher
        dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 50f, 0f, BackEventCompat.EDGE_LEFT))
        dispatcher.dispatchOnBackProgressed(BackEventCompat(150f, 50f, 0.8f, BackEventCompat.EDGE_LEFT))
    }

    @Test fun cancelledGestureStaleCommitModalBackAndNestedBackRespectCurrentOwner() {
        selection.value = seed()
        see("Позиции: 1")
        compose.runOnIdle { assertFalse(compose.activity.onBackPressedDispatcher.hasEnabledCallbacks()) }
        tap("Культуры")
        selected("Культуры")
        compose.runOnIdle {
            beginBack()
            compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled()
        }
        selected("Культуры")
        val changeRoot = capture(tab and hasText("Журнал"))
        compose.runOnIdle {
            beginBack()
            changeRoot()
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        selected("Журнал")
        find(action and isEnabled()).performClick()
        see("Что добавить?")
        Espresso.pressBack()
        compose.waitUntil(15000) { compose.onAllNodesWithText("Что добавить?").fetchSemanticsNodes().isEmpty() }
        selected("Журнал")
        Espresso.pressBack()
        selected("Обзор")
        tap("Культуры")
        tap("Без сорта")
        see("Управление выращиванием")
        compose.onAllNodes(tab).assertCountEquals(0)
        Espresso.pressBack()
        selected("Культуры")
        Espresso.pressBack()
        selected("Обзор")
        compose.runOnIdle { assertFalse(compose.activity.onBackPressedDispatcher.hasEnabledCallbacks()) }
    }

    @Test fun keyboardFocusStartsInsideSheetWrapsAndReturnsToTrigger() {
        selection.value = seed()
        val add = find(action and isEnabled())
        // A real key event switches the Android window out of touch mode.
        fun key(code: Int) = InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code)
        key(KeyEvent.KEYCODE_TAB)
        add.performSemanticsAction(SemanticsActions.RequestFocus)
        find(action and isFocused())
        key(KeyEvent.KEYCODE_ENTER)
        for (label in listOf("Расход", "Урожай", "Отмена")) {
            find(hasText(label) and isFocused())
            key(KeyEvent.KEYCODE_TAB)
        }
        find(hasText("Расход") and isFocused())
        find(hasText("Отмена") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        find(action and isFocused())
        selected("Обзор")
    }

    @Test fun landscapeLastRowAboveBarAndSystemInsets() {
        selection.value = seed(count = 22)
        see("Позиции: 22")
        tap("Культуры")
        compose.activityRule.scenario.onActivity {
            it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        compose.waitUntil(15000) {
            compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        selected("Культуры")
        find(list).performScrollToIndex(22)
        val viewport = find(list).fetchSemanticsNode().boundsInWindow
        val bar = selected("Культуры").fetchSemanticsNode().boundsInWindow
        val last = compose.onAllNodes(hasText("Без сорта") and hasClickAction()).fetchSemanticsNodes()
            .filter { it.boundsInWindow.height > 0 }.maxBy { it.boundsInWindow.bottom }
        assertTrue(last.boundsInWindow.bottom <= bar.top)
        assertTrue(viewport.bottom <= bar.top)
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            val safe = view.rootWindowInsets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            assertTrue(bar.bottom <= view.height - safe.bottom + 1)
            assertTrue(viewport.left >= safe.left - 1 && viewport.right <= view.width - safe.right + 1)
        }
        compose.activityRule.scenario.onActivity {
            it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitUntil(15000) {
            compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        }
    }

    @Test fun imeBackKeepsNestedScreenBeforeReturningToRoot() {
        tap("Хозяйство")
        tap("Справочники")
        val search = find(hasText("Поиск по названию") and hasSetTextAction())
        search.performClick().performTextReplacement("Картофель")
        fun imeVisible() = compose.runOnUiThread {
            compose.activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime())
        }
        compose.waitUntil(10000) { imeVisible() }
        Espresso.pressBack()
        compose.waitUntil(10000) { !imeVisible() }
        see("Сорта · Картофель")
        compose.onAllNodes(tab).assertCountEquals(0)
        Espresso.pressBack()
        selected("Обзор")
    }

    private fun button(label: String) = hasText(label) and hasClickAction() and !hasSetTextAction()
    private fun setter(label: String) = requireNotNull(find(hasText(label) and hasSetTextAction())
        .fetchSemanticsNode().config[SemanticsActions.SetText].action)

    private fun harvestFromCard(): UUID {
        val season = seed()
        selection.value = season
        see("Позиции: 1")
        tap("Культуры")
        tap("Без сорта")
        tap("Добавить урожай")
        see("Сколько собрали?")
        compose.onNodeWithText("Позиция: Выберите позицию").assertDoesNotExist()
        return season
    }

    private fun savedHarvest(season: UUID) = runBlocking {
        harvests.observeBySeason(season).first().items.single().harvest
    }

    @Test fun queuedKilogramsCannotBecomeTonnesAndCardActionReturnsToSameCrop() {
        val season = harvestFromCard()
        type("Сколько собрали?", "10")
        see("Эквивалент: 0,01 т")
        val set = setter("Сколько собрали?")
        val tonnes = capture(button("т"))
        compose.runOnIdle {
            tonnes()
            set(AnnotatedString("1"))
            set(AnnotatedString("10"))
        }
        see("Эквивалент: 10 кг")
        see("Всего собрано после записи")
        see("0,01 т")
        tap("Сохранить")
        see("Запись сохранена")
        val original = savedHarvest(season)
        assertEquals(10000L, original.weightGrams)
        val open = capture(button("Открыть запись"))
        compose.runOnIdle { open(); open() }
        see("Редактирование сбора")
        find(button("т") and isSelected())
        see("0,01")
        tap("Назад")
        see("Управление выращиванием")
        compose.runOnIdle { open() }
        see("Добавить урожай")
        compose.onNodeWithText("Запись сохранена").assertDoesNotExist()
        assertEquals(original, savedHarvest(season))
    }

    @Test fun kilogramRoundTripBeforeFrameAndRecreationRejectOldSetters() {
        val season = harvestFromCard()
        type("Сколько собрали?", "0,001")
        val old = setter("Сколько собрали?")
        val tonnes = capture(button("т"))
        val kilos = capture(button("кг"))
        compose.runOnIdle { tonnes(); kilos(); old(AnnotatedString("99")) }
        see("Эквивалент: 0,000001 т")
        val current = setter("Сколько собрали?")
        tap("Добавить комментарий")
        type("Комментарий (необязательно)", "Первая грядка")
        tap("Свернуть комментарий")
        compose.activityRule.scenario.recreate()
        tap("Показать комментарий")
        see("Первая грядка")
        compose.runOnIdle { current(AnnotatedString("88")); old(AnnotatedString("77")) }
        tap("Сохранить")
        see("Запись сохранена")
        assertEquals(1L, savedHarvest(season).weightGrams)
        assertEquals("Первая грядка", savedHarvest(season).comment)
    }

    @Test fun invalidSwitchKeepsInputAndBackReadsNewestDraftBeforeFrame() {
        val season = harvestFromCard()
        val set = setter("Сколько собрали?")
        val tonnes = capture(button("т"))
        val back = capture(button("Назад"))
        compose.runOnIdle {
            for (value in listOf("1", "12", "12,")) set(AnnotatedString(value))
            tonnes()
        }
        find(button("кг") and isSelected())
        see("Введите число, например 2,5")
        compose.runOnIdle { set(AnnotatedString("12,345")); back() }
        dialog("Продолжить ввод")
        see("Эквивалент: 0,012345 т")
        tap("Сохранить")
        see("Запись сохранена")
        assertEquals(12345L, savedHarvest(season).weightGrams)
    }

    @Test fun sameFrameDirtyBackAndReopenedChoiceCalendarAndDiscardIgnoreOldActions() {
        val season = seed()
        selection.value = season
        find(action and isEnabled()).performClick()
        tap("Расход")
        val set = setter("Сумма, BYN")
        val back = capture(button("Назад"))
        compose.runOnIdle { set(AnnotatedString("0")); back() }
        val leave = capture(button("Выйти"))
        val stay = capture(button("Продолжить ввод"))
        dialog("Продолжить ввод")
        tap("Назад")
        see("Выйти без сохранения изменений?")
        compose.runOnIdle { leave(); stay() }
        dialog("Продолжить ввод")
        tap("Позиция: Выберите позицию")
        val select = capture(button("Картофель · Без сорта"))
        val cancel = capture(button("Отмена"))
        dialog("Отмена")
        find(button("Позиция: Выберите позицию") and isFocused()).performClick()
        find(button("Отмена") and isFocused())
        compose.runOnIdle { select(); cancel(); set(AnnotatedString("99")) }
        type("Поиск по названию", "Нет совпадения")
        see("Ничего не найдено")
        dialog("Отмена")
        tap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        find(button("Позиция: Картофель · Без сорта") and isFocused())
        val date = hasText("Дата расхода:", substring = true) and hasClickAction()
        find(date).performClick()
        val chooseDate = capture(button("Выбрать"))
        val cancelDate = capture(button("Отмена"))
        dialog("Отмена")
        find(date and isFocused()).performClick()
        find(button("Отмена") and isFocused())
        compose.runOnIdle { chooseDate(); cancelDate() }
        dialog("Отмена")
        see("0")
        tap("Добавить категорию")
        type("Название", "Топливо")
        dialog("Сохранить")
        see("Такое название уже есть в справочнике")
        type("Название", "Мульча")
        dialog("Сохранить")
        find(button("Добавить категорию") and isFocused())
        see("Категория: Мульча")
        tap("Назад")
        dialog("Выйти")
        selected("Обзор")
        compose.onNodeWithText("Запись сохранена").assertDoesNotExist()
        runBlocking {
            assertTrue(expenses.observeBySeason(season).first().items.isEmpty())
            assertEquals(1, categories.observeCategories().first().count { it.name == "Мульча" })
        }
    }

    @Test fun filteredZeroExpenseThenTransferRetainsJournalAndOldActionCannotOpenAgain() {
        val first = seed(costs = 1)
        val other = seed("Другой")
        selection.value = first
        see("Позиции: 1")
        tap("Журнал")
        tap("Расходы")
        tap("Фильтры")
        dialog("Производственный")
        dialog("Применить")
        see("Всего расходов: 1,00 BYN")
        val before = offset()
        tap("+ Операция")
        tap("Расход")
        tap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        type("Сумма, BYN", "0")
        tap("На продажу")
        tap("Категория: Выберите категорию")
        type("Поиск по названию", "Топливо")
        dialog("Топливо")
        tap("Сохранить")
        see("Запись не подходит под выбранные фильтры журнала.")
        assertEquals(before, offset(), 0.001f)
        val saved = runBlocking { expenses.observeBySeason(first).first().items.single { it.expense.amountKopecks == 0L } }
        val old = capture(button("Открыть запись"))
        compose.runOnIdle { old() }
        see("0,00")
        tap("Целевой сезон: Поле · Активный")
        dialog("Другой · Активный")
        tap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        tap("Сохранить")
        see("Запись относится к другому сезону.")
        compose.runOnIdle { old() }
        selected("Журнал")
        find(hasText("Расходы") and isSelected())
        see("Всего расходов: 1,00 BYN")
        assertEquals(first, selection.value)
        runBlocking {
            assertEquals(2, expenses.observeBySeason(first).first().items.size)
            assertEquals(saved.expense.id, expenses.observeBySeason(other).first().items.single().expense.id)
            assertTrue(expenses.delete(saved.expense.id) is ExpenseResult.Success)
        }
        tap("Открыть запись")
        see("Запись не найдена")
        tap("Назад")
        selected("Журнал")
        see("Всего расходов: 1,00 BYN")
        assertEquals(first, selection.value)
    }

    @Test fun historyOpensCorrectKindForEqualIdsAndReopenedDeleteRequiresNewConsent() {
        val season = seed(costs = 1)
        val cost = runBlocking { expenses.observeBySeason(season).first().items.first().expense }
        runBlocking {
            assertTrue(harvests.create(HarvestInput(cost.id, cost.cycleId, 1200, cost.date, "Копка")) is HarvestResult.Success)
        }
        selection.value = season
        see("Позиции: 1")
        tap("Культуры")
        tap("Без сорта")
        tap("История")
        tap("Копка")
        type("Сколько собрали?", "0,002")
        tap("Сохранить")
        tap("Открыть запись")
        see("Редактирование сбора")
        see("0,002")
        tap("Назад")
        see("История")
        find(list).performScrollToNode(hasText(cost.comment!!))
        tap(cost.comment!!)
        type("Сумма, BYN", "2")
        tap("Сохранить")
        tap("Открыть запись")
        see("Редактирование расхода")
        find(button("Удалить расход")).performScrollTo().assertIsDisplayed().performClick()
        val delete = capture(button("Удалить") and hasAnyAncestor(isDialog()))
        val cancel = capture(button("Отмена"))
        dialog("Отмена")
        find(button("Удалить расход")).performScrollTo().assertIsDisplayed().performClick()
        see("Удалить расход без возможности восстановления?")
        compose.runOnIdle { delete(); cancel() }
        dialog("Удалить")
        see("История")
        compose.onNodeWithText("Открыть запись").assertDoesNotExist()
        assertNull(runBlocking { expenses.observeById(cost.id).first() })
        assertEquals(2000L, savedHarvest(season).weightGrams)
    }

    @Test fun modalKeyboardTraversalAndLandscapeImeRespectBackAndSave() {
        val season = seed()
        selection.value = season
        find(action and isEnabled()).performClick()
        tap("Урожай")
        tap("Позиция: Выберите позицию")
        find(button("Отмена") and isFocused())
        val keys = InstrumentationRegistry.getInstrumentation()
        keys.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        find(isFocused() and hasAnyAncestor(isDialog()))
        keys.sendKeySync(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON))
        keys.sendKeySync(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON))
        find(isFocused() and hasAnyAncestor(isDialog()))
        dialog("Картофель · Без сорта")
        find(button("Позиция: Картофель · Без сорта") and isFocused())
        compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(15000) {
            compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        try {
            find(hasText("Сколько собрали?") and hasSetTextAction()).performScrollTo().performClick()
                .performTextReplacement("1,234")
            fun ime() = compose.runOnUiThread {
                compose.activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime())
            }
            compose.waitUntil(10000) { ime() }
            val save = find(button("Сохранить"))
            if (compose.onAllNodes(button("Сохранить") and hasAnyAncestor(hasScrollAction()))
                    .fetchSemanticsNodes().isNotEmpty()) save.performScrollTo()
            save.assertIsDisplayed().assertIsEnabled()
            Espresso.pressBack()
            compose.waitUntil(10000) { !ime() }
            see("Эквивалент: 0,001234 т")
            tap("Сохранить")
            see("Запись сохранена")
            assertEquals(1234L, savedHarvest(season).weightGrams)
        } finally {
            compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        }
    }

    @Test fun reloadRejectsOldAgreementAndOldTextAfterRefresh() {
        val season = seed(costs = 1)
        val expense = runBlocking { expenses.observeBySeason(season).first().items.first().expense }
        selection.value = season
        see("Позиции: 1")
        tap("Журнал")
        find(list).performScrollToNode(hasText(expense.comment!!))
        tap(expense.comment!!)
        type("Сумма, BYN", "5")
        val stale = setter("Сумма, BYN")
        runBlocking {
            assertTrue(expenses.update(ExpenseInput(expense.id, expense.cycleId, expense.categoryId,
                expense.type, 777, expense.date, expense.comment)) is ExpenseResult.Success)
        }
        val reload = "Загрузить актуальную запись"
        find(button(reload)).performScrollTo().assertIsDisplayed().performClick()
        val accept = capture(button(reload) and hasAnyAncestor(isDialog()))
        val cancel = capture(button("Отмена"))
        dialog("Отмена")
        find(button(reload)).performScrollTo().assertIsDisplayed().performClick()
        see("Заменить черновик?")
        compose.runOnIdle { accept(); cancel() }
        see("5")
        dialog(reload)
        see("7,77")
        compose.runOnIdle { stale(AnnotatedString("9")) }
        tap("Сохранить")
        see("Запись сохранена")
        assertEquals(777L, runBlocking { expenses.observeById(expense.id).first()!!.amountKopecks })
    }
}
