package com.example.agroledger.feature.productioncycle

import com.example.agroledger.feature.settings.*
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.WindowInsets
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsetsAnimation
import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.text.AnnotatedString
import com.example.agroledger.ui.theme.ThemeMode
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource

@HiltAndroidTest
@UninstallModules(SeasonDataModule::class, UiPreferencesModule::class)
class CultureJourneyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AgroLedgerDatabase::class.java)
        .addCallback(catalogCallback).build()
    @BindValue @JvmField val theme: ThemeStore = object : ThemeStore {
        override val mode = MutableStateFlow(ThemeMode.System)
        override suspend fun save(mode: ThemeMode) { this.mode.value = mode }
    }
    private val selection = MutableStateFlow<UUID?>(null)
    @BindValue @JvmField val store: SelectedSeasonStore = object : SelectedSeasonStore {
        override val selectedSeasonId = selection
        override suspend fun selectSeason(id: UUID) = error("No automatic choice")
    }
    @BindValue @JvmField val clock: Clock = Clock.systemDefaultZone()
    @BindValue @JvmField val sales: SaleRepository = SaleRepositoryImpl(db) { clock }
    @BindValue @JvmField val seasons: SeasonRepository = SeasonRepositoryImpl(db)
    @BindValue @JvmField val crops: CropRepository = CropRepositoryImpl(db)
    @BindValue @JvmField val varieties: VarietyRepository = VarietyRepositoryImpl(db)
    private var pause: CompletableDeferred<Unit>? = null
    private val submissions = mutableListOf<UUID>()
    private var missing = false
    private val realCycles = ProductionCycleRepositoryImpl(db) { clock }
    @BindValue @JvmField val cycles: ProductionCycleRepository = object : ProductionCycleRepository by realCycles {
        override suspend fun create(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
                                    areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>):
            ProductionResult<com.example.agroledger.domain.model.ProductionCycle> {
            pause?.let {
                submissions.add(id)
                it.await()
            }
            return realCycles.create(id, seasonId, cropId, varietyId, areaSquareMeters, confirmations)
        }

        override fun observeDetailsById(id: UUID) =
            if (missing) kotlinx.coroutines.flow.flowOf(null) else realCycles.observeDetailsById(id)
    }
    @BindValue @JvmField val categories: ExpenseCategoryRepository = ExpenseCategoryRepositoryImpl(db)
    private var failCosts = false
    private var failMass = false
    private val realCosts = ExpenseRepositoryImpl(db) { clock }
    private val realMass = HarvestRepositoryImpl(db) { clock }
    @BindValue @JvmField val expenses: ExpenseRepository = object : ExpenseRepository by realCosts {
        override fun observeByCycle(cycleId: UUID) = if (failCosts) flow<Nothing> { throw java.io.IOException() }
            else realCosts.observeByCycle(cycleId)
    }
    @BindValue @JvmField val harvests: HarvestRepository = object : HarvestRepository by realMass {
        override fun observeCycleSnapshot(cycleId: UUID) = if (failMass) flow<Nothing> { throw java.io.IOException() }
            else realMass.observeCycleSnapshot(cycleId)
    }

    @get:Rule(order = 0)
    val storage: ExternalResource = object : ExternalResource() {
        override fun after() {
            db.close()
        }
    }
    @get:Rule(order = 1) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 2) val compose = createAndroidComposeRule<MainActivity>()

    private val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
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

    private val search = "Поиск культуры или сорта"

    private fun enter(season: UUID, count: Int) {
        selection.value = season
        see("Позиции: $count")
        tap("Культуры")
        see("Культуры: $count")
    }

    private fun potato() {
        tap("Культура: Выберите культуру")
        type("Поиск по названию", "Картофель")
        dialog("Картофель")
        see("Сорт: Без сорта")
    }

    @Test fun varietiesQueryAndOldActionsStayScopedAcrossRootsThemeAndSeason() {
        val first = seed(costs = 1)
        val second = seed("Лето")
        runBlocking {
            val crop = cycles.observeProductionCycles(first).first().single().cropId
            val gala = varieties.observeVarieties(crop).first().single { it.name == "Гала" }
            val sort = UUID.randomUUID()
            varieties.create(sort, crop, "Пробный")
            cycles.create(UUID.randomUUID(), first, crop, gala.id, 1)
            cycles.create(UUID.randomUUID(), first, crop, sort, 0)
            seasons.complete(second)
        }
        enter(first, 3)
        type(search, "кАРт")
        see("Культуры: 3")
        type(search, "пРОБ")
        find(button("Пробный") and hasText("0 га") and hasText("0,00 BYN"))
        val old = capture(button("Пробный"))
        val change = find(hasSetTextAction()).fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        tap("Журнал")
        tap("Расходы")
        tap("Фильтры")
        dialog("Производственный")
        dialog("Применить")
        see("Всего расходов: 1,00 BYN")
        tap("Культуры")
        selected("Культуры")
        compose.runOnIdle { old(); change(AnnotatedString("Гала")) }
        see("пРОБ")
        tap("Пробный")
        see("Управление выращиванием")
        tap("Назад")
        see("пРОБ")
        runBlocking { theme.save(ThemeMode.Dark) }
        compose.activityRule.scenario.recreate()
        see("пРОБ")
        selection.value = second
        see("Лето · Завершённый")
        see("пРОБ")
        see("Ничего не найдено")
        tap("Очистить поиск")
        find(button("Без сорта") and hasText("0,00 BYN"))
        selection.value = first
        find(button("Без сорта") and hasText("2,00 BYN"))
        type(search, "ГАл")
        find(button("Гала") and hasText("0,0001 га"))
        type(search, "2,00")
        see("Ничего не найдено")
        tap("Журнал")
        see("Всего расходов: 1,00 BYN")
        assertEquals(first, selection.value)
    }

    @Test fun missingCycleAndIndependentFailuresNeverSubstituteZeros() {
        enter(seed(costs = 1), 1)
        failCosts = true
        tap("Без сорта")
        see("Не удалось загрузить расходы культуры")
        see("0 т")
        compose.onNodeWithText("0,00 BYN").assertDoesNotExist()
        failCosts = false
        failMass = true
        tap("Повторить")
        see("2,00 BYN")
        see("Не удалось загрузить урожай")
        compose.onNodeWithText("0 т").assertDoesNotExist()
        failMass = false
        tap("Повторить")
        see("0 т")
        see("2,00 BYN")
        tap("Назад")
        selected("Культуры")
        missing = true
        tap("Без сорта")
        see("Запись не найдена")
        compose.onNodeWithText("Добавить урожай").assertDoesNotExist()
    }

    @Test fun fixedCardFinanceHistoryBothEditsAndStaleVisit() {
        val season = seed(costs = 1)
        val other = seed("Другое поле")
        val id = runBlocking { cycles.observeProductionCycles(season).first().single().id }
        val record = UUID.randomUUID()
        runBlocking {
            assertTrue(harvests.create(HarvestInput(record, id, 1000, LocalDate.now(clock), "Копка")) is HarvestResult.Success)
        }
        enter(season, 1)
        tap("Без сорта")
        val old = capture(button("История"))
        selection.value = other
        tap("Финансы")
        see("Поле · Активный")
        see("2,00 BYN")
        see("Производственные")
        see("Реализационные")
        compose.onAllNodesWithText("1,00 BYN").assertCountEquals(2)
        tap("Назад")
        see("Управление выращиванием")
        tap("Назад")
        see("Другое поле · Активный")
        selection.value = season
        find(button("Без сорта") and hasText("2,00 BYN")).performClick()
        see("Финансы")
        compose.runOnIdle { old() }
        see("Управление выращиванием")
        tap("История")
        see("История")
        tap("Копка")
        type("Сколько собрали?", "0,002")
        tap("Сохранить")
        see("История")
        find(hasText("Всего урожая: 0,002 т") and hasClickAction())
        find(button("Копка") and hasText("0,002 т"))
        val entry = runBlocking { expenses.observeByCycle(id).first().items.single { it.expense.comment == "Строка 0" } }
        find(list).performScrollToNode(hasText("Строка 0"))
        tap("Строка 0")
        type("Сумма, BYN", "4")
        tap("Сохранить")
        see("История")
        find(list).performScrollToNode(hasText("Всего расходов: 5,00 BYN"))
        tap("Назад")
        see("5,00 BYN")
        see("0,002 т")
        runBlocking {
            assertEquals(2000L, harvests.observeById(record).first()!!.weightGrams)
            assertEquals(400L, expenses.observeById(entry.expense.id).first()!!.amountKopecks)
        }
    }

    @Test fun duplicateCancelThenReplaceFormWithoutWritingOrSelecting() {
        val season = seed()
        enter(season, 1)
        tap("Добавить культуру")
        potato()
        type("Площадь", "20")
        tap("Сохранить")
        val open = "Открыть существующую культуру"
        tap(open)
        val stale = capture(button(open) and hasAnyAncestor(isDialog()))
        dialog("Отмена")
        see("20")
        tap(open)
        see("Открыть культуру без сохранения изменений?")
        compose.runOnIdle { stale() }
        see("Открыть культуру без сохранения изменений?")
        dialog(open)
        see("0,01 га")
        see("Финансы")
        tap("Назад")
        selected("Культуры")
        assertEquals(100L, runBlocking { cycles.observeProductionCycles(season).first().single().areaSquareMeters })
        assertEquals(season, selection.value)
    }

    @Test fun sameDispatchBackAndReopenedPickerRejectOldSelectAddDismissAndDiscard() {
        enter(seed(), 1)
        tap("Добавить культуру")
        val set = find(hasSetTextAction()).fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        val back = capture(button("Назад"))
        compose.runOnIdle { assertTrue(set(AnnotatedString("1,25"))); back() }
        val exit = capture(button("Выйти"))
        dialog("Продолжить ввод")
        see("Эквивалент: 0,0125 га")
        tap("Назад")
        see("Выйти без сохранения изменений?")
        compose.runOnIdle { exit() }
        dialog("Продолжить ввод")
        potato()
        tap("Сорт: Без сорта")
        type("Поиск по названию", "Гала")
        val old = listOf("Гала", "Добавить сорт", "Отмена").map {
            capture(button(it) and hasAnyAncestor(isDialog()) and !hasSetTextAction())
        }
        dialog("Отмена")
        find(button("Сорт: Без сорта") and isFocused())
        tap("Сорт: Без сорта")
        find(hasSetTextAction() and hasAnyAncestor(isDialog()))
        compose.runOnIdle { old.forEach { it() } }
        dialog("Без сорта")
        see("Сорт: Без сорта")
        tap("Гектары")
        see("Эквивалент: 1,25 сот.")
        compose.activityRule.scenario.recreate()
        see("0.0125")
        see("Эквивалент: 1,25 сот.")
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

    private data class SaveFrame(
        val id: Int, val raw: Rect, val clipped: Rect, val viewport: Rect,
        val offset: Float, val max: Float, val inScroll: Boolean, val safeBottom: Float,
    ) {
        val visible get() = raw == clipped && raw.height > 0 && raw.bottom <= safeBottom &&
            (!inScroll || (raw.top >= viewport.top && raw.bottom <= viewport.bottom))
    }

    // isVisible(ime) can be true while the fixed button is still being replaced by the scrollable one.
    private class FormProbe(private val decor: ViewGroup, private val owner: SemanticsOwner) {
        private val observer = View(decor.context)
        private val animations = mutableSetOf<WindowInsetsAnimation>()
        private val save = hasText("Сохранить") and hasClickAction()
        val scroller = hasScrollAction() and hasAnyDescendant(hasSetTextAction() and hasText("Площадь"))
        private var previous: SaveFrame? = null
        private var stable: SaveFrame? = null
        private val draw = ViewTreeObserver.OnPreDrawListener {
            val frame = sample("draw")
            stable = frame?.takeIf { it == previous }
            previous = frame
            true
        }

        init {
            // Observe a sibling without replacing Compose's own inset animation callback.
            observer.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onPrepare(animation: WindowInsetsAnimation) {
                    if (animation.typeMask and WindowInsets.Type.ime() != 0) animations.add(animation)
                }
                override fun onProgress(insets: WindowInsets, running: MutableList<WindowInsetsAnimation>) = insets
                override fun onEnd(animation: WindowInsetsAnimation) { animations.remove(animation) }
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

        // All coordinates, including the unclipped size, refer to the same window and UI frame.
        fun sample(stage: String): SaveFrame? {
            val tree = nodes(owner.rootSemanticsNode).toList()
            val target = tree.singleOrNull { save.matches(it) }
            val scroll = tree.singleOrNull { scroller.matches(it) }
            val axis = scroll?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
            val insets = decor.rootWindowInsets
            val ime = insets.getInsets(WindowInsets.Type.ime())
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val shown = insets.isVisible(WindowInsets.Type.ime())
            val bottom = (decor.height - maxOf(ime.bottom, bars.bottom)).toFloat()
            val frame = if (target == null || scroll == null || axis == null) null else SaveFrame(
                target.id, Rect(target.positionInWindow, target.size.toSize()), target.boundsInWindow,
                scroll.boundsInWindow, axis.value(), axis.maxValue(), hasAnyAncestor(scroller).matches(target), bottom,
            )
            if (stage != "poll" && (stage != "draw" || frame != previous)) {
                val focus = tree.filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map { it.id }
                Log.i("RV02", "t=${SystemClock.uptimeMillis()} $stage win=${decor.width}x${decor.height} " +
                    "density=${decor.resources.displayMetrics.density} imeVisible=$shown ime=$ime bars=$bars " +
                    "anim=${animations.size} windowFocus=${decor.hasWindowFocus()} focus=$focus $frame")
            }
            if (frame == null || !decor.hasWindowFocus() || !shown || ime.bottom <= 0 || animations.isNotEmpty()) return null
            // The scroll viewport or the fixed action must actually have reached the safe edge.
            val edge = if (frame.inScroll) frame.viewport.bottom else frame.raw.bottom
            return frame.takeIf { edge == bottom }
        }

        fun settled(): SaveFrame? {
            decor.postInvalidateOnAnimation()
            return stable?.takeIf { it == sample("poll") }
        }
    }

    private fun orientation(stage: String) = compose.runOnUiThread {
        val activity = compose.activity
        val view = activity.window.decorView
        Log.i("RV02", "t=${SystemClock.uptimeMillis()} $stage requested=${activity.requestedOrientation} " +
            "orientation=${activity.resources.configuration.orientation} win=${view.width}x${view.height} " +
            "focus=${view.hasWindowFocus()} ime=${view.rootWindowInsets?.isVisible(WindowInsets.Type.ime())}")
        activity.requestedOrientation
    }

    @Test fun landscapeImeBackKeepsCycleDraftAndSaveReachable() {
        val requested = orientation("initial")
        val initial = compose.activity.resources.configuration.orientation
        enter(seed(), 1)
        tap("Добавить культуру")
        see("Культура: Выберите культуру")
        var probe: FormProbe? = null
        try {
            rotate(true)
            orientation("rotated")
            compose.waitUntil(10000) { compose.runOnUiThread { compose.activity.hasWindowFocus() } }
            val field = find(hasText("Площадь") and hasSetTextAction())
            val owner = requireNotNull(field.fetchSemanticsNode().root).semanticsOwner
            val form = compose.runOnUiThread { FormProbe(compose.activity.window.decorView as ViewGroup, owner) }
            probe = form
            fun sample(stage: String) = compose.runOnUiThread { form.sample(stage) }
            fun awaitFrame(visible: Boolean): SaveFrame {
                var ready: SaveFrame? = null
                compose.waitUntil(10000) {
                    ready = compose.runOnUiThread { form.settled() }?.takeIf { !visible || it.visible }
                    ready != null
                }
                return requireNotNull(ready)
            }
            sample("beforeInput")
            field.performScrollTo().performClick().performTextReplacement("5")
            sample("afterInput")
            see("Эквивалент: 0,05 га")
            val save = find(button("Сохранить"))
            val before = awaitFrame(visible = false)
            sample("beforeScroll")
            if (before.inScroll && !before.visible) {
                val delta = if (before.raw.top < before.viewport.top) before.raw.top - before.viewport.top
                    else before.raw.bottom - before.viewport.bottom
                assertTrue("Save outside scroll range: $before", before.offset + delta in 0f..before.max)
                compose.onNode(form.scroller).performSemanticsAction(SemanticsActions.ScrollBy) {
                    assertTrue("Scroll rejected: $before", it(0f, delta))
                }
            }
            sample("afterScroll")
            val reached = awaitFrame(visible = true)
            assertEquals(reached, sample("assert"))
            save.assertIsDisplayed().assertIsEnabled()
            assertTrue("Save must remain fully visible above IME", sample("verified")?.visible == true)
            Espresso.pressBack()
            compose.waitUntil(10000) {
                compose.runOnUiThread {
                    !compose.activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime())
                }
            }
            sample("back")
            see("Эквивалент: 0,05 га")
            tap("Назад")
            dialog("Продолжить ввод")
            see("5")
        } catch (failure: Throwable) {
            compose.runOnUiThread { probe?.sample("failed") }
            compose.onRoot().printToLog("Journey")
            throw failure
        } finally {
            compose.runOnUiThread { probe?.close() }
            rotate(initial == Configuration.ORIENTATION_LANDSCAPE)
            compose.activityRule.scenario.onActivity { it.requestedOrientation = requested }
            compose.waitUntil(15000) { compose.activity.resources.configuration.orientation == initial }
            orientation("restored")
        }
    }

    @Test fun suspendedCreateRejectsRepeatAndBackAndSurvivesRecreation() {
        val season = seed(count = 0)
        enter(season, 0)
        tap("Добавить культуру")
        potato()
        type("Площадь", "0,01")
        val save = capture(button("Сохранить"))
        val back = capture(button("Назад"))
        val barrier = CompletableDeferred<Unit>()
        compose.runOnIdle {
            pause = barrier
            save()
            save()
            back()
        }
        try {
            find(button("Сохранение…")).assertIsNotEnabled()
            find(button("Назад")).assertIsNotEnabled()
            Espresso.pressBack()
            compose.activityRule.scenario.recreate()
            find(button("Сохранение…")).assertIsNotEnabled()
            compose.runOnIdle { back(); save() }
            assertEquals(1, submissions.size)
            assertTrue(runBlocking { cycles.observeProductionCycles(season).first().isEmpty() })
        } finally {
            barrier.complete(Unit)
        }
        see("Культуры: 1")
        val cycle = runBlocking { cycles.observeProductionCycles(season).first().single() }
        assertEquals(submissions.single(), cycle.id)
        assertEquals(1L, cycle.areaSquareMeters)
        compose.runOnIdle { save() }
        selected("Культуры")
        assertEquals(1, submissions.size)
    }

    @Test fun editDuplicateWithVarietyReturnsToManagementOfUnchangedOriginal() {
        val season = seed()
        val target = UUID.randomUUID()
        val source = runBlocking {
            val row = cycles.observeProductionCycles(season).first().single()
            val gala = varieties.observeVarieties(row.cropId).first().single { it.name == "Гала" }
            cycles.create(target, season, row.cropId, gala.id, 4200)
            row
        }
        enter(season, 2)
        tap("Без сорта")
        tap("Управление выращиванием")
        tap("Изменить данные выращивания")
        find(button("Сорт: Без сорта") and isEnabled()).performClick()
        type("Поиск по названию", "Гала")
        dialog("Гала")
        type("Площадь", "0,03")
        tap("Сохранить")
        tap("Открыть существующую культуру")
        dialog("Открыть существующую культуру")
        see("Гала")
        see("0,42 га")
        tap("Назад")
        see("Изменить данные выращивания")
        see("Без сорта")
        see("0,01 га")
        val unchanged = runBlocking { cycles.observeProductionCycles(season).first() }
        assertEquals(2, unchanged.size)
        assertEquals(source, unchanged.single { it.id == source.id })
        assertEquals(4200L, unchanged.single { it.id == target }.areaSquareMeters)
        assertEquals(season, selection.value)
    }

    @Test fun switchedSeasonResetsScrollButKeepsSearchAfterNestedRoundTrip() {
        val first = seed()
        val second = seed("Июнь")
        val last = runBlocking {
            val crop = cycles.observeProductionCycles(first).first().single().cropId
            repeat(10) { index ->
                val sort = UUID.randomUUID()
                varieties.create(sort, crop, "Грядка $index")
                for (id in listOf(first, second)) cycles.create(UUID.randomUUID(), id, crop, sort, 10)
            }
            cycles.observeDetails(first).first().last { it.varietyName != null }.varietyName!!
        }
        enter(first, 11)
        type(search, "Гряд")
        see("Культуры: 10")
        find(list).performScrollToIndex(10)
        find(button(last)).assertIsDisplayed().performClick()
        see("Финансы")
        tap("Назад")
        find(button(last)).assertIsDisplayed()
        selection.value = second
        find(button("Июнь · Активный")).assertIsDisplayed()
        find(hasSetTextAction() and hasText("Гряд")).assertIsDisplayed()
        val range = find(list).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals(0f, compose.runOnIdle { range.value() }, 0.001f)
    }

    private fun areaSetter() = requireNotNull(find(hasText("Площадь") and hasSetTextAction())
        .fetchSemanticsNode().config[SemanticsActions.SetText].action)

    private fun saveArea(season: UUID, meters: Long) {
        tap("Сохранить")
        see("Культуры: 1")
        val saved = runBlocking { cycles.observeProductionCycles(season).first().single() }
        assertEquals(meters, saved.areaSquareMeters)
    }

    @Test fun queuedAreTextCannotBecomeHectaresBeforeRecomposition() {
        val season = seed(count = 0)
        enter(season, 0)
        tap("Добавить культуру")
        potato()
        type("Площадь", "10")
        see("Эквивалент: 0,1 га")
        val old = areaSetter()
        val hectares = capture(button("Гектары"))
        compose.runOnIdle {
            hectares()
            // A queued intermediate edit also prevents a same-string IME deduplication.
            old(AnnotatedString("1"))
            old(AnnotatedString("10"))
        }
        find(button("Гектары") and isSelected())
        saveArea(season, 1000)
    }

    @Test fun areHectareAreRoundTripRejectsFirstSetter() {
        val season = seed(count = 0)
        enter(season, 0)
        tap("Добавить культуру")
        potato()
        type("Площадь", "10")
        val old = areaSetter()
        val hectares = capture(button("Гектары"))
        val ares = capture(button("Сотки"))
        compose.runOnIdle {
            hectares()
            ares()
            old(AnnotatedString("99"))
        }
        find(button("Сотки") and isSelected())
        tap("Гектары")
        see("Эквивалент: 10 сот.")
        tap("Сотки")
        find(button("Сотки") and isSelected())
        compose.runOnIdle { old(AnnotatedString("77")) }
        saveArea(season, 1000)
    }

    @Test fun sequentialAreaInputSurvivesInvalidUnitSwitchAndSavesExactMeters() {
        val season = seed(count = 0)
        enter(season, 0)
        tap("Добавить культуру")
        potato()
        val set = areaSetter()
        val hectares = capture(button("Гектары"))
        compose.runOnIdle {
            for (text in listOf("1", "12", "12,")) assertTrue(set(AnnotatedString(text)))
            hectares()
        }
        see("Введите число с запятой или точкой")
        see("12,")
        find(button("Сотки") and isSelected())
        compose.runOnIdle {
            assertTrue(set(AnnotatedString("12,3")))
            assertTrue(set(AnnotatedString("12,34")))
        }
        see("Эквивалент: 0,1234 га")
        saveArea(season, 1234)
    }

    @Test fun focusReturnsAfterSelectDismissAndInlineCreation() {
        enter(seed(count = 0), 0)
        tap("Добавить культуру")
        potato()
        find(button("Культура: Картофель") and isFocused())
        tap("Сорт: Без сорта")
        dialog("Отмена")
        find(button("Сорт: Без сорта") and isFocused())
        tap("Сорт: Без сорта")
        dialog("Добавить сорт")
        type("Название", "Ранний урожай")
        dialog("Сохранить")
        find(button("Сорт: Ранний урожай") and isFocused())
        tap("Культура: Картофель")
        dialog("Добавить культуру")
        type("Название", "Пробная культура")
        dialog("Сохранить")
        find(button("Культура: Пробная культура") and isFocused())
        see("Сорт: Без сорта")
    }
}
