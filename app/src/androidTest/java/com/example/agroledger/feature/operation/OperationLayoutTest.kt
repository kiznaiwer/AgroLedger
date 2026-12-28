package com.example.agroledger.feature.operation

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
import com.example.agroledger.data.mapper.toEntity
import com.example.agroledger.data.local.catalogCallback
import com.example.agroledger.data.repository.*
import com.example.agroledger.domain.model.ExpenseType
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.Byn
import com.example.agroledger.domain.validation.MassUnit
import com.example.agroledger.feature.expense.*
import com.example.agroledger.feature.harvest.*
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.AgroLedgerTheme
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class OperationLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
        AgroLedgerDatabase::class.java).addCallback(catalogCallback).build()
    private val season = UUID.randomUUID()
    private val cycle = UUID.randomUUID()
    private val id = UUID.randomUUID()
    private val clock = Clock.systemDefaultZone()
    private val seasons = SeasonRepositoryImpl(db)
    private val cycles = ProductionCycleRepositoryImpl(db) { clock }
    private val harvests = HarvestRepositoryImpl(db) { clock }
    private val expenses = ExpenseRepositoryImpl(db) { clock }
    private val categories = ExpenseCategoryRepositoryImpl(db)
    private val ready = MutableStateFlow(true)
    private val source = object : ExpenseCategoryRepository by categories {
        override fun observeCategories() = combine(ready, categories.observeCategories()) { ok, rows ->
            if (!ok) throw java.io.IOException()
            rows
        }
    }
    private val expense = ExpenseFormViewModel(expenses, source, seasons, cycles, { clock }, SavedStateHandle())
    private val harvest = HarvestFormViewModel(harvests, seasons, cycles, { clock }, SavedStateHandle())

    @Before fun init() {
        runBlocking {
            val today = LocalDate.now(clock)
            seasons.create(season, "Длинное название сезона северного участка", today, null, null)
            val crop = CropRepositoryImpl(db).observeCrops().first().first()
            cycles.create(cycle, season, crop.id, null, 10)
            val category = categories.observeCategories().first().first()
            expenses.create(ExpenseInput(id, cycle, category.id, ExpenseType.PRODUCTION, Long.MAX_VALUE, today))
            val now = clock.instant()
            db.harvestDao().insert(HarvestInput(id, cycle, Long.MAX_VALUE, today).toEntity(now, now))
        }
        compose.runOnUiThread {
            expense.start(ExpenseMode.EDIT, id)
            harvest.start(HarvestMode.EDIT, id)
        }
        compose.waitUntil(15000) {
            expense.state.value.positions.data != null && harvest.state.value.previewGrams != null
        }
    }

    @After fun close() {
        expense.viewModelScope.cancel()
        harvest.viewModelScope.cancel()
        db.close()
    }

    @Composable
    private fun Editor(cost: Boolean) {
        val layer = remember { FormLayer() }
        if (cost) ExpenseScreen(expense, ExpenseMode.EDIT, id, layer, { true }, { expense.leave() }) {}
        else HarvestScreen(harvest, HarvestMode.EDIT, id, layer, { true }, harvest::leave) {}
    }

    private fun touch(label: String) {
        val node = compose.onNode(hasText(label) and hasClickAction() and !hasSetTextAction())
        if (compose.onAllNodes(hasText(label) and hasAnyAncestor(hasScrollAction()))
                .fetchSemanticsNodes().isNotEmpty()) node.performScrollTo()
        val actual = node.assertIsDisplayed().fetchSemanticsNode()
        val rect = actual.touchBoundsInRoot
        val minimum = with(actual.layoutInfo.density) { 48.dp.roundToPx() }
        assertTrue("$label $rect minimum=$minimum", rect.width >= minimum && rect.height >= minimum)
    }

    private data class Viewport(val width: Int, val scale: Float, val dark: Boolean, val cost: Boolean)

    @Test fun bothFormsKeepExactLongValuesReachableSaveErrorsAndActions() {
        val config = mutableStateOf(Viewport(360, 1f, false, false))
        compose.setContent {
            val v = config.value
            val window = LocalWindowInfo.current.containerSize
            val density = Density(minOf(window.width / v.width.toFloat(), window.height / 760f), v.scale)
            CompositionLocalProvider(LocalDensity provides density) {
                AgroLedgerTheme(darkTheme = v.dark) {
                    Box(Modifier.width(v.width.dp).height(760.dp).testTag("viewport")) {
                        key(v) { Editor(v.cost) }
                    }
                }
            }
        }
        for (cost in listOf(false, true)) for (dark in listOf(false, true)) {
            for ((width, scale) in listOf(360 to 1f, 360 to 1.5f, 360 to 2f, 320 to 2f)) {
                compose.runOnIdle { config.value = Viewport(width, scale, dark, cost) }
                val box = compose.onNodeWithTag("viewport").assertWidthIsEqualTo(width.dp).assertHeightIsEqualTo(760.dp)
                assertEquals(scale, box.fetchSemanticsNode().layoutInfo.density.fontScale, 0.001f)
                touch("Назад")
                touch("Сохранить")
                touch("Добавить комментарий")
                touch(if (cost) "Удалить расход" else "Удалить сбор")
                val text = if (cost) Byn.format(Long.MAX_VALUE) else MassUnit.TONNE.format(Long.MAX_VALUE)
                compose.onNode(hasSetTextAction() and hasText(text)).performScrollTo().assertIsDisplayed()
                if (cost) {
                    touch("На выращивание")
                    touch("На продажу")
                    touch("Добавить категорию")
                } else {
                    touch("кг")
                    touch("т")
                    val exact = formatMass(Long.MAX_VALUE)
                    compose.onNode(hasText(exact) or hasContentDescription(exact), useUnmergedTree = true)
                        .performScrollTo().assertIsDisplayed()
                }
            }
            compose.runOnIdle {
                if (cost) expense.amount("-1") else harvest.mass("0")
            }
            compose.onNodeWithText("Сохранить").performClick()
            compose.onNodeWithText(if (cost) "Сумма не может быть отрицательной" else "Введите массу больше нуля")
                .performScrollTo().assertIsDisplayed()
            if (!cost) {
                compose.onNodeWithText("Эквивалент:", substring = true).assertDoesNotExist()
                compose.onNodeWithText("Всего собрано после записи").assertDoesNotExist()
            }
            compose.runOnIdle {
                if (cost) expense.amount(Byn.format(Long.MAX_VALUE)) else harvest.mass(MassUnit.TONNE.format(Long.MAX_VALUE))
            }
            if (!cost) {
                compose.onNodeWithText("Введите массу больше нуля").assertDoesNotExist()
                compose.onNodeWithText("Эквивалент:", substring = true).performScrollTo().assertIsDisplayed()
                val exact = formatMass(Long.MAX_VALUE)
                compose.onNode(hasText(exact) or hasContentDescription(exact), useUnmergedTree = true)
                    .performScrollTo().assertIsDisplayed()
            }
        }
    }

    @Test fun removedCategoryPickerCannotTakeFocusAfterReadFailureAndRetry() {
        val focused = mutableStateOf(true)
        compose.setContent {
            val window = LocalWindowInfo.current
            val controlled = remember(window) {
                object : WindowInfo by window {
                    override val isWindowFocused get() = focused.value
                }
            }
            CompositionLocalProvider(LocalWindowInfo provides controlled) {
                AgroLedgerTheme(darkTheme = false) { Editor(true) }
            }
        }
        val category = hasText("Категория:", substring = true) and hasClickAction()
        compose.onNode(category).performClick()
        compose.runOnIdle { focused.value = false }
        compose.onNodeWithText("Отмена").performClick()
        compose.waitForIdle()
        ready.value = false
        compose.waitUntil(15000) { expense.state.value.choices.failed }
        compose.onNode(category).assertDoesNotExist()
        ready.value = true
        compose.onNodeWithText("Повторить").performClick()
        compose.waitUntil(15000) { compose.onAllNodes(category).fetchSemanticsNodes().size == 1 }
        val other = compose.onNodeWithText("Добавить категорию")
        other.performSemanticsAction(SemanticsActions.RequestFocus)
        other.assertIsFocused()
        compose.runOnIdle { focused.value = true }
        other.assertIsFocused()
        compose.onNode(category).assertIsNotFocused()
        assertEquals(Byn.format(Long.MAX_VALUE), expense.state.value.draft!!.amount)
    }

    private val categoryButton = hasText("Категория:", substring = true) and hasClickAction()
    private val positionButton = hasText("Позиция:", substring = true) and hasClickAction()
    private val windowFocused = mutableStateOf(true)
    private lateinit var activityView: android.view.View

    private fun keyboardMode() {
        // Delay only the value visible to FormTrigger. The Android window itself
        // must be back from the dialog and able to grant keyboard focus.
        compose.waitUntil(15000) { compose.runOnUiThread { activityView.hasWindowFocus() } }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB)
        compose.waitForIdle()
    }

    private fun showControlledForm(cost: Boolean = true) {
        compose.setContent {
            activityView = androidx.compose.ui.platform.LocalView.current
            val window = LocalWindowInfo.current
            val controlled = remember(window) {
                object : WindowInfo by window {
                    override val isWindowFocused get() = windowFocused.value
                }
            }
            CompositionLocalProvider(LocalWindowInfo provides controlled) {
                AgroLedgerTheme(darkTheme = false) { Editor(cost) }
            }
        }
    }

    private fun delayReturn(trigger: SemanticsMatcher, action: String = "Отмена"): Int {
        val button = compose.onNode(trigger)
        val nodeId = button.fetchSemanticsNode().id
        button.performScrollTo().performClick()
        compose.runOnIdle { windowFocused.value = false }
        compose.onNode(hasText(action) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).assertDoesNotExist()
        keyboardMode()
        return nodeId
    }

    private fun checkFocusStaysOnAdd() {
        keyboardMode()
        val other = compose.onNodeWithText("Добавить категорию")
        other.performSemanticsAction(SemanticsActions.RequestFocus)
        other.assertIsFocused()
        compose.runOnIdle { windowFocused.value = true }
        compose.waitForIdle()
        compose.onNode(categoryButton).assertIsNotFocused()
        other.assertIsFocused()
    }

    @Test fun inlineCategoryCreationStillReturnsAfterChoicesRefresh() {
        showControlledForm()
        delayReturn(categoryButton)
        val add = compose.onNodeWithText("Добавить категорию")
        add.performScrollTo().performClick()
        val name = "Мульча RV01"
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
        compose.onNode(hasText("Сохранить") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(15000) {
            val now = expense.state.value
            now.choices.data?.categories?.any { it.name == name && it.id == now.draft?.category } == true
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        keyboardMode()
        val category = compose.onNodeWithText("Категория: $name")
        category.performSemanticsAction(SemanticsActions.RequestFocus)
        category.assertIsFocused()
        compose.runOnIdle { windowFocused.value = true }
        compose.waitForIdle()
        add.assertIsFocused()
        category.assertIsNotFocused()
    }

    private fun secondPosition(): Pair<UUID, String> {
        val target = UUID.randomUUID()
        val name = runBlocking {
            val first = cycles.observeProductionCycleById(cycle).first()!!
            val crop = CropRepositoryImpl(db).observeCrops().first().first { it.id != first.cropId }
            cycles.create(target, season, crop.id, null, 10)
            crop.name
        }
        compose.waitUntil(15000) {
            expense.state.value.positions.data?.size == 2 && harvest.state.value.context.data?.positions?.size == 2
        }
        return target to "$name · Без сорта"
    }

    private fun concurrentEdit() {
        val row = expense.state.value.choices.data!!.existing!!.expense
        runBlocking {
            assertTrue(expenses.update(ExpenseInput(id, cycle, row.categoryId, row.type, 777, row.date)) is ExpenseResult.Success)
        }
        compose.waitUntil(15000) { expense.state.value.conflict }
        compose.onNodeWithText("Загрузить актуальную запись").assertExists()
    }

    @Test fun delayedCategoryReturnCannotFollowDifferentTargetOnSameButton() {
        val (target, name) = secondPosition()
        showControlledForm()
        val buttonId = delayReturn(categoryButton)
        compose.runOnIdle { expense.cycle(target) }
        compose.onNodeWithText("Позиция: $name").assertExists()
        assertEquals(buttonId, compose.onNode(categoryButton).fetchSemanticsNode().id)
        checkFocusStaysOnAdd()
        assertEquals(target, expense.state.value.draft!!.cycle)
    }

    @Test fun delayedCategoryReturnCannotFollowConflictOnSameButton() {
        showControlledForm()
        val buttonId = delayReturn(categoryButton)
        concurrentEdit()
        assertEquals(buttonId, compose.onNode(categoryButton).fetchSemanticsNode().id)
        checkFocusStaysOnAdd()
        assertEquals(Byn.format(Long.MAX_VALUE), expense.state.value.draft!!.amount)
    }

    @Test fun explicitReloadDoesNotInheritDelayedPickerReturn() {
        showControlledForm()
        concurrentEdit()
        val original = expense.state.value.session
        delayReturn(categoryButton)
        val reload = hasText("Загрузить актуальную запись") and hasClickAction()
        compose.onNode(reload).performScrollTo().performClick()
        compose.onNode(reload and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(15000) {
            val now = expense.state.value
            now.session !== original && !now.conflict && now.positions.data != null
        }
        compose.onNode(hasSetTextAction() and hasText("7,77")).assertExists()
        checkFocusStaysOnAdd()
    }

    @Test fun latestPickerWinsAndOwnTargetChangeStillReturnsToPosition() {
        val (target, name) = secondPosition()
        showControlledForm()
        delayReturn(categoryButton)
        delayReturn(positionButton, name)
        assertEquals(target, expense.state.value.draft!!.cycle)
        compose.runOnIdle { windowFocused.value = true }
        compose.waitForIdle()
        compose.onNode(positionButton).assertIsFocused()
        compose.onNode(categoryButton).assertIsNotFocused()
        delayReturn(positionButton)
        delayReturn(categoryButton)
        compose.runOnIdle { windowFocused.value = true }
        compose.waitForIdle()
        compose.onNode(categoryButton).assertIsFocused()
        compose.onNode(positionButton).assertIsNotFocused()
    }

    @Test fun harvestMoveReturnsOnlyToTheTargetChosenByThatOpening() {
        val (target, name) = secondPosition()
        showControlledForm(cost = false)
        val move = hasText("Перенести на другую позицию", substring = true) and hasClickAction()
        delayReturn(move, name)
        assertEquals(target, harvest.state.value.draft!!.target!!.cycle)
        compose.runOnIdle { windowFocused.value = true }
        compose.waitForIdle()
        compose.onNode(move).assertIsFocused()
        val buttonId = delayReturn(move)
        compose.runOnIdle { harvest.cycle(cycle) }
        compose.waitForIdle()
        assertEquals(cycle, harvest.state.value.draft!!.target!!.cycle)
        assertEquals(buttonId, compose.onNode(move).fetchSemanticsNode().id)
        val other = compose.onNodeWithText("Добавить комментарий")
        other.performSemanticsAction(SemanticsActions.RequestFocus)
        other.assertIsFocused()
        compose.runOnIdle { windowFocused.value = true }
        compose.waitForIdle()
        compose.onNode(move).assertIsNotFocused()
        other.assertIsFocused()
    }
}
