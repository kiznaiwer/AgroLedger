package com.example.agroledger.feature.navigation

import android.os.Bundle
import android.os.Parcel
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import com.example.agroledger.ui.theme.AgroLedgerTheme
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
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsetsAnimation
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.AnnotatedString
import com.example.agroledger.feature.season.displayText
import com.example.agroledger.ui.theme.ThemeMode
import java.io.IOException
import kotlinx.coroutines.flow.flow
import android.view.KeyEvent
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
class UxJourneyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AgroLedgerDatabase::class.java)
        .addCallback(catalogCallback).build()
    private val job = SupervisorJob()
    private val themeFile = File(context.cacheDir, "theme-${UUID.randomUUID()}.preferences_pb")
    @BindValue @JvmField val theme: ThemeStore = PreferenceThemeStore(
        PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO), produceFile = { themeFile })
    )
    private var failChoice = false
    private var failOnChoiceForNewReaders = false
    private var gate: CompletableDeferred<Unit>? = null
    private val attempts = mutableListOf<UUID>()
    private val selection = MutableStateFlow<UUID?>(null)
    @BindValue @JvmField val store: SelectedSeasonStore = object : SelectedSeasonStore {
        override val selectedSeasonId = flow {
            val failOnChoice = failOnChoiceForNewReaders
            selection.collect { id ->
                if (failOnChoice && id != null) throw IOException()
                emit(id)
            }
        }
        override suspend fun selectSeason(id: UUID) {
            attempts.add(id)
            gate?.await()
            if (failChoice) throw IOException()
            selection.value = id
        }
    }
    @BindValue @JvmField val clock: Clock = Clock.systemDefaultZone()
    @BindValue @JvmField val sales: SaleRepository = SaleRepositoryImpl(db) { clock }
    @BindValue @JvmField val seasons: SeasonRepository = SeasonRepositoryImpl(db)
    private var failCatalog = false
    private val realCrops = CropRepositoryImpl(db)
    @BindValue @JvmField val crops: CropRepository = object : CropRepository by realCrops {
        override fun observeCrops() = if (failCatalog) flow<Nothing> { throw IOException() } else realCrops.observeCrops()
    }
    @BindValue @JvmField val varieties: VarietyRepository = VarietyRepositoryImpl(db)
    @BindValue @JvmField val cycles: ProductionCycleRepository = ProductionCycleRepositoryImpl(db) { clock }
    @BindValue @JvmField val categories: ExpenseCategoryRepository = ExpenseCategoryRepositoryImpl(db)
    @BindValue @JvmField val expenses: ExpenseRepository = ExpenseRepositoryImpl(db) { clock }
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

    private fun button(label: String) = hasText(label) and hasClickAction()
    private enum class SearchPage { CULTURES, CROPS, VARIETIES, CATEGORIES }

    private val searchBox = hasSetTextAction()
    private val clearSearch = button("Очистить поиск")

    private fun openSearch(page: SearchPage, extra: Int = 0): UUID {
        val season = seed(count = 0)
        runBlocking {
            val parent = UUID.randomUUID()
            if (page == SearchPage.VARIETIES) crops.create(parent, "00Parent")
            val names = listOf("00A", "00B") + List(extra) { "00X$it" }
            for (name in names) {
                val id = UUID.randomUUID()
                when (page) {
                    SearchPage.CATEGORIES -> categories.create(id, name)
                    SearchPage.VARIETIES -> varieties.create(id, parent, name)
                    SearchPage.CROPS -> crops.create(id, name)
                    SearchPage.CULTURES -> {
                        crops.create(id, name)
                        cycles.create(UUID.randomUUID(), season, id, null, 100)
                    }
                }
            }
        }
        selection.value = season
        see("Поле · Активный")
        if (page == SearchPage.CULTURES) tap("Культуры") else {
            tap("Хозяйство")
            tap(if (page == SearchPage.CATEGORIES) "Категории расходов" else "Справочники")
            if (page == SearchPage.VARIETIES) tap("Сорта · 00Parent")
        }
        find(searchBox)
        return season
    }

    private fun savedInput() = requireNotNull(find(searchBox).fetchSemanticsNode()
        .config[SemanticsActions.SetText].action)

    private fun searchValue() = find(searchBox).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun searchRows(page: SearchPage): List<String> {
        compose.waitForIdle()
        return listOf("00A", "00B").filter { name ->
            val text = if (page == SearchPage.CROPS) "Сорта · $name" else name
            compose.onAllNodes(hasText(text) and !searchBox).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertSearch(page: SearchPage, query: String) {
        assertEquals(query, searchValue())
        assertEquals(listOf("00A", "00B").filter { it.contains(query) }, searchRows(page))
    }

    @Test fun cultureClearRetiresInput() = clearRetiresInput(SearchPage.CULTURES)
    @Test fun cropDirectoryClearRetiresInput() = clearRetiresInput(SearchPage.CROPS)
    @Test fun varietyDirectoryClearRetiresInput() = clearRetiresInput(SearchPage.VARIETIES)
    @Test fun categoryDirectoryClearRetiresInput() = clearRetiresInput(SearchPage.CATEGORIES)

    private fun clearRetiresInput(page: SearchPage) {
        openSearch(page)
        val failures = mutableListOf<String>()
        for (scenario in listOf("sameFrame", "afterFrame", "new", "sameText")) {
            val current = savedInput()
            compose.runOnIdle { current(AnnotatedString("A")) }
            assertSearch(page, "A")
            val old = savedInput()
            val erase = capture(clearSearch)
            val expected = when (scenario) {
                "new" -> "00"
                "sameText" -> "A"
                else -> ""
            }
            if (scenario == "sameFrame") {
                compose.runOnIdle {
                    erase()
                    old(AnnotatedString("B"))
                }
            } else {
                find(clearSearch).performClick()
                assertSearch(page, "")
                if (expected.isNotEmpty()) {
                    val fresh = savedInput()
                    compose.runOnIdle { fresh(AnnotatedString(expected)) }
                    assertSearch(page, expected)
                }
                compose.runOnIdle { old(AnnotatedString("B")) }
            }
            val value = searchValue()
            val rows = searchRows(page)
            val wanted = listOf("00A", "00B").filter { it.contains(expected) }
            val result = "$page $scenario expected=[$expected] $wanted actual=[$value] $rows"
            android.util.Log.i("UXI08", result)
            if (value != expected || rows != wanted) failures += result
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun cultureSearchConnectionLifetime() = searchLifetime(SearchPage.CULTURES)
    @Test fun directorySearchConnectionLifetime() = searchLifetime(SearchPage.CROPS)

    private fun searchLifetime(page: SearchPage) {
        val season = openSearch(page, extra = 26)
        val first = savedInput()
        compose.runOnIdle {
            first(AnnotatedString("0"))
            first(AnnotatedString("00"))
        }
        assertSearch(page, "00")
        val initial = find(searchBox).assertIsNotFocused().fetchSemanticsNode().id
        val oldClear = capture(clearSearch)
        find(list).performScrollToIndex(10)
        find(list).performScrollToIndex(24)
        compose.waitUntil(10000) { compose.onAllNodes(searchBox).fetchSemanticsNodes().isEmpty() }
        assertTrue(offset() > 0)
        find(list).performScrollToIndex(0)
        assertNotEquals(initial, find(searchBox).fetchSemanticsNode().id)
        compose.runOnIdle { first(AnnotatedString("B")) }
        assertSearch(page, "00")
        compose.runOnIdle { oldClear() }
        assertSearch(page, "00")

        val input = savedInput()
        val clear = capture(clearSearch)
        compose.runOnIdle {
            input(AnnotatedString("A"))
            clear()
        }
        assertSearch(page, "A")
        val fromA = capture(clearSearch)
        compose.runOnIdle {
            input(AnnotatedString("B"))
            input(AnnotatedString("A"))
            fromA()
        }
        assertSearch(page, "A")
        compose.runOnIdle { fromA() }
        assertSearch(page, "A")
        val beforeReset = capture(clearSearch)
        find(clearSearch).performClick()
        assertSearch(page, "")
        val fresh = savedInput()
        compose.runOnIdle { fresh(AnnotatedString("A")); beforeReset() }
        assertSearch(page, "A")
        compose.runOnIdle { beforeReset() }
        assertSearch(page, "A")

        val beforeLeave = capture(clearSearch)
        if (page == SearchPage.CULTURES) {
            val other = seed("Другой", count = 0)
            selection.value = other
            see("Другой · Активный")
            see("Культуры: 0")
            selection.value = season
            see("Поле · Активный")
            see("Культуры: 1")
        } else {
            val open = capture(button("Сорта · 00A"))
            compose.runOnIdle { open(); fresh(AnnotatedString("B")) }
            see("Справочник пока пуст")
            assertEquals("", searchValue())
            tap("Назад")
        }
        assertSearch(page, "A")
        compose.runOnIdle { fresh(AnnotatedString("B")) }
        assertSearch(page, "A")
        compose.runOnIdle { beforeLeave() }
        assertSearch(page, "A")

        val old = savedInput()
        val previous = capture(clearSearch)
        compose.activityRule.scenario.recreate()
        assertSearch(page, "A")
        compose.runOnIdle { old(AnnotatedString("B")) }
        assertSearch(page, "A")
        compose.runOnIdle { previous() }
        assertSearch(page, "A")
        find(clearSearch).performClick()
        assertSearch(page, "")

        find(searchBox).performClick()
        val id = find(searchBox and isFocused()).fetchSemanticsNode().id
        find(searchBox).performTextInput("0A")
        find(searchBox).performTextInputSelection(androidx.compose.ui.text.TextRange(1))
        find(searchBox).performTextInput("0")
        assertEquals(id, find(searchBox and isFocused()).fetchSemanticsNode().id)
        assertEquals("00A", searchValue())
        assertEquals(2, find(searchBox).fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange].start)
        Espresso.closeSoftKeyboard()
        assertSearch(page, "00A")
        find(clearSearch).performSemanticsAction(SemanticsActions.OnClick)
        find(searchBox and isFocused())
        assertSearch(page, "")
        find(searchBox).performTextInput("B")
        Espresso.closeSoftKeyboard()
        assertSearch(page, "B")
        android.util.Log.i("UXI08", "$page disposed=$initial session=recreated IME=B cursor=2")
    }

    @Test fun delayedSeasonFocusAfterReplacementAndOwnerChange() = delayedSeasonFocus(replace = true)

    @Test fun delayedSeasonFocusExpiresOnRootChange() = delayedSeasonFocus(replace = false)

    private fun delayedSeasonFocus(replace: Boolean) {
        val season = seed()
        selection.value = season
        val focused = mutableStateOf(true)
        compose.runOnIdle {
            compose.activity.setContent {
                val window = LocalWindowInfo.current
                val controlled = remember(window) {
                    object : WindowInfo by window {
                        override val isWindowFocused get() = focused.value
                    }
                }
                CompositionLocalProvider(LocalWindowInfo provides controlled) {
                    AgroLedgerTheme { AgroLedgerApp() }
                }
            }
        }
        val open = button("Поле · Активный")
        val menu = button("Хозяйство")
        find(open)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        fun delayedDismiss() {
            find(open).performSemanticsAction(SemanticsActions.OnClick)
            find(button("Управление сезонами"))
            compose.runOnIdle { focused.value = false }
            find(button("Отмена")).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
            find(menu).performSemanticsAction(SemanticsActions.RequestFocus)
            find(menu and isFocused())
        }
        val first = find(open).fetchSemanticsNode().id
        delayedDismiss()
        if (replace) {
            selection.value = null
            find(button("Выбрать сезон"))
            compose.onNode(open).assertDoesNotExist()
            selection.value = season
            val next = find(open).fetchSemanticsNode().id
            assertNotEquals(first, next)
            find(menu and isFocused())
            compose.runOnIdle { focused.value = true }
            compose.waitForIdle()
            val captured = compose.onAllNodes(open and isFocused()).fetchSemanticsNodes().isNotEmpty()
            val retained = compose.onAllNodes(menu and isFocused()).fetchSemanticsNodes().size == 1
            android.util.Log.i("UXI08", "R02 before=$first replacement=$next captured=$captured menuFocused=$retained")
            assertTrue("R02 replacement captured=$captured menuFocused=$retained", retained && !captured)
            find(menu).assertIsFocused()
            find(open).assertIsNotFocused()
            return
        }

        find(tab and hasText("Культуры")).performSemanticsAction(SemanticsActions.OnClick)
        selected("Культуры")
        find(menu).performSemanticsAction(SemanticsActions.RequestFocus)
        find(menu and isFocused())
        compose.runOnIdle { focused.value = true }
        compose.waitForIdle()
        find(menu).assertIsFocused()
        find(open).assertIsNotFocused()
        android.util.Log.i("UXI08", "R02 ownerChanged menuFocused=true")
    }

    private fun savedBytes(): Int {
        // Measure the completed save directly. Do not retain a framework-owned Bundle across recreation.
        val bytes = compose.runOnIdle {
            val state = Bundle()
            InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(compose.activity, state)
            val parcel = Parcel.obtain()
            try {
                parcel.writeBundle(state)
                android.util.Log.i("UXI08", "R04 savedKeys=${state.keySet()} size=${parcel.dataSize()}")
                parcel.dataSize()
            } finally {
                parcel.recycle()
            }
        }
        compose.activityRule.scenario.recreate()
        return bytes
    }

    @Test fun longQuerySavedStateComparedWithJournal() {
        openSearch(SearchPage.CULTURES)
        // Keep the text narrow. This measures serialization, not the width of a huge paragraph.
        val large = "A" + "\u200B".repeat(40000)
        fun sample(screen: String) {
            assertEquals("", searchValue())
            val base = savedBytes()
            val set = savedInput()
            compose.runOnIdle { set(AnnotatedString(large)) }
            assertEquals(large.length, searchValue().length)
            val bytes = savedBytes()
            assertTrue(searchValue() == large)
            android.util.Log.i("UXI08", "R04 $screen chars=${large.length} base=$base total=$bytes delta=${bytes - base}")
            val reset = savedInput()
            compose.runOnIdle { reset(AnnotatedString("")) }
            assertEquals("", searchValue())
        }
        sample("cultures")
        tap("Хозяйство")
        tap("Справочники")
        sample("directory")
        tap("Назад")
        tap("Журнал")
        sample("journal")
    }

    private fun rows() = runBlocking { seasons.observeSeasons().first() }

    @Test fun backCapturedOnCleanFormChecksLatestInputBeforeRecomposition() {
        tap("Создать сезон")
        val change = find(hasSetTextAction()).fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        val back = capture(button("Назад"))
        // One dispatch turn: the previously composed Back still sees a clean UI snapshot.
        compose.runOnIdle {
            assertTrue(change(AnnotatedString("Черновик")))
            back()
        }
        see("Выйти без сохранения изменений?")
        dialog("Продолжить ввод")
        see("Черновик")
        type("Название", "Продолжение")
        see("Продолжение")
        tap("Сохранить")
        see("Сезон создан")
        assertEquals("Продолжение", rows().single().name)
        assertTrue(attempts.isEmpty())
    }

    @Test fun createdSeasonRetriesOnlyReadAfterSuccessfulWrite() {
        see("Сезонов пока нет")
        compose.runOnIdle { failOnChoiceForNewReaders = true }
        tap("Создать сезон")
        type("Название", "Июль")
        tap("Сохранить")
        val begin = capture(button("Начать работу в этом сезоне") and isEnabled())
        compose.runOnIdle { begin() }
        see("Выбор записан. Ожидаем подтверждения рабочего сезона.")
        see("Не удалось загрузить выбранный сезон")
        val id = rows().single().id
        assertEquals(id, selection.value)
        compose.onAllNodes(button("Повторить выбор")).assertCountEquals(0)
        compose.onAllNodes(button("Начать работу в этом сезоне")).assertCountEquals(0)
        compose.onAllNodes(hasText("Прежний выбор сохранён", substring = true)).assertCountEquals(0)
        compose.runOnIdle {
            failOnChoiceForNewReaders = false
            begin()
        }
        tap("Повторить чтение")
        selected("Обзор")
        see("Июль · Активный")
        assertEquals(id, rows().single().id)
        assertEquals(listOf(id), attempts)
    }

    @Test fun pickerRecreationRetainsOneSuspendedWriteAndReleasesNavigation() {
        val old = seed("Июнь", 0)
        val target = seed("Июль", 0)
        selection.value = old
        val lock = CompletableDeferred<Unit>()
        compose.runOnIdle { gate = lock }
        tap("Июнь · Активный")
        val choose = capture(option("Июль"))
        val competing = capture(option("Июнь"))
        compose.runOnIdle { choose() }
        compose.waitUntil(15000) { attempts.isNotEmpty() }
        try {
            compose.activityRule.scenario.recreate()
            find(option("Июнь") and isSelected()).assertIsNotEnabled()
            find(option("Июль")).assertIsNotEnabled()
            find(button("Управление сезонами")).assertIsNotEnabled()
            find(button("Отмена")).assertIsNotEnabled()
            compose.runOnIdle { choose(); competing() }
            Espresso.pressBack()
            see("Выберите рабочий сезон")
            assertEquals(old, selection.value)
            assertEquals(listOf(target), attempts)
        } finally {
            lock.complete(Unit)
        }
        see("Июль · Активный")
        tap("Культуры")
        selected("Культуры")
        assertEquals(target, selection.value)
        assertEquals(listOf(target), attempts)
    }

    @Test fun pickerRetainsFailureAcrossRecreationAndRetriesOnlyTheTarget() {
        val old = seed("Июнь", 0)
        val target = seed("Июль", 0)
        selection.value = old
        val lock = CompletableDeferred<Unit>()
        compose.runOnIdle { gate = lock; failChoice = true }
        tap("Июнь · Активный")
        val choose = capture(option("Июль"))
        compose.runOnIdle { choose() }
        try {
            find(option("Июль")).assertIsNotEnabled()
            compose.activityRule.scenario.recreate()
            find(option("Июль")).assertIsNotEnabled()
        } finally {
            lock.complete(Unit)
        }
        see("Не удалось выбрать сезон. Прежний выбор сохранён.")
        find(option("Июнь") and isSelected())
        compose.runOnIdle { choose(); failChoice = false }
        assertEquals(old, selection.value)
        assertEquals(listOf(target), attempts)
        tap("Повторить выбор")
        see("Июль · Активный")
        assertEquals(target, selection.value)
        assertEquals(listOf(target, target), attempts)
        tap("Журнал")
        selected("Журнал")
    }

    @Test fun firstLaunchTemplateCalendarDirtyBackRecreationAndLater() {
        val today = LocalDate.now(clock)
        selected("Обзор")
        see("Сезонов пока нет")
        tap("Создать сезон")
        see("Сезон ${today.year}")
        compose.onAllNodes(tab).assertCountEquals(0)
        val start = "Дата начала: ${today.displayText()}"
        see(start)
        tap("Назад")
        selected("Обзор")
        tap("Создать сезон")
        tap(start)
        dialog("Выбрать")
        see(start)
        tap("Дополнительно")
        type("Описание (необязательно)", "Первая запись")
        tap("Скрыть дополнительные поля")
        tap("Назад")
        dialog("Продолжить ввод")
        tap("Дополнительно")
        see("Первая запись")
        compose.activityRule.scenario.recreate()
        see("Первая запись")
        val save = capture(button("Сохранить"))
        compose.runOnIdle { save(); save() }
        see("Сезон создан")
        compose.activityRule.scenario.recreate()
        see("Сезон создан")
        compose.runOnIdle { save() }
        tap("Позже")
        see("Сезон не выбран")
        val row = rows().single()
        assertEquals(today, row.startDate)
        assertEquals("Первая запись", row.description)
        assertNull(selection.value)
        assertTrue(attempts.isEmpty())
    }

    @Test fun retryWritesOnlySelectionAndReturnsToSource() {
        tap("Создать сезон")
        type("Название", "Лето")
        tap("Сохранить")
        compose.runOnIdle { failChoice = true }
        find(button("Начать работу в этом сезоне") and isEnabled()).performClick()
        see("Не удалось выбрать сезон. Прежний выбор сохранён.")
        assertNull(selection.value)
        val id = rows().single().id
        assertEquals(listOf(id), attempts)
        compose.runOnIdle { failChoice = false }
        tap("Повторить выбор")
        see("Лето · Активный")
        selected("Обзор")
        assertEquals(listOf(id, id), attempts)
        assertEquals(id, rows().single().id)
        assertEquals(id, selection.value)
    }

    @Test fun reopeningSameSeasonRejectsPreviousSaveChangeAndBack() {
        val id = seed()
        selection.value = id
        see("Поле · Активный")
        tap("Хозяйство")
        tap("Сезоны")
        fun edit() {
            tap("Действия · Поле")
            tap("Редактировать")
            see("Редактирование сезона")
        }
        edit()
        val change = find(hasSetTextAction()).fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        val save = capture(button("Сохранить"))
        val cancel = capture(button("Назад"))
        type("Название", "Черновик")
        tap("Назад")
        val discard = capture(button("Выйти"))
        dialog("Выйти")
        edit()
        type("Название", "Новое")
        compose.runOnIdle { change(AnnotatedString("Старое")); save(); cancel(); discard() }
        see("Новое")
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        assertEquals("Поле", rows().single().name)
        tap("Сохранить")
        see("Действия · Новое")
        assertEquals(id, rows().single().id)
        assertEquals(id, selection.value)
        assertTrue(attempts.isEmpty())
    }

    private fun option(name: String) = hasText(name) and isSelectable()

    @Test fun pickerAcrossRootsKeepsStatusesAndRejectsLateAndDoubleSelections() {
        val one = seed("Первый", 0)
        val two = seed("Второй", 0)
        val done = seed("Лето", 0)
        val old = seed("Зима", 0)
        runBlocking { seasons.complete(done); seasons.complete(old); seasons.archive(old) }
        val original = rows()
        tap("Выбрать сезон")
        val stale = capture(option("Второй"))
        selection.value = one
        find(option("Первый") and isSelected())
        compose.runOnIdle { stale() }
        tap("Отмена")
        see("Первый · Активный")
        tap("Первый · Активный")
        find(option("Первый") and isSelected())
        compose.runOnIdle { stale() }
        assertTrue(attempts.isEmpty())
        val choose = capture(option("Второй"))
        val lock = CompletableDeferred<Unit>()
        compose.runOnIdle { gate = lock; choose(); choose() }
        try {
            find(option("Второй")).assertIsNotEnabled()
            Espresso.pressBack()
            see("Управление сезонами")
            assertEquals(one, selection.value)
            assertEquals(listOf(two), attempts)
        } finally {
            lock.complete(Unit)
        }
        see("Второй · Активный")
        tap("Культуры")
        tap("Второй · Активный")
        find(option("Лето")).performClick()
        see("Лето · Завершённый")
        tap("Журнал")
        tap("Лето · Завершённый")
        compose.onAllNodes(option("Зима")).assertCountEquals(0)
        find(hasText("Архивные сезоны", substring = true) and hasClickAction()).performClick()
        find(option("Зима")).performScrollTo().performClick()
        see("Зима · Архивный")
        tap("Зима · Архивный")
        find(option("Зима") and isSelected())
        Espresso.pressBack()
        selected("Журнал")
        assertEquals(listOf(two, done, old), attempts)
        assertEquals(old, selection.value)
        assertEquals(original, rows())
    }

    @Test fun pickerKeyboardFocusCyclesAndReturnsToTrigger() {
        selection.value = seed()
        fun key(code: Int) = InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code)
        val open = button("Поле · Активный")
        key(KeyEvent.KEYCODE_TAB)
        find(open).performSemanticsAction(SemanticsActions.RequestFocus)
        find(open and isFocused())
        key(KeyEvent.KEYCODE_ENTER)
        val manage = button("Управление сезонами")
        find(manage and isFocused())
        find(button("Отмена")).performSemanticsAction(SemanticsActions.RequestFocus)
        key(KeyEvent.KEYCODE_TAB)
        find(manage and isFocused())
        find(button("Отмена")).performSemanticsAction(SemanticsActions.OnClick)
        find(open and isFocused())
        key(KeyEvent.KEYCODE_ENTER)
        find(manage and isFocused())
        val oldCancel = capture(button("Отмена"))
        Espresso.pressBack()
        find(open and isFocused())
        key(KeyEvent.KEYCODE_ENTER)
        find(manage and isFocused())
        compose.runOnIdle { oldCancel() }
        find(manage).assertIsFocused()
        find(button("Отмена")).performSemanticsAction(SemanticsActions.OnClick)
        find(open and isFocused())
        assertTrue(attempts.isEmpty())
    }

    private fun rotate(landscape: Boolean) {
        compose.activityRule.scenario.onActivity {
            it.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitUntil(15000) {
            compose.activity.resources.configuration.orientation == if (landscape)
                Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        }
    }

    private fun viewport() = compose.runOnIdle {
        val view = compose.activity.window.decorView
        val safe = view.rootWindowInsets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val ime = view.rootWindowInsets.getInsets(WindowInsets.Type.ime())
        val scale = view.resources.configuration.fontScale
        android.util.Log.i("UXI03", "${view.width}x${view.height} safe=$safe ime=$ime font=$scale")
    }

    private fun windowState(stage: String) = compose.runOnUiThread {
        val a = compose.activity
        val v = a.window.decorView
        Log.i("RV03", "t=${SystemClock.uptimeMillis()} $stage activity=${a.toString().substringAfterLast('@')} " +
            "decor=${System.identityHashCode(v)} token=${v.windowToken} requested=${a.requestedOrientation} " +
            "orientation=${a.resources.configuration.orientation} win=${v.width}x${v.height} " +
            "focus=${v.hasWindowFocus()} ime=${v.rootWindowInsets?.isVisible(WindowInsets.Type.ime())}")
        a.requestedOrientation
    }

    private data class SaveFrame(
        val id: Int, val parent: Int?, val raw: Rect, val clipped: Rect,
        val safe: Rect, val viewport: Rect, val offset: Float, val max: Float,
    ) {
        fun fullyVisible() = !raw.isEmpty && raw == clipped && viewport.intersect(raw) == raw &&
            safe.intersect(raw) == raw
    }

    private class SeasonProbe(node: SemanticsNode, activity: MainActivity) {
        private val root = requireNotNull(node.root)
        private val view = root as View
        private val decor = view.rootView as ViewGroup
        private val observer = View(decor.context)
        private val active = mutableSetOf<WindowInsetsAnimation>()
        private val save = hasText("Сохранить") and hasClickAction()
        private val name = hasSetTextAction() and hasText("Лето")
        private var previous: SaveFrame? = null
        private var stable: SaveFrame? = null
        private val draw = ViewTreeObserver.OnPreDrawListener {
            val current = frame()
            stable = current?.takeIf { it == previous }
            previous = current
            true
        }

        init {
            check(decor === activity.window.decorView)
            Log.i("RV03", "t=${SystemClock.uptimeMillis()} bind root=${System.identityHashCode(root)} " +
                "activity=${activity.toString().substringAfterLast('@')} decor=${System.identityHashCode(decor)} " +
                "token=${view.windowToken} sameWindow=${view.windowToken === decor.windowToken}")
            observer.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onPrepare(animation: WindowInsetsAnimation) {
                    if (animation.typeMask and WindowInsets.Type.ime() != 0) {
                        active.add(animation)
                        previous = null
                        stable = null
                    }
                }
                override fun onProgress(insets: WindowInsets, running: MutableList<WindowInsetsAnimation>): WindowInsets {
                    return insets
                }
                override fun onEnd(animation: WindowInsetsAnimation) {
                    active.remove(animation)
                }
            })
            decor.addView(observer, 0, 0)
            decor.viewTreeObserver.addOnPreDrawListener(draw)
        }

        fun close() {
            decor.viewTreeObserver.removeOnPreDrawListener(draw)
            decor.removeView(observer)
        }

        private fun nodes(node: SemanticsNode): Sequence<SemanticsNode> = sequence {
            yield(node)
            node.children.forEach { yieldAll(nodes(it)) }
        }

        // Visibility can precede both the inset animation and the change of scroll parent.
        private fun frame(): SaveFrame? {
            val insets = view.rootWindowInsets ?: return null
            if (!view.hasWindowFocus() || !insets.isVisible(WindowInsets.Type.ime()) ||
                active.isNotEmpty() || decor.isLayoutRequested || view.isLayoutRequested
            ) return null
            val tree = nodes(root.semanticsOwner.rootSemanticsNode).toList()
            if (tree.none { name.matches(it) && isFocused().matches(it) }) return null
            val action = tree.singleOrNull { save.matches(it) } ?: return null
            val parent = generateSequence(action.parent) { it.parent }.firstOrNull { hasScrollAction().matches(it) }
            val axis = parent?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
            val edges = insets.getInsets(
                WindowInsets.Type.ime() or WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val safe = Rect(edges.left.toFloat(), edges.top.toFloat(),
                (decor.width - edges.right).toFloat(), (decor.height - edges.bottom).toFloat())
            val viewport = parent?.boundsInWindow ?: safe
            if (viewport.isEmpty || viewport.intersect(safe) != viewport) return null
            return SaveFrame(action.id, parent?.id, Rect(action.positionInWindow, action.size.toSize()),
                action.boundsInWindow, safe, viewport, axis?.value?.invoke() ?: 0f, axis?.maxValue?.invoke() ?: 0f)
        }

        fun poll(): SaveFrame? {
            view.postInvalidateOnAnimation()
            return stable?.takeIf { it == frame() }
        }

        fun status() = "focus=${view.hasWindowFocus()} animations=${active.size} " +
            "ime=${view.rootWindowInsets?.getInsets(WindowInsets.Type.ime())} last=$previous stable=$stable"
    }

    @Test fun rotatedSeasonDraftHasReachableSaveWithKeyboard() {
        val requested = windowState("initial")
        val initial = compose.activity.resources.configuration.orientation
        tap("Создать сезон")
        type("Название", "Лето")
        viewport()
        var probe: SeasonProbe? = null
        try {
            rotate(true)
            compose.waitUntil(10000) { compose.runOnUiThread { compose.activity.window.decorView.hasWindowFocus() } }
            val name = hasSetTextAction() and hasText("Лето")
            val field = find(name)
            val node = field.fetchSemanticsNode()
            val window = compose.runOnUiThread { SeasonProbe(node, compose.activity) }
            probe = window
            field.performClick()
            fun awaitFrame(visible: Boolean): SaveFrame {
                var result: SaveFrame? = null
                compose.waitUntil(10000) {
                    result = compose.runOnUiThread { window.poll() }
                    result?.let { !visible || it.fullyVisible() } == true
                }
                return requireNotNull(result).also { Log.i("RV03", "visibleRequired=$visible $it") }
            }
            val before = awaitFrame(false)
            if (before.parent != null && !before.fullyVisible()) {
                val dy = when {
                    before.raw.bottom > before.viewport.bottom -> before.raw.bottom - before.viewport.bottom
                    else -> before.raw.top - before.viewport.top
                }
                check(dy != 0f && before.offset + dy in 0f..before.max) { "Unreachable $before dy=$dy" }
                val parent = SemanticsMatcher("Season scroll parent") { it.id == before.parent }
                compose.onNode(parent and hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) {
                    assertTrue(it(0f, dy))
                }
            }
            val after = awaitFrame(true)
            val found = find(button("Сохранить"))
            val action = found.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            assertEquals(after.id, action.id)
            val bounds = action.boundsInWindow
            assertEquals(after.raw, bounds)
            find(name).assertIsFocused()
            viewport()
            compose.runOnIdle {
                val view = compose.activity.window.decorView
                val insets = view.rootWindowInsets
                assertTrue(insets.isVisible(WindowInsets.Type.ime()))
                val safe = insets.getInsets(WindowInsets.Type.ime() or WindowInsets.Type.systemBars())
                assertTrue(bounds.top >= safe.top - 1 && bounds.bottom <= view.height - safe.bottom + 1)
            }
            Espresso.pressBack()
            compose.waitUntil(10000) {
                compose.runOnUiThread {
                    !compose.activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime())
                }
            }
            see("Лето")
            tap("Назад")
            dialog("Выйти")
            selected("Обзор")
            assertTrue(rows().isEmpty())
        } catch (failure: Throwable) {
            Log.e("RV03", compose.runOnUiThread { probe?.status() ?: "Before binding" })
            runCatching { compose.onAllNodes(isRoot()).printToLog("Journey", maxDepth = 12) }.onFailure { failure.addSuppressed(it) }
            throw failure
        } finally {
            compose.runOnUiThread { probe?.close() }
            rotate(initial == Configuration.ORIENTATION_LANDSCAPE)
            compose.activityRule.scenario.onActivity { it.requestedOrientation = requested }
            windowState("restored")
        }
    }

    private fun name(value: String, duplicate: Boolean = false) {
        type("Название", value)
        dialog("Сохранить")
        if (duplicate) see("Такое название уже есть в справочнике")
        else compose.waitUntil(15000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun directoriesRetrySearchDuplicatesRenameAndRetainIdsWithoutCreatingCycles() {
        val season = seed(count = 0)
        compose.runOnIdle { failCatalog = true }
        tap("Хозяйство")
        tap("Справочники")
        find(button("Повторить"))
        compose.onAllNodes(hasText("Справочник пока пуст")).assertCountEquals(0)
        compose.runOnIdle { failCatalog = false }
        tap("Повторить")
        type("Поиск по названию", "  АГРОЛУК  ")
        see("Ничего не найдено")
        tap("Добавить культуру")
        name("Агролук")
        see("Сорта · Агролук")
        val crop = runBlocking { crops.observeCrops().first().single { it.name == "Агролук" }.id }
        tap("Добавить культуру")
        name("агролук", true)
        dialog("Отмена")
        dialog("Выйти")
        tap("Переименовать")
        name("Агролук ранний")
        tap("Сорта · Агролук ранний")
        see("Справочник пока пуст")
        tap("Добавить сорт")
        name("Восток")
        val variety = runBlocking { varieties.observeVarieties(crop).first().single().id }
        tap("Добавить сорт")
        name("ВОСТОК", true)
        dialog("Отмена")
        dialog("Выйти")
        tap("Восток")
        name("Восток новый")
        compose.activityRule.scenario.recreate()
        see("Восток новый")
        tap("Назад")
        see("  АГРОЛУК  ")
        tap("Очистить поиск")
        tap("Назад")
        tap("Хозяйство")
        tap("Категории расходов")
        type("Поиск по названию", "Агротара")
        tap("Добавить категорию")
        name("Агротара")
        val category = runBlocking { categories.observeCategories().first().single { it.name == "Агротара" }.id }
        tap("Добавить категорию")
        name("АГРОТАРА", true)
        dialog("Отмена")
        dialog("Выйти")
        find(button("Агротара") and !hasSetTextAction()).performClick()
        name("Агротара новая")
        runBlocking {
            assertEquals("Агролук ранний", crops.observeCropById(crop).first()!!.name)
            val row = varieties.observeVarieties(crop).first().single()
            assertEquals(variety, row.id)
            assertEquals("Восток новый", row.name)
            assertEquals("Агротара новая", categories.observeById(category).first()!!.name)
            assertTrue(cycles.observeProductionCycles(season).first().isEmpty())
        }
    }

    @Test fun inlineNamesSurviveDiscardedParentsAndRenameUpdatesExistingLinks() {
        val id = seed()
        selection.value = id
        see("Позиции: 1")
        tap("Культуры")
        tap("Добавить культуру")
        tap("Культура: Выберите культуру")
        dialog("Добавить культуру")
        name("Агролук")
        see("Культура: Агролук")
        tap("Сорт: Без сорта")
        dialog("Добавить сорт")
        name("Восток")
        see("Сорт: Восток")
        tap("Назад")
        dialog("Выйти")
        tap("Обзор")
        find(action and isEnabled()).performClick()
        tap("Расход")
        tap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        tap("Добавить категорию")
        name("Агротара")
        see("Категория: Агротара")
        tap("Назад")
        dialog("Выйти")
        tap("Хозяйство")
        tap("Справочники")
        type("Поиск по названию", "Картофель")
        tap("Переименовать")
        name("Картофель новый")
        tap("Назад")
        tap("Культуры")
        see("Картофель новый")
        runBlocking {
            val crop = crops.observeCrops().first().single { it.name == "Агролук" }
            assertEquals("Восток", varieties.observeVarieties(crop.id).first().single().name)
            assertTrue(categories.observeCategories().first().any { it.name == "Агротара" })
            assertEquals(1, cycles.observeProductionCycles(id).first().size)
            assertTrue(expenses.observeBySeason(id).first().items.isEmpty())
        }
    }

    private fun offset(): Float {
        val range = find(list).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        return compose.runOnIdle { range.value() }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun themeRecolorsActivityKeepsNavigationModeFiltersSelectionAndScroll() {
        val id = seed(count = 15, costs = 2)
        selection.value = id
        see("Позиции: 15")
        tap("Культуры")
        find(list).performScrollToIndex(8)
        val scroll = offset()
        assertTrue(scroll > 0)
        tap("Журнал")
        tap("Расходы")
        tap("Фильтры")
        dialog("Производственный")
        dialog("Применить")
        see("Всего расходов: 2,00 BYN")
        tap("Хозяйство")
        tap("Настройки")
        compose.onAllNodes(tab).assertCountEquals(0)
        fun checkMode(label: String, mode: ThemeMode, dark: Boolean) {
            val radio = find(option(label) and isSelected() and isEnabled())
            val image = radio.performScrollTo().captureToImage().toPixelMap()
            assertEquals(dark, image[image.width - 6, image.height / 2].luminance() < 0.4f)
            assertEquals(mode, runBlocking { theme.mode.first() })
        }
        val night = compose.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        checkMode("Системная", ThemeMode.System, night)
        tap("Светлая")
        checkMode("Светлая", ThemeMode.Light, false)
        tap("Тёмная")
        checkMode("Тёмная", ThemeMode.Dark, true)
        compose.activityRule.scenario.recreate()
        checkMode("Тёмная", ThemeMode.Dark, true)
        rotate(true)
        try {
            checkMode("Тёмная", ThemeMode.Dark, true)
        } finally {
            rotate(false)
        }
        tap("Системная")
        checkMode("Системная", ThemeMode.System, night)
        tap("Назад")
        selected("Журнал")
        find(hasText("Расходы") and isSelected())
        see("Всего расходов: 2,00 BYN")
        tap("Культуры")
        assertEquals(scroll, offset(), 0.001f)
        assertEquals(id, selection.value)
        assertTrue(attempts.isEmpty())
        runBlocking {
            assertEquals(15, cycles.observeProductionCycles(id).first().size)
            assertEquals(3, expenses.observeBySeason(id).first().items.size)
        }
    }
}
