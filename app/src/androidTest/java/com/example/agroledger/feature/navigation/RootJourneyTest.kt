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
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsetsAnimation
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.toSize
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
import com.example.agroledger.data.mapper.toEntity
import com.example.agroledger.data.local.catalogCallback
import com.example.agroledger.data.repository.*
import com.example.agroledger.di.SeasonDataModule
import com.example.agroledger.domain.model.ExpenseType
import com.example.agroledger.domain.validation.Manual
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
import kotlinx.coroutines.flow.onStart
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
    @BindValue @JvmField val clock: Clock =
        Clock.fixed(java.time.Instant.parse("2026-06-15T12:00:00Z"), java.time.ZoneOffset.UTC)
    private val realSales = SaleRepositoryImpl(db) { clock }
    @Volatile private var failSaleStock = false
    @Volatile private var failSales = false
    @Volatile private var saleGate: CompletableDeferred<Unit>? = null
    private class PendingSaleRead {
        val started = CompletableDeferred<UUID>()
        val release = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
    }
    private val nextSaleRead = java.util.concurrent.atomic.AtomicReference<PendingSaleRead?>()
    private val saleCalls = java.util.concurrent.CopyOnWriteArrayList<SaleInput>()
    @BindValue @JvmField val sales: SaleRepository = object : SaleRepository by realSales {
        override fun observeBySeason(seasonId: UUID) = if (failSales) kotlinx.coroutines.flow.flow<Nothing> {
            throw java.io.IOException()
        } else realSales.observeBySeason(seasonId)

        override fun observeById(id: UUID) = realSales.observeById(id).onStart {
            // Hold just this subscription. Opening the form must start an independent Room read.
            nextSaleRead.getAndSet(null)?.let { pending ->
                pending.started.complete(id)
                try {
                    pending.release.await()
                } finally {
                    pending.stopped.complete(Unit)
                }
            }
        }

        override fun observeStock(cycleIds: Set<UUID>) = if (failSaleStock) kotlinx.coroutines.flow.flow<Nothing> {
            throw java.io.IOException()
        } else realSales.observeStock(cycleIds)

        override suspend fun create(input: SaleInput, consent: SaleConsent?): SaleResult<SaleVersion> {
            saleCalls += input
            saleGate?.await()
            return realSales.create(input, consent)
        }
    }
    @BindValue @JvmField val seasons: SeasonRepository = SeasonRepositoryImpl(db)
    @BindValue @JvmField val crops: CropRepository = CropRepositoryImpl(db)
    @BindValue @JvmField val varieties: VarietyRepository = VarietyRepositoryImpl(db)
    @BindValue @JvmField val cycles: ProductionCycleRepository = ProductionCycleRepositoryImpl(db) { clock }
    @BindValue @JvmField val categories: ExpenseCategoryRepository = ExpenseCategoryRepositoryImpl(db)
    @Volatile private var pendingDetails: CompletableDeferred<Unit>? = null
    @Volatile private var failJournal = false
    private val realExpenses = ExpenseRepositoryImpl(db) { clock }
    private var gate: CompletableDeferred<Unit>? = null
    private val started = CompletableDeferred<Unit>()
    @BindValue @JvmField val expenses: ExpenseRepository = object : ExpenseRepository by realExpenses {
        override fun observeDetailsById(id: UUID): kotlinx.coroutines.flow.Flow<com.example.agroledger.domain.model.ExpenseDetails?> {
            val wait = pendingDetails ?: return realExpenses.observeDetailsById(id)
            return kotlinx.coroutines.flow.flow {
                emit(null)
                wait.await()
                emit(realExpenses.observeDetailsById(id).first())
            }
        }

        override fun observeBySeason(seasonId: UUID) = if (failJournal) kotlinx.coroutines.flow.flow<Nothing> {
            throw java.io.IOException()
        } else realExpenses.observeBySeason(seasonId)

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

    private val winter = UUID.randomUUID()
    private val sameCrop = UUID.randomUUID()
    private val sameNone = UUID.randomUUID()
    private val sameAll = UUID.randomUUID()

    private fun seedReportNames() = runBlocking {
        val today = LocalDate.now(clock)
        val day = today.minusDays(1)
        seasons.create(winter, "Участок", day.minusDays(7), null, null)
        val potato = crops.observeCrops().first().single { it.name == "Картофель" }.id
        val category = categories.observeCategories().first().first().id
        assertTrue(crops.create(sameCrop, "Все культуры") is ProductionResult.Success)
        assertTrue(varieties.create(sameNone, potato, "Без сорта") is ProductionResult.Success)
        assertTrue(varieties.create(sameAll, potato, "Все сорта") is ProductionResult.Success)
        suspend fun position(crop: UUID, variety: UUID?, units: Long) {
            val id = UUID.randomUUID()
            assertTrue(cycles.create(id, winter, crop, variety, units * 100) is ProductionResult.Success)
            val cost = ExpenseInput(UUID.randomUUID(), id, category, ExpenseType.PRODUCTION, units * 100, day, null)
            assertTrue(expenses.create(cost) is ExpenseResult.Success)
            val mass = HarvestInput(UUID.randomUUID(), id, units * 100000, day, null)
            assertTrue(harvests.create(mass) is HarvestResult.Success)
        }
        position(potato, null, 1)
        position(potato, sameNone, 2)
        position(potato, sameAll, 4)
        position(sameCrop, null, 8)
        selection.value = winter
    }

    private fun reportTotals(scope: String, rubles: Int, tonnes: String, hectares: String) {
        see(scope)
        val amount = "$rubles,00 BYN"
        // All expenses are production expenses. Both the total and its component must match.
        compose.waitUntil(15000) { compose.onAllNodesWithText(amount).fetchSemanticsNodes().size == 2 }
        tap("Производство")
        see("$tonnes т")
        see("$hectares га")
        see(scope)
        android.util.Log.i("UXRV01", "scope=$scope | $amount | $tonnes т | $hectares га")
        tap("Финансы")
        compose.waitUntil(15000) { compose.onAllNodesWithText(amount).fetchSemanticsNodes().size == 2 }
    }

    @Test fun analyticsDistinguishesCatalogNamesFromServiceChoices() {
        seedReportNames()
        see("Позиции: 4")
        tap("Аналитика")
        val settings = "Параметры отчёта"
        val potato = "Культура из справочника «Картофель»"
        val namedCrop = "Культура из справочника «Все культуры»"
        val namedNone = "Сорт из справочника «Без сорта»"
        val namedAll = "Сорт из справочника «Все сорта»"
        fun choose(field: String, option: String, expected: String) {
            dialog(field)
            dialog(option)
            find(dialogAction(expected))
        }
        reportTotals("Все культуры · Все сорта", 15, "1,5", "0,15")
        tap(settings)
        choose("Культура: Все культуры", potato, potato)
        dialog("Применить")
        reportTotals("$potato · Все сорта", 7, "0,7", "0,07")
        tap(settings)
        choose("Сорт: Все сорта", "Без сорта", "Сорт: Без сорта")
        dialog("Применить")
        reportTotals("$potato · Без сорта", 1, "0,1", "0,01")
        tap(settings)
        choose("Сорт: Без сорта", namedNone, namedNone)
        dialog("Отмена")
        reportTotals("$potato · Без сорта", 1, "0,1", "0,01")
        tap(settings)
        choose("Сорт: Без сорта", namedNone, namedNone)
        dialog("Применить")
        reportTotals("$potato · $namedNone", 2, "0,2", "0,02")
        runBlocking { assertTrue(varieties.update(sameNone, "Янтарь") is ProductionResult.Success) }
        see("$potato · Сорт из справочника «Янтарь»")
        runBlocking { assertTrue(varieties.update(sameNone, "Без сорта") is ProductionResult.Success) }
        compose.activityRule.scenario.recreate()
        selected("Аналитика")
        reportTotals("$potato · $namedNone", 2, "0,2", "0,02")
        tap(settings)
        choose(namedNone, namedAll, namedAll)
        dialog("Применить")
        reportTotals("$potato · $namedAll", 4, "0,4", "0,04")
        tap(settings)
        choose(namedAll, "Все сорта", "Сорт: Все сорта")
        dialog("Применить")
        reportTotals("$potato · Все сорта", 7, "0,7", "0,07")
        tap(settings)
        choose(potato, namedCrop, namedCrop)
        dialog("Применить")
        reportTotals("$namedCrop · Все сорта", 8, "0,8", "0,08")
        runBlocking { assertTrue(crops.update(sameCrop, "Летняя") is ProductionResult.Success) }
        see("Культура из справочника «Летняя» · Все сорта")
        runBlocking { assertTrue(crops.update(sameCrop, "Все культуры") is ProductionResult.Success) }
        see("$namedCrop · Все сорта")
        tap("Журнал")
        find(hasText(searchField) and hasSetTextAction()).performTextReplacement("Несуществующая запись")
        find(hasText(searchField) and hasText("Несуществующая запись") and hasSetTextAction())
        tap("Аналитика")
        reportTotals("$namedCrop · Все сорта", 8, "0,8", "0,08")
        tap(settings)
        choose(namedCrop, "Все культуры", "Культура: Все культуры")
        dialog("Применить")
        reportTotals("Все культуры · Все сорта", 15, "1,5", "0,15")
        assertEquals(winter, selection.value)
        tap("Журнал")
        find(hasText(searchField) and hasText("Несуществующая запись") and hasSetTextAction())
    }

    @Test fun analyticsExplicitAllSeasonsDraftFocusRecreationAndIndependentWorkSeason() {
        val one = seed(costs = 1)
        val two = seed("Теплица", costs = 2)
        see("Сезон не выбран")
        tap("Аналитика")
        selected("Аналитика")
        compose.onNode(action).assertDoesNotExist()
        see("Выберите сезон или все сезоны. Рабочий сезон не изменится.")
        val settings = "Параметры отчёта"
        val stale = capture(button(settings))
        val keys = InstrumentationRegistry.getInstrumentation()
        keys.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        tap(settings)
        find(dialogAction("Отмена") and isFocused())
        keys.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        find(isFocused() and hasAnyAncestor(isDialog()))
        keys.sendKeySync(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON))
        keys.sendKeySync(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON))
        find(isFocused() and hasAnyAncestor(isDialog()))
        dialog("Сезон: Выбрать сезон")
        dialog("Все сезоны")
        find(dialogAction("Сезон: Все сезоны") and isFocused())
        val oldApply = capture(dialogAction("Применить"))
        Espresso.pressBack()
        find(button(settings) and isFocused())
        compose.runOnIdle { stale() }
        compose.onNode(isDialog()).assertDoesNotExist()
        tap(settings)
        compose.runOnIdle { oldApply() }
        find(dialogAction("Применить")).assertIsNotEnabled()
        dialog("Сезон: Выбрать сезон")
        dialog("Все сезоны")
        dialog("Культура: Все культуры")
        dialog("Культура из справочника «Картофель»")
        dialog("Сорт: Все сорта")
        dialog("Без сорта")
        dialog("Применить")
        see("5,00 BYN")
        find(hasText("Финансы") and isSelected())
        assertNull(selection.value)
        tap("Производство")
        see("0,02 га")
        selection.value = one
        compose.activityRule.scenario.recreate()
        selected("Аналитика")
        find(hasText("Производство") and isSelected())
        see("Все сезоны")
        see("0,02 га")
        Espresso.pressBack()
        selected("Обзор")
        see("Поле · Активный")
        selection.value = two
        see("Теплица · Активный")
        tap("Аналитика")
        see("0,02 га")
        tap("Финансы")
        see("5,00 BYN")
        assertEquals(two, selection.value)
    }

    @Test fun analyticsFirstEntryRetryModeIndependenceRotationAndStaleOwners() {
        val first = seed(costs = 1)
        val second = seed("Осень", costs = 2)
        selection.value = first
        see("Позиции: 1")
        selection.value = second
        see("Осень · Активный")
        failJournal = true
        tap("Аналитика")
        see("Не удалось загрузить данные")
        val retry = capture(button("Повторить"))
        tap("Производство")
        see("0,01 га")
        failJournal = false
        tap("Финансы")
        see("3,00 BYN")
        val settings = capture(button("Параметры отчёта"))
        tap("Обзор")
        selection.value = first
        see("Поле · Активный")
        tap("Аналитика")
        see("3,00 BYN")
        compose.runOnIdle { retry(); settings() }
        compose.onNode(isDialog()).assertDoesNotExist()
        see("Осень · Активный")
        compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(15000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        try {
            find(hasText("3,00 BYN")).performScrollTo().assertIsDisplayed()
            selected("Аналитика")
            tap("Параметры отчёта")
            dialog("Сбросить фильтры")
            dialog("Отмена")
            see("3,00 BYN")
        } finally {
            compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        }
        // Do not let Compose wait for a frame from the detached landscape decor.
        compose.waitUntil(15000) {
            compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                compose.activity.window.decorView.hasWindowFocus()
        }
        failJournal = true
        tap("Обзор")
        tap("Аналитика")
        see("Не удалось загрузить данные")
        failJournal = false
        tap("Повторить")
        see("3,00 BYN")
    }

    @Test fun overviewMixedRecentEditSaveF05DeleteAndReturnToFilteredJournal() {
        val id = seed(costs = 1)
        val cost = runBlocking { expenses.observeBySeason(id).first().items.first().expense }
        runBlocking {
            val now = clock.instant()
            db.harvestDao().insert(HarvestInput(cost.id, cost.cycleId, 1200, cost.date, "Копка").toEntity(now, now))
            assertEquals(1200L, harvests.observeById(cost.id).first()!!.weightGrams)
        }
        selection.value = id
        see("Позиции: 1")
        tap("Журнал")
        type(searchField, "Строка 0")
        see("Всего расходов: 1,00 BYN")
        tap("Обзор")
        val harvest = hasTestTag("harvest:${cost.id}")
        val expense = hasTestTag("expense:${cost.id}")
        find(list).performScrollToNode(harvest)
        val beforeSheet = capture(harvest)
        find(action).performScrollTo().performClick()
        tap("Отмена")
        compose.runOnIdle { beforeSheet() }
        selected("Обзор")
        find(list).performScrollToNode(harvest)
        val old = capture(harvest)
        find(harvest).performClick()
        compose.onAllNodes(tab).assertCountEquals(0)
        see("Редактирование сбора")
        type("Сколько собрали?", "0,002")
        tap("Сохранить")
        selected("Обзор")
        compose.runOnIdle { old() }
        selected("Обзор")
        tap("Открыть запись")
        see("Редактирование сбора")
        see("0,002")
        tap("Назад")
        selected("Обзор")
        find(list).performScrollToNode(expense)
        find(expense).performClick()
        see("Редактирование расхода")
        find(button("Удалить расход")).performScrollTo().performClick()
        dialog("Отмена")
        find(button("Удалить расход")).performScrollTo().performClick()
        dialog("Удалить")
        selected("Обзор")
        runBlocking {
            assertNull(expenses.observeById(cost.id).first())
            assertEquals(2000L, harvests.observeById(cost.id).first()!!.weightGrams)
        }
        find(list).performScrollToNode(hasText("Весь журнал"))
        tap("Весь журнал")
        selected("Журнал")
        find(hasText(searchField) and hasText("Строка 0") and hasSetTextAction())
        assertEquals(id, selection.value)
    }

    private fun metric(label: String, value: String) {
        val group = hasAnyAncestor(hasTestTag("metric:$label"))
        find(group and hasText(label))
        find(group and (hasText(value) or hasContentDescription(value))).performScrollTo().assertIsDisplayed()
    }

    @Test fun overviewSaleRetryEqualIdsEditAndReturnToJournalSelection() {
        val season = seed()
        val id = UUID.randomUUID()
        val date = LocalDate.now(clock)
        val cycle = runBlocking {
            val cycle = cycles.observeProductionCycles(season).first().single().id
            val category = categories.observeCategories().first().first().id
            assertTrue(expenses.create(ExpenseInput(id, cycle, category, ExpenseType.PRODUCTION, 100, date,
                "Предоплата")) is ExpenseResult.Success)
            val now = clock.instant()
            db.harvestDao().insert(HarvestInput(id, cycle, 100000, date, "Копка").toEntity(now, now))
            assertTrue(sales.create(SaleInput(id, cycle, Manual(60000), 500, date, "Торг")) is SaleResult.Success)
            cycle
        }
        failSales = true
        selection.value = season
        see("Последние операции недоступны")
        val tag = hasTestTag("sale:$id")
        compose.onNode(tag).assertDoesNotExist()
        compose.onNodeWithTag("expense:$id").assertDoesNotExist()
        failSales = false
        saleTap("Повторить")
        metric("Собрано", "0,1 т")
        metric("Продано", "0,06 т")
        metric("Остаток", "0,04 т")
        metric("Выручка", "300,00 BYN")
        tap("Журнал")
        saleTap("Повторить")
        see("Всего урожая: 0,1 т")
        see("Продано: 0,06 т")
        see("Выручка: 300,00 BYN")
        tap("Культуры")
        tap("Без сорта")
        metric("Общий урожай", "0,1 т")
        metric("Продано", "0,06 т")
        metric("Остаток", "0,04 т")
        metric("Выручка", "300,00 BYN")
        tap("Назад")
        tap("Журнал")
        tap("Расходы")
        tap("Фильтры")
        dialog("Производственный")
        dialog("Применить")
        type(searchField, "предоплата")
        see("Всего расходов: 1,00 BYN")
        tap("Обзор")
        fun orderedRows() {
            find(list).performScrollToIndex(1)
            val top = listOf("expense", "harvest", "sale").map {
                find(hasTestTag("$it:$id")).fetchSemanticsNode().boundsInRoot.top
            }
            assertTrue(top[0] < top[1] && top[1] < top[2])
        }
        orderedRows()
        val stale = capture(tag)
        find(tag).performScrollTo().performClick()
        see("Редактирование продажи")
        find(hasSetTextAction() and hasText("Торг"))
        type("Цена, BYN/кг", "4")
        saleTap("Сохранить")
        see("Продажа записана")
        selected("Обзор")
        compose.runOnIdle { stale() }
        selected("Обзор")
        find(list).performScrollToIndex(0)
        metric("Выручка", "240,00 BYN")
        orderedRows()
        runBlocking {
            val saved = sales.observeById(id).first()!!.entry
            assertEquals(2L, saved.revision)
            assertEquals(cycle, saved.sale.cycleId)
            assertEquals(24000L, saved.sale.amountKopecks)
            assertEquals(100L, expenses.observeById(id).first()!!.amountKopecks)
            assertEquals(100000L, harvests.observeById(id).first()!!.weightGrams)
        }
        find(list).performScrollToNode(hasText("Весь журнал"))
        tap("Весь журнал")
        selected("Журнал")
        find(list).performScrollToIndex(0)
        find(hasText("Расходы") and isSelected())
        assertEquals("предоплата", queryValue())
        tap("Фильтры")
        find(dialogAction("Производственный")).assertIsSelected()
        dialog("Отмена")
        assertEquals(season, selection.value)
    }

    @Test fun overviewWithholdsMixedRowsUntilExpenseRetryWithoutLosingHarvest() {
        val id = seed(costs = 1)
        val cost = runBlocking { expenses.observeBySeason(id).first().items.first().expense }
        runBlocking {
            assertTrue(harvests.create(HarvestInput(cost.id, cost.cycleId, 70000, cost.date, "Копка")) is HarvestResult.Success)
        }
        failJournal = true
        selection.value = id
        see("Последние операции недоступны")
        metric("Собрано", "0,07 т")
        compose.onNodeWithTag("harvest:${cost.id}").assertDoesNotExist()
        failJournal = false
        saleTap("Повторить")
        find(list).performScrollToNode(hasTestTag("harvest:${cost.id}"))
        see("Копка")
        find(list).performScrollToNode(hasTestTag("expense:${cost.id}"))
    }

    @Test fun noAutomaticSelectionAndStaleRootAndSheetClicksCannotOpenForms() {
        see("Сезонов пока нет")
        find(action).assertIsNotEnabled()
        val full = seed()
        val empty = seed("Пустой", 0)
        see("Сезон не выбран")
        assertNull(selection.value)
        find(action).assertIsNotEnabled()
        selection.value = empty
        see("Позиции: 0")
        find(action and isEnabled()).performClick()
        find(button("Расход")).assertIsNotEnabled()
        find(button("Урожай")).assertIsNotEnabled()
        find(button("Продажа")).assertIsEnabled()
        tap("Отмена")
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
        val oldSale = capture(button("Добавить продажу"))
        selection.value = empty
        see("Пустой · Активный")
        see("В этом сезоне пока нет позиций")
        compose.onNodeWithText("Что добавить?").assertDoesNotExist()
        find(action and isEnabled()).performClick()
        compose.runOnIdle { oldSale(); choose() }
        see("Что добавить?")
        val sheetButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        find(button("Расход") and sheetButton).assertIsNotEnabled()
        find(button("Урожай") and sheetButton).assertIsNotEnabled()
        find(button("Добавить продажу")).assertIsEnabled()
        tap("Отмена")
        selection.value = full
        see("Поле · Активный")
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
        find(button("кг") and isSelected())
        compose.onNodeWithText("Эквивалент:", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Всего собрано после записи").assertDoesNotExist()
        tap("Сохранить")
        see("Укажите массу в целых килограммах.")
        see("1,23")
        runBlocking { assertTrue(harvests.observeBySeason(season).first().items.isEmpty()) }
        type("Сколько собрали?", "123")
        see("Эквивалент: 0,123 т")
        see("Всего собрано после записи")
        compose.onNodeWithText("Укажите массу в целых килограммах.").assertDoesNotExist()
        tap("Сохранить")
        selected("Обзор")
        runBlocking { assertEquals(123000L, harvests.observeBySeason(season).first().items.single().harvest.weightGrams) }
        tap("Журнал")
        see("Всего расходов: 2,05 BYN")
        see("Всего урожая: 0,123 т")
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
        tap(total) // Expand the compact breakdown before exercising stale draft callbacks.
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
        for (label in listOf("Расход", "Урожай", "Продажа", "Отмена")) {
            find(hasText(label) and isFocused())
            key(KeyEvent.KEYCODE_TAB)
        }
        find(hasText("Расход") and isFocused())
        find(hasText("Отмена") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        find(action and isFocused())
        selected("Обзор")
        selection.value = seed("Пустой", 0)
        see("Позиции: 0")
        find(action and isEnabled()).performSemanticsAction(SemanticsActions.RequestFocus)
        key(KeyEvent.KEYCODE_ENTER)
        find(button("Продажа") and isFocused())
        key(KeyEvent.KEYCODE_TAB)
        find(button("Отмена") and isFocused())
        key(KeyEvent.KEYCODE_TAB)
        find(button("Продажа") and isFocused())
        find(button("Отмена")).performSemanticsAction(SemanticsActions.OnClick)
        find(action and isFocused())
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

    // Historical gram precision is seeded directly in this test's in-memory database.
    private fun saleHarvest(season: UUID, grams: Long): UUID = runBlocking {
        val cycle = cycles.observeProductionCycles(season).first().single().id
        val now = clock.instant()
        db.harvestDao().insert(HarvestInput(UUID.randomUUID(), cycle, grams, LocalDate.now(clock), null).toEntity(now, now))
        cycle
    }

    private fun saleTap(text: String) {
        val matcher = button(text) and isEnabled()
        val node = find(matcher)
        if (compose.onAllNodes(matcher and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty()) {
            node.performScrollTo()
        }
        node.performClick()
    }

    private fun saleFromCard() {
        see("Позиции: 1")
        tap("Культуры")
        tap("Без сорта")
        saleTap("Продать")
        see("Новая продажа")
        see("Позиция: Картофель · Без сорта")
    }

    @Test fun emptyWorkingSeasonSellsArchivedHarvestAndOpensSaleOnly() {
        val archived = seed("Прошлый")
        val cycle = saleHarvest(archived, 3000)
        runBlocking {
            assertTrue(seasons.complete(archived) is SeasonMutationResult.Success)
            assertTrue(seasons.archive(archived) is SeasonMutationResult.Success)
        }
        val empty = seed("Пустой", 0)
        selection.value = empty
        see("Позиции: 0")
        find(action and isEnabled()).performClick()
        val open = capture(button("Продажа"))
        compose.runOnIdle { open(); open() }
        see("В этом сезоне нет позиций с остатком. Можно выбрать другой сезон.")
        saleTap("Сезон продажи: Пустой · Активный")
        dialog("Прошлый · Архивный")
        saleTap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        see("Доступно для продажи")
        type("Масса продажи", "2")
        type("Цена, BYN/кг", "1,25")
        see("2,50 BYN")
        saleTap("Сохранить")
        find(hasText("Прошлый · Архивный") and hasAnyAncestor(isDialog()))
        runBlocking { assertTrue(sales.observeBySeason(archived).first().items.isEmpty()) }
        dialog("Подтвердить")
        see("Продажа записана в сезон Прошлый")
        val saved = runBlocking { sales.observeBySeason(archived).first().items.single().entry.sale }
        assertEquals(cycle, saved.cycleId)
        assertEquals(250L, saved.amountKopecks)
        assertEquals(listOf(saved.id, saved.id), saleCalls.map { it.id })
        val edit = capture(button("Открыть запись"))
        compose.runOnIdle { edit(); edit() }
        see("Редактирование продажи")
        find(hasSetTextAction() and hasText("0,002"))
        see("Сезон продажи: Прошлый · Архивный")
        tap("Назад")
        selected("Обзор")
        compose.runOnIdle { edit(); open() }
        see("Позиции: 0")
        assertEquals(empty, selection.value)
        compose.onNodeWithText("Открыть запись").assertDoesNotExist()
    }

    @Test fun saleFromFilteredJournalPreservesQueryModeAndFilter() {
        val season = seed(costs = 1)
        saleHarvest(season, 5000)
        selection.value = season
        see("Позиции: 1")
        tap("Журнал")
        tap("Расходы")
        tap("Фильтры")
        dialog("Производственный")
        dialog("Применить")
        type(searchField, "Строка 0")
        see("Всего расходов: 1,00 BYN")
        find(action).performScrollTo()
        val before = offset()
        find(action).performClick()
        tap("Добавить продажу")
        saleTap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        see("Доступно для продажи")
        type("Масса продажи", "1,0")
        see("Укажите массу в целых килограммах.")
        type("Цена, BYN/кг", "2")
        find(button("Сохранить")).assertIsNotEnabled()
        type("Масса продажи", "1")
        saleTap("Сохранить")
        see("Продажа записана")
        selected("Журнал")
        find(hasText("Расходы") and isSelected())
        find(hasSetTextAction() and hasText("Строка 0"))
        see("Всего расходов: 1,00 BYN")
        assertEquals(before, offset(), 0.001f)
        see("В этом режиме журнала записи такого типа скрыты.")
        compose.onNodeWithText("Запись не подходит под выбранные фильтры журнала.").assertDoesNotExist()
        assertEquals(1000L, runBlocking { sales.observeBySeason(season).first().items.single().entry.sale.weightGrams })
        tap("Фильтры")
        find(dialogAction("Производственный")).assertIsSelected()
        dialog("Отмена")
    }

    @Test fun saleCommentOutsideSearchWaitsForExactReadAndAllowsImmediateReopen() {
        val season = seed()
        val cycle = saleHarvest(season, 5000)
        val id = UUID.randomUUID()
        runBlocking {
            val input = SaleInput(id, cycle, Manual(1000), 260, LocalDate.now(clock), "Утренний рынок")
            assertTrue(sales.create(input) is SaleResult.Success)
            assertTrue(sales.create(input.copy(id = UUID.randomUUID(), comment = "Другая")) is SaleResult.Success)
        }
        selection.value = season
        see("Позиции: 1")
        tap("Журнал")
        tap("Продажи")
        type(searchField, "рынок")
        val tag = hasTestTag("sale:$id") and hasClickAction()
        see("Выручка: 2,60 BYN")
        find(list).performScrollToNode(tag)
        find(tag).performClick()
        see("Редактирование продажи")
        find(hasSetTextAction() and hasText("Утренний рынок") and isEnabled()).performScrollTo()
        type("Комментарий (необязательно)", "Вечерняя доставка")

        fun saveWithReadHeld(pending: PendingSaleRead) {
            nextSaleRead.set(pending)
            saleTap("Сохранить")
            see("Продажа записана")
            compose.waitUntil(10000) { pending.started.isCompleted }
            assertEquals(id, runBlocking { pending.started.await() })
            find(button("Открыть запись")).assertIsEnabled()
            compose.onNodeWithText(outside).assertDoesNotExist()
            find(list).performScrollToNode(hasText("Ничего не найдено"))
            compose.onNode(tag).assertDoesNotExist()
        }
        fun reopen() {
            saleTap("Открыть запись")
            see("Редактирование продажи")
            find(hasSetTextAction() and hasText("Вечерняя доставка"))
        }
        val first = PendingSaleRead()
        try {
            saveWithReadHeld(first)
        } finally {
            first.release.complete(Unit)
        }
        see(outside)
        reopen()
        // A no-op edit returns the same revision. The previous answer must not carry over.
        val second = PendingSaleRead()
        try {
            saveWithReadHeld(second)
            reopen()
            compose.waitUntil(10000) { second.stopped.isCompleted }
        } finally {
            second.release.complete(Unit)
        }
        tap("Назад")
        selected("Журнал")
        find(list).performScrollToIndex(0)
        find(hasText("Продажи") and isSelected())
        find(hasSetTextAction() and hasText("рынок"))
        find(list).performScrollToNode(hasText("Ничего не найдено"))
        val version = runBlocking { realSales.observeById(id).first()!!.entry }
        assertEquals(2L, version.revision)
        assertEquals("Вечерняя доставка", version.sale.comment)
        assertEquals(season, selection.value)
    }

    @Test fun movedSaleExplainsPositionFilterAndHistoryUsesIndependentSelection() {
        val season = seed(count = 2)
        val positions = runBlocking { cycles.observeDetails(season).first() }
        val from = positions.single { it.cropName == "Картофель" }
        val to = positions.single { it.cropName != "Картофель" }
        val id = UUID.randomUUID()
        runBlocking {
            val now = clock.instant()
            val date = LocalDate.now(clock)
            for (position in positions) {
                val input = HarvestInput(UUID.randomUUID(), position.cycle.id, 3000, date, null)
                db.harvestDao().insert(input.toEntity(now, now))
            }
            val input = SaleInput(id, from.cycle.id, Manual(1000), 200, date, "Ярмарка")
            assertTrue(sales.create(input) is SaleResult.Success)
        }
        selection.value = season
        see("Позиции: 2")
        tap("Журнал")
        tap("Продажи")
        tap("Фильтры")
        dialog("Позиция: Все")
        dialog("Картофель · Без сорта")
        dialog("Применить")
        type(searchField, "ярмарка")
        val tag = hasTestTag("sale:$id") and hasClickAction()
        see("Выручка: 2,00 BYN")
        find(list).performScrollToNode(tag)
        find(tag).performClick()
        see("Редактирование продажи")
        saleTap("Позиция: Картофель · Без сорта")
        dialog(to.cropName + " · Без сорта")
        saleTap("Сохранить")
        see("Продажа записана")
        see("Запись не подходит под выбранные фильтры журнала.")
        compose.onNodeWithText(outside).assertDoesNotExist()
        fun checkSelection() {
            selected("Журнал")
            find(list).performScrollToIndex(0)
            find(hasText("Продажи") and isSelected())
            find(hasSetTextAction() and hasText("ярмарка"))
            find(hasContentDescription("Снять фильтр Позиция: Картофель · Без сорта"))
            find(list).performScrollToNode(hasText("Ничего не найдено"))
            compose.onNode(tag).assertDoesNotExist()
        }
        checkSelection()
        assertEquals(to.cycle.id, runBlocking { sales.observeById(id).first()!!.entry.sale.cycleId })
        tap("Культуры")
        find(button("Без сорта") and hasText(to.cropName)).performClick()
        tap("История")
        find(hasText("Все") and isSelected())
        assertEquals("", queryValue())
        type(searchField, "ярм")
        find(list).performScrollToNode(tag)
        find(tag and hasText("Ярмарка"))
        tap("Назад")
        see("Управление выращиванием")
        tap("Назад")
        tap("Журнал")
        checkSelection()
        assertEquals(season, selection.value)
    }

    @Test fun soldOutSaleEditFromJournalAndDeleteFromHistoryPreserveFiltersAndRejectOldClicks() {
        val season = seed(costs = 1)
        val cost = runBlocking { expenses.observeBySeason(season).first().items.first().expense }
        val id = cost.id
        val cycle = cost.cycleId
        runBlocking {
            val now = clock.instant()
            db.harvestDao().insert(HarvestInput(id, cycle, 2000, cost.date, "Сбор").toEntity(now, now))
            val input = SaleInput(id, cycle, Manual(2000), 260, cost.date, "Рынок утром")
            assertTrue(sales.create(input) is SaleResult.Success)
            assertEquals(0.toBigInteger(), sales.observeStock(setOf(cycle)).first()[cycle])
        }
        selection.value = season
        see("Позиции: 1")
        tap("Журнал")
        tap("Продажи")
        tap("Фильтры")
        dialog("Позиция: Все")
        dialog("Картофель · Без сорта")
        dialog("Применить")
        type(searchField, "рынок")
        val tag = hasTestTag("sale:$id") and hasClickAction()
        val chip = hasContentDescription("Снять фильтр Позиция: Картофель · Без сорта")
        fun rowAction(): () -> Boolean {
            find(list).performScrollToNode(tag)
            return capture(tag and hasText("Рынок утром") and hasText("Продажа"))
        }
        see("Выручка: 5,20 BYN")
        val oldMode = rowAction()
        find(list).performScrollToIndex(0)
        tap("Расходы")
        tap("Продажи")
        compose.runOnIdle { oldMode() }
        selected("Журнал")
        find(chip)
        val underDialog = rowAction()
        find(list).performScrollToIndex(0)
        tap("Фильтры")
        compose.runOnIdle { underDialog() }
        dialog("Отмена")
        compose.runOnIdle { underDialog() }
        val edit = rowAction()
        compose.runOnIdle { edit(); edit() }
        see("Редактирование продажи")
        find(hasSetTextAction() and hasText("Рынок утром"))
        type("Цена, BYN/кг", "3")
        saleTap("Сохранить")
        see("Продажа записана")
        compose.runOnIdle { edit() }
        selected("Журнал")
        find(list).performScrollToIndex(0)
        find(hasText("Продажи") and isSelected())
        find(hasSetTextAction() and hasText("рынок"))
        find(chip)
        find(list).performScrollToNode(hasText("Выручка: 6,00 BYN"))
        see("Продано: 0,002 т")
        runBlocking {
            val version = sales.observeById(id).first()!!.entry
            assertEquals(2L, version.revision)
            assertEquals(600L, version.sale.amountKopecks)
            assertEquals(300L, version.sale.priceKopecksPerKg)
            assertEquals(cost, expenses.observeById(id).first())
            assertEquals(2000L, harvests.observeById(id).first()!!.weightGrams)
        }
        tap("Культуры")
        tap("Без сорта")
        tap("История")
        find(hasText("Все") and isSelected())
        see("Выручка: 6,00 BYN")
        type(searchField, "утром")
        val cancel = rowAction()
        compose.runOnIdle { cancel() }
        see("Редактирование продажи")
        find(hasSetTextAction() and hasText("Рынок утром"))
        tap("Назад")
        see("История")
        compose.runOnIdle { cancel() }
        val delete = rowAction()
        compose.runOnIdle { delete(); delete() }
        see("Редактирование продажи")
        saleTap("Удалить продажу")
        find(hasText("6,00 BYN") and hasAnyAncestor(isDialog()))
        dialog("Удалить")
        see("История")
        see("Ничего не найдено")
        compose.runOnIdle { delete(); edit() }
        find(hasSetTextAction() and hasText("утром"))
        see("Выручка: 0,00 BYN")
        compose.onNode(tag).assertDoesNotExist()
        runBlocking {
            assertNull(sales.observeById(id).first())
            assertTrue(sales.observeByCycle(cycle).first().items.isEmpty())
            assertTrue(sales.observeBySeason(season).first().items.isEmpty())
            assertEquals(2000.toBigInteger(), sales.observeStock(setOf(cycle)).first()[cycle])
        }
        tap("Назад")
        see("Управление выращиванием")
        tap("Назад")
        tap("Журнал")
        find(list).performScrollToIndex(0)
        find(hasText("Продажи") and isSelected())
        find(hasSetTextAction() and hasText("рынок"))
        find(chip)
        find(list).performScrollToNode(hasText("Продаж пока нет"))
        see("Продано: 0 т")
        see("Выручка: 0,00 BYN")
        assertEquals(season, selection.value)
    }

    @Test fun cardStockRetryAllThenEditAndDeleteRestoresAction() {
        val season = seed()
        val cycle = saleHarvest(season, 1500)
        failSaleStock = true
        selection.value = season
        see("Позиции: 1")
        tap("Культуры")
        tap("Без сорта")
        see("Не удалось загрузить остаток урожая")
        find(button("Продать")).assertIsNotEnabled()
        find(button("Добавить урожай")).assertIsEnabled()
        failSaleStock = false
        saleTap("Повторить")
        metric("Общий урожай", "0,0015 т")
        metric("Остаток", "0,0015 т")
        metric("Продано", "0 т")
        metric("Выручка", "0,00 BYN")
        val sell = capture(button("Продать") and isEnabled())
        compose.runOnIdle { sell(); sell() }
        see("Доступно для продажи")
        saleTap("Продать весь остаток")
        type("Цена, BYN/кг", "2")
        see("3,00 BYN")
        saleTap("Сохранить")
        see("Продажа записана")
        see("Нет остатка для продажи")
        metric("Продано", "0,0015 т")
        metric("Остаток", "0 т")
        metric("Выручка", "3,00 BYN")
        find(button("Продать")).assertIsNotEnabled()
        compose.runOnIdle { sell() }
        saleTap("Открыть запись")
        find(hasSetTextAction() and hasText("0,0015"))
        type("Цена, BYN/кг", "4")
        saleTap("Сохранить")
        see("Продажа записана")
        val saved = runBlocking { sales.observeByCycle(cycle).first().items.single().entry }
        assertEquals(2L, saved.revision)
        assertEquals(1500L, saved.sale.weightGrams)
        assertEquals(600L, saved.sale.amountKopecks)
        metric("Выручка", "6,00 BYN")
        saleTap("Открыть запись")
        see("Доступно для продажи")
        type("Масса продажи", "0,0005")
        saleTap("Удалить продажу")
        find(hasText("Картофель · Без сорта") and hasAnyAncestor(isDialog()))
        find(hasText("0,0015 т") and hasAnyAncestor(isDialog()))
        find(hasText("6,00 BYN") and hasAnyAncestor(isDialog()))
        dialog("Удалить")
        find(button("Продать") and isEnabled())
        metric("Продано", "0 т")
        metric("Остаток", "0,0015 т")
        metric("Выручка", "0,00 BYN")
        compose.onNodeWithText("Открыть запись").assertDoesNotExist()
        runBlocking {
            assertTrue(sales.observeByCycle(cycle).first().items.isEmpty())
            assertEquals(1500.toBigInteger(), sales.observeStock(setOf(cycle)).first()[cycle])
        }
    }

    @Test fun saleMoveRequiresBothClosedSeasonsAndRejectsOldPicker() {
        val first = seed()
        val other = seed("Другой")
        val from = saleHarvest(first, 2000)
        val to = saleHarvest(other, 3000)
        runBlocking {
            assertTrue(seasons.complete(other) is SeasonMutationResult.Success)
            assertTrue(seasons.archive(other) is SeasonMutationResult.Success)
        }
        selection.value = first
        saleFromCard()
        type("Масса продажи", "1")
        type("Цена, BYN/кг", "2")
        saleTap("Сохранить")
        saleTap("Открыть запись")
        see("Редактирование продажи")
        see("Доступно для продажи")
        val id = runBlocking {
            assertTrue(seasons.complete(first) is SeasonMutationResult.Success)
            sales.observeByCycle(from).first().items.single().entry.sale.id
        }
        val picker = "Сезон продажи: Поле · Завершённый"
        saleTap(picker)
        val stale = capture(dialogAction("Другой · Архивный"))
        dialog("Отмена")
        saleTap(picker)
        find(dialogAction("Другой · Архивный"))
        compose.runOnIdle { stale() }
        dialog("Другой · Архивный")
        saleTap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        see("Поле · Картофель · Без сорта")
        see("Другой · Картофель · Без сорта")
        saleTap("Сохранить")
        find(hasText("Поле · Завершённый") and hasAnyAncestor(isDialog()))
        find(hasText("Другой · Архивный") and hasAnyAncestor(isDialog()))
        assertEquals(from, runBlocking { sales.observeById(id).first()!!.entry.sale.cycleId })
        dialog("Подтвердить")
        see("Продажа записана в сезон Другой")
        assertEquals(first, selection.value)
        runBlocking {
            assertEquals(to, sales.observeById(id).first()!!.entry.sale.cycleId)
            assertEquals(mapOf(from to 2000.toBigInteger(), to to 2000.toBigInteger()),
                sales.observeStock(setOf(from, to)).first())
        }
        saleTap("Открыть запись")
        saleTap("Удалить продажу")
        dialog("Удалить")
        find(hasText("Другой · Архивный") and hasAnyAncestor(isDialog()))
        assertNotNull(runBlocking { sales.observeById(id).first() })
        dialog("Подтвердить")
        find(button("Продать") and isEnabled())
        assertNull(runBlocking { sales.observeById(id).first() })
    }

    private fun checkSaleSaveWithIme(price: SemanticsNodeInteraction, report: (String) -> Unit) {
        data class Frame(
            val id: Int, val scrollParent: Int?, val safe: Rect, val viewport: Rect,
            val raw: Rect, val clipped: Rect, val window: String,
        )

        val root = requireNotNull(price.fetchSemanticsNode().root)
        val view = root as View
        val decor = view.rootView as ViewGroup
        val observer = compose.runOnUiThread { View(decor.context) }
        val animations = mutableSetOf<WindowInsetsAnimation>()
        val matcher = button("Сохранить") and isEnabled()
        val ime = WindowInsets.Type.ime()
        var last = "waiting for price input"
        var previous: Frame? = null
        var consecutive = 0
        var scrolled = false

        fun nodes(node: SemanticsNode): Sequence<SemanticsNode> = sequence {
            yield(node)
            node.children.forEach { yieldAll(nodes(it)) }
        }

        // All rectangles are in window pixels. An off-screen action is valid before scrolling.
        fun sample(): Frame? {
            val insets = view.rootWindowInsets
            val orientation = view.resources.configuration.orientation
            val bottom = insets.getInsets(ime).bottom
            val visible = insets.isVisible(ime)
            val layout = view.isLayoutRequested || decor.isLayoutRequested
            val window = "orientation=$orientation size=${decor.width}x${decor.height} " +
                "ime=$visible bottom=$bottom animations=${animations.size} layout=$layout"
            val edges = insets.getInsets(ime or WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val safe = Rect(edges.left.toFloat(), edges.top.toFloat(),
                (decor.width - edges.right).toFloat(), (decor.height - edges.bottom).toFloat())
            val actions = nodes(root.semanticsOwner.rootSemanticsNode).filter { matcher.matches(it) }.toList()
            last = "$window safe=$safe actions=${actions.size}"
            val action = actions.singleOrNull() ?: return null
            val parent = generateSequence(action.parent) { it.parent }.firstOrNull { hasScrollAction().matches(it) }
            val viewport = parent?.boundsInWindow ?: safe
            val frame = Frame(action.id, parent?.id, safe, viewport,
                Rect(action.positionInWindow, action.size.toSize()), action.boundsInWindow, window)
            last = frame.toString()
            return frame.takeIf {
                orientation == Configuration.ORIENTATION_LANDSCAPE && view.hasWindowFocus() &&
                    visible && bottom > 0 && animations.isEmpty() && !layout && !viewport.isEmpty
            }
        }

        // Count actual pre-draw frames, not polls of the test clock.
        var drawFailure: Throwable? = null
        val draw = ViewTreeObserver.OnPreDrawListener {
            if (drawFailure == null) try {
                val current = sample()
                consecutive = if (current == null) 0 else if (current == previous) consecutive + 1 else 1
                previous = current
            } catch (failure: Throwable) {
                drawFailure = failure // Propagate on the test thread, with the most recent geometry.
            }
            true
        }
        fun awaitStable(stage: String): Frame {
            compose.runOnUiThread { consecutive = 0 }
            var result: Frame? = null
            compose.waitUntil(10000) {
                result = compose.runOnUiThread {
                    drawFailure?.let { throw it }
                    view.postInvalidateOnAnimation()
                    previous?.takeIf { consecutive >= 3 && it == sample() }
                }
                result != null
            }
            val frame = requireNotNull(result)
            val placement = if (frame.scrollParent == null) "sticky" else "scroll"
            report("$stage placement=$placement scrolled=$scrolled $frame")
            return frame
        }

        compose.runOnUiThread {
            check(decor === compose.activity.window.decorView)
            // Observe the animation without replacing the Compose view's callback.
            observer.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onPrepare(animation: WindowInsetsAnimation) {
                    if (animation.typeMask and ime != 0) {
                        animations.add(animation)
                        consecutive = 0
                    }
                }
                override fun onProgress(insets: WindowInsets, running: MutableList<WindowInsetsAnimation>) = insets
                override fun onEnd(animation: WindowInsetsAnimation) { animations.remove(animation) }
            })
            decor.addView(observer, 0, 0)
            decor.viewTreeObserver.addOnPreDrawListener(draw)
        }
        try {
            price.performClick().performTextReplacement("0,01")
            val before = awaitStable("before")
            val save = compose.onNode(matcher)
            assertEquals(before.id, save.fetchSemanticsNode().id)
            if (before.scrollParent != null) {
                save.performScrollTo()
                scrolled = true
            }
            val after = awaitStable("after")
            assertEquals(before.scrollParent, after.scrollParent)
            val action = compose.onNode(matcher).assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            assertEquals(after.id, action.id)
            compose.runOnIdle {
                drawFailure?.let { throw it }
                assertEquals(after, sample())
                val reachable = after.clipped.intersect(after.viewport).intersect(after.safe)
                assertTrue("Save center outside visible area $reachable",
                    !reachable.isEmpty && reachable.contains(after.raw.center))
            }
        } catch (failure: Throwable) {
            report(compose.runOnUiThread { "failure scrolled=$scrolled last=$last" })
            throw failure
        } finally {
            compose.runOnUiThread {
                decor.viewTreeObserver.removeOnPreDrawListener(draw)
                decor.removeView(observer)
            }
        }
    }

    @Test fun saleRequoteSurvivesLandscapeImeAndBlockedBackDuringWrite() {
        val season = seed()
        val cycle = saleHarvest(season, 1000)
        selection.value = season
        saleFromCard()
        saleTap("Продать весь остаток")
        val gate = CompletableDeferred<Unit>()
        saleGate = gate
        compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        var lastFrame = "before IME measurement"
        var stage = "landscape IME and Save"
        fun checkCalls(expected: Int) {
            compose.waitForIdle()
            val calls = saleCalls.size
            android.util.Log.i("FR05SaleRV03", "$stage create=$calls")
            assertEquals(stage, expected, calls)
        }
        try {
            compose.waitUntil(15000) {
                compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            }
            val price = find(hasText("Цена, BYN/кг") and hasSetTextAction() and isEnabled()).performScrollTo()
            checkSaleSaveWithIme(price) { snapshot ->
                lastFrame = snapshot
                android.util.Log.i("FR05SaleRV01", snapshot)
            }
            fun ime() = compose.runOnUiThread {
                compose.activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime())
            }
            stage = "first Back and requote"
            Espresso.pressBack()
            compose.waitUntil(10000) { !ime() }
            val old = capture(button("Сохранить"))
            saleHarvest(season, 1)
            val confirm = button("Подтвердить новую массу и сохранить")
            val stale = capture(confirm)
            see("Было")
            see("Сейчас")
            compose.onAllNodesWithText("0,01 BYN").assertCountEquals(2)
            compose.onAllNodesWithText("0,001 т").assertCountEquals(1)
            compose.onAllNodesWithText("0,001001 т").assertCountEquals(2)
            stage = "equivalent price edit"
            type("Цена, BYN/кг", "0.01")
            val edited = find(hasText("Цена, BYN/кг") and hasSetTextAction()).fetchSemanticsNode()
            assertEquals("0.01", edited.config[SemanticsProperties.EditableText].text)

            stage = "before old"
            checkCalls(0)
            stage = "old Save"
            compose.runOnIdle { old() }
            checkCalls(0)
            stage = "stale confirmation"
            compose.runOnIdle { stale() }
            checkCalls(0)
            stage = "old and stale in one frame"
            compose.runOnIdle { old(); stale() }
            checkCalls(0)

            stage = "capture live"
            val live = capture(confirm)
            checkCalls(0)
            stage = "double live"
            compose.runOnIdle { live(); live() }
            compose.waitUntil(15000) { saleCalls.isNotEmpty() }
            checkCalls(1)
            val input = saleCalls.single()
            assertEquals(cycle, input.cycleId)
            assertEquals(1L, input.priceKopecksPerKg)
            val quote = com.example.agroledger.domain.validation.SaleQuote(cycle, 1001L, 1L, 1L)
            assertEquals(com.example.agroledger.domain.validation.AllAvailable(quote), input.mass)

            stage = "Back during write"
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            find(button("Назад")).assertIsNotEnabled()
            stage = "recreate during write"
            compose.activityRule.scenario.recreate()
            val lockedPrice = find(
                hasText("Цена, BYN/кг") and SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)
            )
            lockedPrice.assertIsNotEnabled()
            val config = lockedPrice.fetchSemanticsNode().config
            assertEquals("0.01", config[SemanticsProperties.EditableText].text)
            assertFalse(config.contains(SemanticsActions.SetText))
            checkCalls(1)
            stage = "Room after release"
            gate.complete(Unit)
            see("Продажа записана")
            val saved = runBlocking { sales.observeBySeason(season).first().items.single().entry.sale }
            assertEquals(input.id, saved.id)
            assertEquals(cycle, saved.cycleId)
            assertEquals(1L, saved.priceKopecksPerKg)
            assertEquals(1001L, saved.weightGrams)
            assertEquals(1L, saved.amountKopecks)
            checkCalls(1)
        } catch (failure: Throwable) {
            val geometry = if (stage == "landscape IME and Save") " $lastFrame" else ""
            throw AssertionError("RV03 $stage create=${saleCalls.size}$geometry. ${failure.message}", failure)
        } finally {
            gate.complete(Unit)
            compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        }
    }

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
        type("Сколько собрали?", "2")
        val old = setter("Сколько собрали?")
        val tonnes = capture(button("т"))
        val kilos = capture(button("кг"))
        compose.runOnIdle { tonnes(); kilos(); old(AnnotatedString("99")) }
        find(button("кг") and isSelected())
        see("Эквивалент: 0,002 т")
        val current = setter("Сколько собрали?")
        tap("Добавить комментарий")
        type("Комментарий (необязательно)", "Первая грядка")
        tap("Свернуть комментарий")
        compose.activityRule.scenario.recreate()
        tap("Показать комментарий")
        see("Первая грядка")
        compose.runOnIdle { current(AnnotatedString("88")); old(AnnotatedString("77")) }
        find(button("кг") and isSelected())
        see("Эквивалент: 0,002 т")
        type("Сколько собрали?", "1")
        tap("Сохранить")
        see("Запись сохранена")
        assertEquals(1000L, savedHarvest(season).weightGrams)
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
        see("12,")
        see("Введите целое число килограммов, например 12")
        compose.runOnIdle { set(AnnotatedString("12,345")); back() }
        dialog("Продолжить ввод")
        see("12,345")
        find(button("т")).performScrollTo().performClick()
        find(button("кг") and isSelected())
        see("Укажите массу в целых килограммах.")
        see("12,345")
        compose.onNodeWithText("Эквивалент:", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Всего собрано после записи").assertDoesNotExist()
        type("Сколько собрали?", "12")
        see("Эквивалент: 0,012 т")
        see("Всего собрано после записи")
        tap("Сохранить")
        see("Запись сохранена")
        assertEquals(12000L, savedHarvest(season).weightGrams)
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
        find(button("Расход") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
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
            val now = clock.instant()
            db.harvestDao().insert(HarvestInput(cost.id, cost.cycleId, 1200, cost.date, "Копка").toEntity(now, now))
            assertEquals(1200L, harvests.observeById(cost.id).first()!!.weightGrams)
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
                .performTextReplacement("1234")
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
            see("Эквивалент: 1,234 т")
            tap("Сохранить")
            see("Запись сохранена")
            assertEquals(1234000L, savedHarvest(season).weightGrams)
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

    private val searchField = "Поиск операций"
    private val outside = "Запись не подходит под текущий поиск."

    @Test fun journalCommentSearchEditNoticeExactIdAndIndependentHistoryAfterRotation() {
        val season = seed(costs = 2)
        selection.value = season
        see("Позиции: 1")
        tap("Журнал")
        tap("Расходы")
        type(searchField, "сТроКа 0")
        see("Всего расходов: 1,00 BYN")
        tap("Итоги выборки · 1 зап.")
        see("Производственные: 1,00 BYN")
        val stale = setter(searchField)
        val oldRow = capture(button("Строка 0"))
        tap("Строка 0")
        type("Комментарий (необязательно)", "Перевозка")
        tap("Сохранить")
        see(outside)
        see("Ничего не найдено")
        compose.runOnIdle { stale(AnnotatedString("Ошибка")); oldRow() }
        see("сТроКа 0")
        tap("Открыть запись")
        see("Перевозка")
        tap("Назад")
        selected("Журнал")
        see("Производственные: 0,00 BYN")
        tap("Культуры")
        tap("Без сорта")
        tap("История")
        find(hasText("Все") and isSelected())
        see("Итоги выборки · 3 зап.")
        type(searchField, "КартоФЕЛЬ")
        see("Всего расходов: 3,00 BYN")
        type(searchField, "перевозка")
        see("Всего расходов: 1,00 BYN")
        compose.activityRule.scenario.recreate()
        see("перевозка")
        val previous = setter(searchField)
        tap("Перевозка")
        type("Комментарий (необязательно)", "Вспашка")
        tap("Сохранить")
        see(outside)
        compose.runOnIdle { previous(AnnotatedString("Ошибка")) }
        see("перевозка")
        tap("Открыть запись")
        see("Вспашка")
        tap("Назад")
        see("Ничего не найдено")
        tap("Назад")
        tap("История")
        see("Итоги выборки · 3 зап.")
        tap("Назад")
        see("Управление выращиванием")
        tap("Назад")
        selected("Культуры")
        tap("Журнал")
        see("сТроКа 0")
        find(hasText("Расходы") and isSelected())
        see("Производственные: 0,00 BYN")
        assertEquals(season, selection.value)
    }

    @Test fun journalChipAndSearchRejectRoundTripsAndHiddenConditionsSurviveTheme() {
        val first = seed(costs = 2)
        val second = seed("Иное поле", costs = 4)
        openProductionFilter(first)
        dialog("Отмена")
        val remove = hasContentDescription("Снять фильтр Тип: Производственный")
        val oldChip = capture(remove)
        val set = setter(searchField)
        compose.runOnIdle { set(AnnotatedString("С")); set(AnnotatedString("Строка")) }
        see("Строка")
        tap("Все")
        see("Всего расходов: 3,00 BYN")
        compose.onNode(remove).assertDoesNotExist()
        tap("Расходы")
        see("Всего расходов: 2,00 BYN")
        compose.runOnIdle { oldChip(); set(AnnotatedString("Ошибка")) }
        see("Строка")
        find(remove)
        val late = setter(searchField)
        selection.value = second
        see("Всего расходов: 4,00 BYN")
        selection.value = first
        see("Всего расходов: 2,00 BYN")
        compose.runOnIdle { late(AnnotatedString("Ошибка")) }
        see("Строка")
        tap("Хозяйство")
        tap("Настройки")
        tap("Тёмная")
        find(hasText("Тёмная") and isSelected())
        tap("Назад")
        selected("Журнал")
        find(remove).performClick()
        see("Всего расходов: 3,00 BYN")
        see("Строка")
        find(hasContentDescription("Очистить поиск")).performClick()
        compose.onNodeWithText("Строка").assertDoesNotExist()
    }

    @Test fun historyFilterFocusNestedBackAndTypeChangeKeepAppliedSelection() {
        selection.value = seed(costs = 1)
        see("Позиции: 1")
        tap("Культуры")
        tap("Без сорта")
        tap("История")
        tap("Расходы")
        tap("Фильтры")
        find(dialogAction("Отмена") and isFocused())
        compose.onNode(dialogAction("Позиция: Все")).assertDoesNotExist()
        val keys = InstrumentationRegistry.getInstrumentation()
        keys.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        find(isFocused() and hasAnyAncestor(isDialog()))
        keys.sendKeySync(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON))
        keys.sendKeySync(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON))
        find(isFocused() and hasAnyAncestor(isDialog()))
        dialog("Категория: Все")
        see("Поиск по названию")
        find(dialogAction("Отмена") and hasAnyAncestor(list) and isFocused())
        // Observe the IME on the focused picker window, not on the host Activity.
        find(hasText("Поиск по названию") and hasSetTextAction()).performClick()
        lateinit var picker: android.view.View
        Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.isRoot()).check { view, error ->
            if (error != null) throw error
            picker = view
            assertTrue(picker.hasWindowFocus())
        }
        fun awaitIme(visible: Boolean) = compose.waitUntil(10000) {
            compose.runOnUiThread {
                picker.hasWindowFocus() &&
                    picker.rootWindowInsets.isVisible(WindowInsets.Type.ime()) == visible
            }
        }
        awaitIme(true)
        Espresso.pressBack()
        awaitIme(false)
        see("Поиск по названию")
        Espresso.pressBack()
        find(dialogAction("Категория: Все") and isFocused())
        dialog("С даты включительно: Не указана")
        find(dialogAction("Выбрать"))
        find(dialogAction("Отмена") and isFocused() and hasAnyAncestor(hasAnyDescendant(hasText("Выбрать"))))
        Espresso.pressBack()
        find(dialogAction("С даты включительно: Не указана") and isFocused())
        Espresso.pressBack()
        find(button("Фильтры") and isFocused())
        tap("Фильтры")
        dialog("Производственный")
        dialog("Применить")
        see("Всего расходов: 1,00 BYN")
        find(list).performScrollToNode(hasText("Строка 0"))
        tap("Строка 0")
        tap("На продажу")
        tap("Сохранить")
        see("Запись не подходит под выбранные фильтры журнала.")
        find(list).performScrollToIndex(0)
        find(hasContentDescription("Снять фильтр Тип: Производственный")).performClick()
        see("Всего расходов: 2,00 BYN")
    }

    @Test fun delayedReadStaysNeutralThenHistoryTransferKeepsItsOwnScope() {
        val season = seed(count = 2, costs = 1)
        val other = runBlocking { cycles.observeDetails(season).first().single { it.cropName != "Картофель" } }
        val original = runBlocking {
            expenses.observeBySeason(season).first().items.single { it.expense.comment == "Строка 0" }
        }
        selection.value = season
        see("Позиции: 2")
        tap("Журнал")
        type(searchField, "строка 0")
        see("Всего расходов: 1,00 BYN")
        tap("Строка 0")
        type("Комментарий (необязательно)", "Перенос")
        val response = CompletableDeferred<Unit>()
        pendingDetails = response
        try {
            tap("Сохранить")
            see("Запись сохранена")
            see("Открыть запись")
            see("Ничего не найдено")
            compose.onNodeWithText(outside).assertDoesNotExist()
        } finally {
            pendingDetails = null
            response.complete(Unit)
        }
        see(outside)
        tap("Культуры")
        find(button("Без сорта") and hasText("Картофель")).performClick()
        tap("История")
        type(searchField, "перенос")
        tap("Перенос")
        tap("Позиция: Картофель · Без сорта")
        dialog(other.cropName + " · Без сорта")
        tap("Сохранить")
        see("Запись относится к другой культуре.")
        see("перенос")
        tap("Открыть запись")
        see("Позиция: " + other.cropName + " · Без сорта")
        tap("Назад")
        see("Ничего не найдено")
        assertEquals(season, selection.value)
        assertEquals(other.cycle.id, runBlocking { expenses.observeById(original.expense.id).first()!!.cycleId })
    }

    @Test fun changingCategoryExplainsMismatchWithoutDroppingTheChip() {
        val season = seed(costs = 1)
        val category = runBlocking { expenses.observeBySeason(season).first().items.first().categoryName }
        val target = if (category == "Топливо") "Удобрения" else "Топливо"
        selection.value = season
        see("Позиции: 1")
        tap("Журнал")
        tap("Расходы")
        tap("Фильтры")
        dialog("Категория: Все")
        type("Поиск по названию", category)
        dialog(category)
        dialog("Применить")
        val chip = hasContentDescription("Снять фильтр Категория: $category")
        find(chip)
        find(list).performScrollToNode(hasText("Строка 0"))
        tap("Строка 0")
        tap("Категория: $category")
        type("Поиск по названию", target)
        dialog(target)
        tap("Сохранить")
        see("Запись не подходит под выбранные фильтры журнала.")
        find(list).performScrollToIndex(0)
        see("Всего расходов: 1,00 BYN")
        find(chip).performClick()
        see("Всего расходов: 2,00 BYN")
    }

    @Test fun journalFailureRetryThenLandscapeImeAndSearchRetainTheSameRows() {
        failJournal = true
        selection.value = seed(costs = 1)
        see("Позиции: 1")
        tap("Журнал")
        see("Не удалось загрузить данные")
        compose.onNodeWithText("Всего расходов:", substring = true).assertDoesNotExist()
        failJournal = false
        tap("Повторить")
        see("Всего расходов: 2,00 BYN")
        type(searchField, "Строка 0")
        compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(15000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        try {
            find(hasText(searchField) and hasSetTextAction()).performScrollTo().performClick()
            fun ime() = compose.runOnUiThread {
                compose.activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime())
            }
            compose.waitUntil(10000) { ime() }
            Espresso.pressBack()
            compose.waitUntil(10000) { !ime() }
            selected("Журнал")
            find(list).performScrollToNode(hasText("Всего расходов: 1,00 BYN"))
            find(list).performScrollToNode(hasText("Строка 0") and !hasSetTextAction())
        } finally {
            compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        }
    }

    @Test fun historyScrollSurvivesDirectEditBackAndRecreationWithIndependentRoot() {
        selection.value = seed(costs = 25)
        see("Позиции: 1")
        tap("Культуры")
        tap("Без сорта")
        tap("История")
        tap("Расходы")
        type(searchField, "строка")
        tap("Фильтры")
        dialog("Производственный")
        dialog("Применить")
        see("Итоги выборки · 25 зап.")
        find(list).performScrollToIndex(14)
        val before = offset()
        assertTrue(before > 0)
        val visible = compose.onAllNodes(hasText("Строка ", substring = true) and hasClickAction())
            .fetchSemanticsNodes().first { it.boundsInWindow.height > 0 }
        val text = visible.config[SemanticsProperties.Text].first { it.text.startsWith("Строка ") }.text
        val old = capture(button(text))
        tap(text)
        see("Редактирование расхода")
        tap("Назад")
        find(button(text))
        assertEquals(before, offset(), 0.001f)
        compose.runOnIdle { old() }
        find(button(text))
        compose.activityRule.scenario.recreate()
        find(button(text))
        assertEquals(before, offset(), 0.001f)
        find(list).performScrollToIndex(0)
        see("строка")
        find(hasContentDescription("Снять фильтр Тип: Производственный"))
    }

    private fun openScope(history: Boolean, costs: Int = 2) {
        selection.value = seed(costs = costs)
        see("Позиции: 1")
        if (history) {
            tap("Культуры")
            tap("Без сорта")
            tap("История")
        } else tap("Журнал")
        tap("Расходы")
        see("Всего расходов: ${costs + 1},00 BYN")
    }

    private fun queryValue() = find(hasText(searchField) and hasSetTextAction()).fetchSemanticsNode()
        .config[SemanticsProperties.EditableText].text

    @Test fun rootClearRejectsOldTextEvenWhenQueryRepeats() = clearRejectsOldText(false)
    @Test fun historyClearRejectsOldTextEvenWhenQueryRepeats() = clearRejectsOldText(true)

    private fun clearRejectsOldText(history: Boolean) {
        openScope(history)
        tap("Фильтры")
        dialog("Производственный")
        dialog("Применить")
        see("Всего расходов: 2,00 BYN")
        val field = hasText(searchField) and hasSetTextAction()
        val clear = hasContentDescription("Очистить поиск")
        val first = "строка 0"
        find(field).performClick()
        val id = find(field and isFocused()).fetchSemanticsNode().id
        val input = setter(searchField)
        compose.runOnIdle {
            input(AnnotatedString("стр"))
            input(AnnotatedString(first))
        }
        assertEquals(id, find(field and isFocused()).fetchSemanticsNode().id)
        Espresso.closeSoftKeyboard()
        assertEquals(first, queryValue())
        val failed = mutableListOf<String>()
        for (scenario in listOf("sameFrame", "afterFrame", "new", "sameText")) {
            type(searchField, first)
            see("Всего расходов: 1,00 BYN")
            val old = setter(searchField)
            val erase = capture(clear)
            val expected = when (scenario) {
                "new" -> "строка 1"
                "sameText" -> first
                else -> ""
            }
            if (scenario == "sameFrame") {
                compose.runOnIdle { erase(); old(AnnotatedString("Строка 2")) }
            } else {
                find(clear).performClick()
                assertEquals("", queryValue())
                see("Всего расходов: 2,00 BYN")
                if (expected.isNotEmpty()) type(searchField, expected)
                compose.runOnIdle { old(AnnotatedString("Строка 2")) }
            }
            val actual = queryValue()
            android.util.Log.i("UXRV", "F01 history=$history scenario=$scenario expected=[$expected] actual=[$actual]")
            if (actual != expected) {
                failed += scenario
                continue
            }
            find(hasText("Расходы") and isSelected())
            find(hasText("Тип: Производственный ×"))
            val count = if (expected.isEmpty()) 2 else 1
            see("Итоги выборки · $count зап.")
            see("Всего расходов: $count,00 BYN")
            for (i in 0..2) {
                val row = button("Строка $i")
                if (i < 2 && (expected.isEmpty() || expected.endsWith(i.toString()))) {
                    find(list).performScrollToNode(row)
                    find(row).assertIsDisplayed()
                } else compose.onNode(row).assertDoesNotExist()
            }
            find(list).performScrollToIndex(0)
        }
        assertTrue("Old input accepted in $failed", failed.isEmpty())
    }

    @Test fun rootOffscreenSearchConnectionExpires() = offscreenSearch(false)
    @Test fun historyOffscreenSearchConnectionExpires() = offscreenSearch(true)

    private fun offscreenSearch(history: Boolean) {
        openScope(history, 25)
        // A focused editor can be pinned outside the viewport. Set text without focusing it.
        val stale = setter(searchField)
        compose.runOnIdle { stale(AnnotatedString("строка")) }
        val field = hasText(searchField) and hasSetTextAction()
        val previousId = find(field).assertIsNotFocused().fetchSemanticsNode().id
        assertEquals("строка", queryValue())
        // Any focused control in a lazy item can pin the whole header. The root
        // has a persistent tab bar outside the list, so it can retain focus instead.
        if (!history) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
            val outside = tab and hasText("Журнал") and isSelected()
            find(outside).performSemanticsAction(SemanticsActions.RequestFocus)
            find(outside and isFocused())
        }
        // Cross more than one viewport and require actual disposal before returning.
        find(list).performScrollToIndex(10)
        find(list).performScrollToIndex(27)
        if (!history) {
            val scrolled = offset()
            android.util.Log.i("UXRV", "F01 root tab focused before scroll, scrolled=$scrolled")
            assertTrue(scrolled > 0)
        }
        compose.waitUntil(10000) { compose.onAllNodes(field).fetchSemanticsNodes().isEmpty() }
        compose.onNode(field).assertDoesNotExist()
        find(list).performScrollToIndex(0)
        val currentId = find(field).fetchSemanticsNode().id
        assertNotEquals(previousId, currentId)
        android.util.Log.i("UXRV", "F01 history=$history fieldBefore=$previousId fieldAfter=$currentId")
        assertEquals("строка", queryValue())
        compose.runOnIdle { stale(AnnotatedString("ошибка")) }
        val value = queryValue()
        android.util.Log.i("UXRV", "F01 history=$history remount query=[$value]")
        assertEquals("строка", value)
        see("Всего расходов: 26,00 BYN")
        type(searchField, "строка 0")
        see("Всего расходов: 1,00 BYN")
    }

    @Test fun rootFilterCancelAndBackInvalidateBackgroundActions() = rejectBackgroundActions(false)
    @Test fun historyFilterCancelAndBackInvalidateBackgroundActions() = rejectBackgroundActions(true)

    private fun rejectBackgroundActions(history: Boolean) {
        openScope(history)
        val mode = hasText("Все") and isSelectable()
        val costs = hasText("Расходы") and isSelected()
        val summary = button("Итоги выборки · 3 зап.")
        val breakdown = hasText("Производственные: 2,00 BYN")
        val row = button("Строка 2")
        val edit = hasText("Редактирование расхода")
        val failed = mutableListOf<String>()
        fun visible(m: SemanticsMatcher) = compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty()
        for (back in listOf(false, true)) for (target in listOf("row", "summary", "mode")) {
            val position = offset()
            val old = mapOf("row" to capture(row), "summary" to capture(summary), "mode" to capture(mode))
            tap("Фильтры")
            dialog("Производственный")
            compose.runOnIdle { old.values.forEach { it() } }
            find(dialogAction("Производственный")).assertIsSelected()
            find(costs)
            see("Всего расходов: 3,00 BYN")
            compose.onNode(breakdown).assertDoesNotExist()
            // Establish keyboard focus before checking the return to the trigger.
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
            find(isFocused() and hasAnyAncestor(isDialog()))
            if (back) Espresso.pressBack() else {
                val cancel = capture(dialogAction("Отмена"))
                compose.runOnIdle { cancel() }
            }
            find(button("Фильтры") and isFocused())
            compose.runOnIdle { old.getValue(target)() }
            compose.waitForIdle()
            val changed = when (target) {
                "row" -> visible(edit) || !visible(costs)
                "summary" -> visible(breakdown)
                else -> !visible(costs)
            }
            android.util.Log.i("UXRV", "F02 history=$history back=$back target=$target changed=$changed")
            if (changed) {
                failed += "$target back=$back"
                when (target) {
                    "row" -> tap("Назад")
                    "summary" -> find(summary).performClick()
                    else -> tap("Расходы")
                }
            }
            find(costs)
            find(row)
            see("Всего расходов: 3,00 BYN")
            compose.onNode(breakdown).assertDoesNotExist()
            assertEquals(position, offset(), 0.001f)
        }
        val previous = capture(row)
        tap("Фильтры")
        dialog("Отмена")
        tap("Фильтры")
        dialog("Реализационный")
        compose.runOnIdle { previous() }
        find(dialogAction("Реализационный")).assertIsSelected()
        dialog("Производственный")
        dialog("Применить")
        see("Всего расходов: 2,00 BYN")
        find(mode).performClick()
        see("Всего расходов: 3,00 BYN")
        find(summary).performClick()
        see("Записей расходов — 3 · сборов — 0")
        find(row).performClick()
        see("Редактирование расхода")
        tap("Назад")
        see("Записей расходов — 3 · сборов — 0")
        assertTrue("Stale actions accepted $failed", failed.isEmpty())
    }

    @Test fun inactiveTabsKeepTheirScrollUntilTheSeasonChanges() {
        val first = seed(count = 22, costs = 24)
        val second = seed("Второе поле", count = 20, costs = 25)
        selection.value = first
        see("Позиции: 22")
        tap("Культуры")
        find(list).performScrollToIndex(9)
        val crops = offset()
        tap("Журнал")
        see("Итоги выборки · 25 зап.")
        find(list).performScrollToIndex(16)
        val journal = offset()
        assertTrue(crops > 0 && journal > 0)
        tap("Культуры")
        assertEquals(crops, offset(), 0.001f)
        tap("Журнал")
        assertEquals(journal, offset(), 0.001f)
        tap("Обзор")
        selection.value = second
        see("Позиции: 20")
        tap("Культуры")
        see("Культуры: 20")
        val nextCrops = offset()
        tap("Журнал")
        see("Итоги выборки · 26 зап.")
        val nextJournal = offset()
        android.util.Log.i("UXRV", "V01 same=$crops,$journal changed=$nextCrops,$nextJournal")
        assertEquals(0f, nextCrops, 0.001f)
        assertEquals(0f, nextJournal, 0.001f)
    }
}
