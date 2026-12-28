package com.example.agroledger.feature.productioncycle

import com.example.agroledger.feature.settings.*
import androidx.activity.BackEventCompat
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.agroledger.MainActivity
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.catalogCallback
import com.example.agroledger.data.repository.CropRepositoryImpl
import com.example.agroledger.data.repository.ProductionCycleRepositoryImpl
import com.example.agroledger.data.repository.SeasonRepositoryImpl
import com.example.agroledger.data.repository.VarietyRepositoryImpl
import com.example.agroledger.data.settings.DataStoreSelectedSeasonStore
import com.example.agroledger.di.SeasonDataModule
import com.example.agroledger.domain.repository.CropRepository
import com.example.agroledger.domain.repository.ProductionCycleRepository
import com.example.agroledger.domain.repository.SeasonRepository
import com.example.agroledger.domain.repository.SelectedSeasonStore
import com.example.agroledger.domain.repository.VarietyRepository
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import com.example.agroledger.data.repository.ExpenseCategoryRepositoryImpl
import com.example.agroledger.data.repository.ExpenseRepositoryImpl
import com.example.agroledger.domain.repository.ExpenseInput
import com.example.agroledger.domain.repository.ExpenseResult
import com.example.agroledger.domain.repository.SeasonConfirmation
import com.example.agroledger.domain.repository.ExpenseRepository
import com.example.agroledger.domain.repository.ExpenseCategoryRepository
import com.example.agroledger.data.repository.HarvestRepositoryImpl
import com.example.agroledger.data.repository.SaleRepositoryImpl
import com.example.agroledger.domain.repository.SaleRepository
import com.example.agroledger.domain.model.Harvest
import com.example.agroledger.domain.model.ProductionCycle
import com.example.agroledger.domain.repository.HarvestConfirmations
import com.example.agroledger.domain.repository.HarvestInput
import com.example.agroledger.domain.repository.HarvestRepository
import com.example.agroledger.domain.repository.HarvestResult
import java.time.LocalDate
import java.time.Clock
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@HiltAndroidTest
@UninstallModules(SeasonDataModule::class, UiPreferencesModule::class)
@RunWith(AndroidJUnit4::class)
class ProductionJourneyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AgroLedgerDatabase::class.java)
        .addCallback(catalogCallback)
        .build()
    private val file = File(context.cacheDir, "journey-${UUID.randomUUID()}.preferences_pb")
    private val job = SupervisorJob()
    private val themeFile = File(context.cacheDir, "theme-${UUID.randomUUID()}.preferences_pb")
    @BindValue @JvmField val theme: ThemeStore = PreferenceThemeStore(
        PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO), produceFile = { themeFile })
    )
    private val selection = DataStoreSelectedSeasonStore(
        PreferenceDataStoreFactory.create(
            scope = CoroutineScope(job + Dispatchers.IO),
            produceFile = { file },
        ),
    )
    private var pauseSelection: CompletableDeferred<Unit>? = null
    private val started = CompletableDeferred<UUID>()

    @BindValue @JvmField val clock: Clock = Clock.systemDefaultZone()
    @BindValue @JvmField val sales: SaleRepository = SaleRepositoryImpl(db) { clock }
    @BindValue @JvmField val categories: ExpenseCategoryRepository = ExpenseCategoryRepositoryImpl(db)
    private val realExpenses = ExpenseRepositoryImpl(db) { clock }
    private var pauseExpense: CompletableDeferred<Unit>? = null
    private val expenseStarted = CompletableDeferred<Unit>()
    @BindValue @JvmField val expenses: ExpenseRepository = object : ExpenseRepository by realExpenses {
        override suspend fun create(input: ExpenseInput, confirmations: Set<SeasonConfirmation>):
            com.example.agroledger.domain.repository.ExpenseResult<com.example.agroledger.domain.model.Expense> {
            expenseStarted.complete(Unit)
            pauseExpense?.await()
            return realExpenses.create(input, confirmations)
        }
    }
    @BindValue @JvmField val seasons: SeasonRepository = SeasonRepositoryImpl(db)
    @BindValue @JvmField val crops: CropRepository = CropRepositoryImpl(db)
    @BindValue @JvmField val varieties: VarietyRepository = VarietyRepositoryImpl(db)
    private val realHarvests = HarvestRepositoryImpl(db) { clock }
    private val realCycles = ProductionCycleRepositoryImpl(db) { clock }
    private val harvestStarted = CompletableDeferred<Unit>()
    private val completionStarted = CompletableDeferred<Unit>()
    private var pauseHarvest: CompletableDeferred<Unit>? = null
    private var pauseCompletion: CompletableDeferred<Unit>? = null
    private var harvestAttempts = 0

    @BindValue @JvmField val harvests: HarvestRepository = object : HarvestRepository by realHarvests {
        override suspend fun create(input: HarvestInput, confirmations: HarvestConfirmations): HarvestResult<Harvest> {
            harvestAttempts++
            harvestStarted.complete(Unit)
            pauseHarvest?.await()
            return realHarvests.create(input, confirmations)
        }
    }
    @BindValue @JvmField val cycles: ProductionCycleRepository = object : ProductionCycleRepository by realCycles {
        override suspend fun setHarvestCompletedOn(id: UUID, date: LocalDate?, confirmations: HarvestConfirmations):
            HarvestResult<ProductionCycle> {
            completionStarted.complete(Unit)
            pauseCompletion?.await()
            return realCycles.setHarvestCompletedOn(id, date, confirmations)
        }
    }
    @BindValue @JvmField val store: SelectedSeasonStore = object : SelectedSeasonStore by selection {
        override suspend fun selectSeason(id: UUID) {
            started.complete(id)
            pauseSelection?.await()
            selection.selectSeason(id)
        }
    }

    // The outer rule releases only this test's resources after ActivityScenario closes.
    @get:Rule(order = 0)
    val storage: ExternalResource = object : ExternalResource() {
        override fun after() {
            runBlocking { job.cancelAndJoin() }
            db.close()
            file.delete()
            themeFile.delete()
        }
    }
    @get:Rule(order = 1) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 2) val compose = createAndroidComposeRule<MainActivity>()

    private fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        try {
            compose.waitUntil(15000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        } catch (timeout: ComposeTimeoutException) {
            compose.onAllNodes(isRoot()).printToLog("Journey")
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
        androidx.test.espresso.Espresso.closeSoftKeyboard()
    }

    private fun addSeason(name: String) {
        tap("Создать сезон")
        type("Название", name)
        tap("Сохранить")
        find(hasText("Начать работу в этом сезоне") and isEnabled()).performClick()
        see("Выбранный сезон")
        tap("Назад")
    }

    private fun potato() {
        tap("Культуры")
        tap("Добавить культуру")
        tap("Культура: Выберите культуру")
        type("Поиск по названию", "Картофель")
        dialog("Картофель")
        see("Сорт: Без сорта")
    }

    @Test fun seasonWriteBlocksSystemAndPredictiveBackUntilSelectionCompletes() {
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle { pauseSelection = gate }
        tap("Хозяйство")
        tap("Сезоны")
        tap("Создать сезон")
        type("Название", "Лето")
        tap("Сохранить")
        find(hasText("Начать работу в этом сезоне") and isEnabled()).performClick()
        compose.waitUntil(15000) { started.isCompleted }
        try {
            find(hasText("Назад")).assertIsNotEnabled()
            Espresso.pressBack()
            see("Сезон создан")
            find(hasText("Начать работу в этом сезоне")).assertIsNotEnabled()
            compose.runOnIdle {
                val dispatcher = compose.activity.onBackPressedDispatcher
                dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 50f, 0f, BackEventCompat.EDGE_LEFT))
                dispatcher.dispatchOnBackProgressed(BackEventCompat(150f, 50f, 0.8f, BackEventCompat.EDGE_LEFT))
                dispatcher.onBackPressed()
            }
            see("Сезон создан")
            find(hasText("Начать работу в этом сезоне")).assertIsNotEnabled()
            find(hasText("Назад")).assertIsNotEnabled()
        } finally {
            gate.complete(Unit)
        }
        see("Выбранный сезон")
        runBlocking { assertEquals(started.await(), selection.selectedSeasonId.first()) }
        find(hasText("Назад")).assertIsEnabled()
        Espresso.pressBack()
        see("Лето · Активный")
    }

    @Test fun productionJourney() {
        runBlocking {
            assertTrue(seasons.observeSeasons().first().isEmpty())
            assertEquals(null, selection.selectedSeasonId.first())
        }
        see("Сезонов пока нет")
        tap("Хозяйство")
        tap("Справочники")
        type("Поиск по названию", "Картофель")
        tap("Сорта · Картофель")
        see("Гала")
        tap("Назад")
        see("Добавить культуру")
        tap("Назад")
        tap("Хозяйство")
        tap("Сезоны")
        addSeason("Весна")
        potato()
        tap("Сорт: Без сорта")
        type("Поиск по названию", "Гала")
        dialog("Гала")
        type("Площадь", "15,25")
        compose.activityRule.scenario.recreate()
        see("15,25")
        see("Сорт: Гала")
        tap("Сохранить")
        tap("Обзор")
        see("Площадь посадок")
        see("0,1525 га")
        tap("Культуры")
        tap("Гала")
        tap("Управление выращиванием")
        tap("Изменить данные выращивания")
        type("Площадь", "0,01")
        tap("Сохранить")
        see("0,01 га")
        see("Изменить данные выращивания")
        compose.activityRule.scenario.recreate()
        see("Изменить данные выращивания")
        tap("Назад")
        tap("Назад")
        potato()
        type("Площадь", "0")
        tap("Сохранить")
        see("Культуры: 2")
        potato()
        type("Площадь", "1")
        tap("Сохранить")
        see("В этом сезоне уже есть такая культура с тем же выбором сорта. Площади не объединяются.")
        tap("Назад")
        dialog("Выйти")
        tap("Хозяйство")
        tap("Сезоны")
        tap("Действия · Весна")
        tap("Завершить")
        dialog("Завершить")
        see("Завершённый")
        tap("Назад")
        see("Весна · Завершённый")
        tap("Культуры")
        tap("Добавить культуру")
        tap("Культура: Выберите культуру")
        dialog("Добавить культуру")
        type("Название", "Тестовая")
        dialog("Сохранить")
        tap("Сорт: Без сорта")
        dialog("Добавить сорт")
        type("Название", "Тестовый")
        dialog("Сохранить")
        see("Сорт: Тестовый")
        type("Площадь", "2")
        tap("Сохранить")
        dialog("Отмена")
        see("Сорт: Тестовый")
        tap("Сохранить")
        dialog("Подтвердить")
        see("Культуры: 3")
        tap("Хозяйство")
        tap("Сезоны")
        tap("Действия · Весна")
        tap("Архивировать")
        dialog("Архивировать")
        see("Архивный")
        tap("Назад")
        see("Весна · Архивный")
        history("Гала").performClick()
        tap("Управление выращиванием")
        tap("Изменить данные выращивания")
        type("Площадь", "0,03")
        tap("Сохранить")
        dialog("Подтвердить")
        see("0,03 га")
        tap("Назад")
        tap("Назад")
        tap("Хозяйство")
        tap("Сезоны")
        addSeason("Осень")
        see("Осень · Активный")
        runBlocking {
            val rows = seasons.observeSeasons().first()
            assertEquals(2, rows.size)
            assertEquals(rows.single { it.name == "Осень" }.id, selection.selectedSeasonId.first())
        }
        see("Культуры: 0")
        compose.onNodeWithText("Гала").assertDoesNotExist()
    }

    private fun history(text: String): SemanticsNodeInteraction {
        val list = find(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex))
        list.performScrollToNode(hasText(text))
        return find(hasText(text))
    }

    private fun newExpense(amount: String, type: String, note: String, inline: Boolean = false) {
        see("Новый расход")
        type("Сумма, BYN", amount)
        tap(if (type == "Производственный") "На выращивание" else "На продажу")
        if (inline) {
            tap("Добавить категорию")
            type("Название", "Запчасти")
            dialog("Сохранить")
            see("Категория: Запчасти")
        } else {
            tap("Категория: Выберите категорию")
            type("Поиск по названию", "Топливо")
            dialog("Топливо")
        }
        tap("Добавить комментарий")
        type("Комментарий (необязательно)", note)
    }

    private fun fromJournal(amount: String, type: String, note: String) {
        tap("+ Операция")
        find(hasText("Расход") and hasClickAction() and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        tap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        newExpense(amount, type, note)
        tap("Сохранить")
    }

    @Test fun expenseConflictPreservesInputUntilExplicitReload() {
        tap("Хозяйство")
        tap("Сезоны")
        addSeason("Весна")
        potato()
        type("Площадь", "1")
        tap("Сохранить")
        see("Культуры: 1")
        tap("Журнал")
        tap("Расходы")
        see("Расходов пока нет")
        fromJournal("1,23", "Производственный", "Первая запись")
        see("Всего расходов: 1,23 BYN")
        history("Первая запись").performClick()
        type("Комментарий (необязательно)", "Мой черновик")
        val id = runBlocking {
            val current = realExpenses.observeBySeason(selection.selectedSeasonId.first()!!).first().items.single().expense
            val result = realExpenses.update(ExpenseInput(current.id, current.cycleId, current.categoryId,
                current.type, 456, current.date, current.comment))
            assertTrue(result is ExpenseResult.Success)
            current.id
        }
        see("Загрузить актуальную запись")
        find(hasText("Сохранить") and hasClickAction()).assertIsNotEnabled()
        find(hasText("Загрузить актуальную запись") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        see("Заменить черновик?")
        dialog("Отмена")
        see("Мой черновик")
        see("1,23")
        find(hasText("Загрузить актуальную запись") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        dialog("Загрузить актуальную запись")
        see("4,56")
        see("Первая запись")
        type("Комментарий (необязательно)", "После обновления")
        tap("Сохранить")
        see("Всего расходов: 4,56 BYN")
        runBlocking {
            val updated = realExpenses.observeById(id).first()!!
            assertEquals(456L, updated.amountKopecks)
            assertEquals("После обновления", updated.comment)
        }
    }

    @Test fun expenseJourney() {
        tap("Хозяйство")
        tap("Сезоны")
        addSeason("Весна")
        potato()
        type("Площадь", "1")
        tap("Сохранить")
        see("Культуры: 1")
        potato()
        tap("Сорт: Без сорта")
        type("Поиск по названию", "Гала")
        dialog("Гала")
        type("Площадь", "2")
        tap("Сохранить")
        see("Культуры: 2")
        tap("Журнал")
        tap("Расходы")
        see("Расходов пока нет")
        fromJournal("12,34", "Производственный", "Посадка")
        see("Всего расходов: 12,34 BYN")
        fromJournal("5.1", "Реализационный", "Доставка")
        see("Всего расходов: 17,44 BYN")
        tap("Всего расходов: 17,44 BYN")
        see("Производственные: 12,34 BYN")
        see("Реализационные: 5,10 BYN")
        tap("Фильтры")
        dialog("Реализационный")
        dialog("Применить")
        see("Всего расходов: 5,10 BYN")
        see("Производственные: 0,00 BYN")
        tap("Фильтры")
        dialog("Позиция: Все")
        dialog("Картофель · Гала")
        dialog("Категория: Все")
        type("Поиск по названию", "Топливо")
        dialog("Топливо")
        find(hasContentDescription("Снять фильтр позиции")).performClick()
        see("Позиция: Все")
        see("Категория: Топливо")
        find(hasContentDescription("Снять фильтр категории")).performClick()
        see("Категория: Все")
        dialog("Применить")
        see("Всего расходов: 5,10 BYN")
        tap("Фильтры")
        dialog("Сбросить фильтры")
        dialog("Отмена")
        see("Всего расходов: 5,10 BYN")
        see("Производственные: 0,00 BYN")
        tap("Сбросить фильтры")
        see("Всего расходов: 17,44 BYN")
        tap("Культуры")
        tap("Гала")
        see("0,00 BYN")
        tap("Добавить расход")
        see("Позиция: Картофель · Гала")
        newExpense("1", "Производственный", "Ремонт", inline = true)
        compose.activityRule.scenario.recreate()
        see("Ремонт")
        see("Категория: Запчасти")
        tap("Сохранить")
        see("1,00 BYN")
        tap("Управление выращиванием")
        tap("Изменить данные выращивания")
        see("У культуры есть расходы. Можно изменить только площадь.")
        find(hasText("Культура: Картофель")).assertIsNotEnabled()
        find(hasText("Сорт: Гала")).assertIsNotEnabled()
        find(hasText("Сезон: Весна · Активный")).assertIsNotEnabled()
        type("Площадь", "0,03")
        tap("Сохранить")
        see("0,03 га")
        tap("Назад")
        tap("Назад")
        tap("Журнал")
        tap("Расходы")
        see("Всего расходов: 18,44 BYN")
        tap("Хозяйство")
        tap("Категории расходов")
        type("Поиск по названию", "Запчасти")
        find(hasText("Запчасти") and hasClickAction() and !hasSetTextAction()).performClick()
        type("Название", "Ремкомплект")
        dialog("Сохранить")
        compose.waitUntil(15000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        tap("Назад")
        see("Всего расходов: 18,44 BYN")
        history("Ремкомплект · Производственный").performClick()
        tap("Позиция: Картофель · Гала")
        dialog("Картофель · Без сорта")
        type("Сумма, BYN", "2")
        tap("Сохранить")
        find(hasText("Журнал") and isSelected())
        history("Всего расходов: 19,44 BYN")
        tap("Культуры")
        tap("Гала")
        see("Расходов пока нет")
        tap("Назад")
        tap("Без сорта")
        see("19,44 BYN")
        tap("История")
        see("История")
        history("Ремонт").performClick()
        find(hasText("Удалить расход") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        dialog("Отмена")
        see("Редактирование расхода")
        runBlocking { assertEquals(3, expenses.observeBySeason(selection.selectedSeasonId.first()!!).first().items.size) }
        find(hasText("Удалить расход") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        dialog("Удалить")
        see("История")
        history("Всего расходов: 17,44 BYN")
        tap("Назад")
        tap("Назад")
        tap("Хозяйство")
        tap("Сезоны")
        tap("Действия · Весна")
        tap("Завершить")
        dialog("Завершить")
        see("Завершённый")
        tap("Назад")
        tap("Журнал")
        tap("Расходы")
        see("Всего расходов: 17,44 BYN")
        fromJournal("0", "Производственный", "Нулевой")
        dialog("Отмена")
        see("Нулевой")
        tap("Сохранить")
        dialog("Подтвердить")
        see("Всего расходов: 17,44 BYN")
        history("Нулевой")
    }

    @Test fun expenseWriteBlocksBackAndRestoresEntryAfterRotation() {
        tap("Хозяйство")
        tap("Сезоны")
        addSeason("Лето")
        potato()
        type("Площадь", "1")
        tap("Сохранить")
        see("Культуры: 1")
        tap("Без сорта")
        tap("Добавить расход")
        newExpense("3,14", "Производственный", "Проверка")
        compose.activityRule.scenario.onActivity {
            it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        compose.waitUntil(15000) {
            compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }
        see("Проверка")
        see("3,14")
        compose.activityRule.scenario.onActivity {
            it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitUntil(15000) {
            compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        }
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle { pauseExpense = gate }
        tap("Сохранить")
        compose.waitUntil(15000) { expenseStarted.isCompleted }
        try {
            find(hasText("Назад")).assertIsNotEnabled()
            find(hasText("Сохранение…")).assertIsNotEnabled()
            Espresso.pressBack()
            compose.runOnIdle {
                val dispatcher = compose.activity.onBackPressedDispatcher
                dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 50f, 0f, BackEventCompat.EDGE_LEFT))
                dispatcher.dispatchOnBackProgressed(BackEventCompat(150f, 50f, 0.8f, BackEventCompat.EDGE_LEFT))
                dispatcher.onBackPressed()
            }
            see("Новый расход")
            find(hasText("Сумма, BYN")).assertIsNotEnabled()
        } finally {
            gate.complete(Unit)
        }
        see("3,14 BYN")
        see("Управление выращиванием")
    }

    private fun harvestPosition(): UUID {
        val season = UUID.randomUUID()
        val cycle = UUID.randomUUID()
        runBlocking {
            seasons.create(season, "Поле", LocalDate.now(clock), null, null)
            selection.selectSeason(season)
            val crop = crops.observeCrops().first().single { it.name == "Картофель" }
            cycles.create(cycle, season, crop.id, null, 100)
        }
        see("Позиции: 1")
        tap("Культуры")
        return cycle
    }

    private fun snapshot(id: UUID) = runBlocking { harvests.observeCycleSnapshot(id).first()!! }

    @Test fun harvestFromCardSurvivesRotationLocksLinksAndBlocksBackDuringWrites() {
        val id = harvestPosition()
        tap("Без сорта")
        see("0 т")
        tap("Добавить урожай")
        type("Сколько собрали?", "1001")
        tap("т")
        compose.activityRule.scenario.onActivity {
            it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        compose.waitUntil(15000) {
            compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }
        see("1,001")
        compose.activityRule.scenario.onActivity {
            it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitUntil(15000) {
            compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        }
        tap("Назад")
        dialog("Продолжить ввод")
        see("1,001")
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle { pauseHarvest = gate }
        tap("Сохранить")
        try {
            compose.waitUntil(15000) { harvestStarted.isCompleted }
            find(hasText("Сохранение…")).assertIsNotEnabled()
            find(hasText("Сколько собрали?")).assertIsNotEnabled()
            Espresso.pressBack()
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            see("Новый сбор")
            compose.activityRule.scenario.recreate()
            find(hasText("Сохранение…")).assertIsNotEnabled()
            see("1,001")
            assertEquals(1, harvestAttempts)
        } finally {
            gate.complete(Unit)
        }
        see("1,001 т")
        assertEquals(1_001_000L, snapshot(id).harvests.items.single().harvest.weightGrams)
        tap("Управление выращиванием")
        tap("Изменить данные выращивания")
        see("У культуры есть сборы. Можно изменить только площадь.")
        find(hasText("Культура: Картофель")).assertIsNotEnabled()
        type("Площадь", "0,02")
        tap("Сохранить")
        see("0,02 га")
        val finish = CompletableDeferred<Unit>()
        compose.runOnIdle { pauseCompletion = finish }
        tap("Завершить сбор")
        dialog("Завершить")
        try {
            compose.waitUntil(15000) { completionStarted.isCompleted }
            find(hasText("Назад")).assertIsNotEnabled()
            Espresso.pressBack()
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            see("1,001 т")
            assertEquals(null, snapshot(id).harvestCompletedOn)
        } finally {
            finish.complete(Unit)
        }
        tap("Исправить дату завершения")
        dialog("Сохранить")
        tap("Возобновить сбор")
        dialog("Возобновить")
        see("Сбор открыт")
        find(hasText("Завершить сбор") and isEnabled())
        assertEquals(null, snapshot(id).harvestCompletedOn)
    }

    @Test fun mixedJournalCreatesEditsAndDeletesLastHarvestAfterConfirmation() {
        val id = harvestPosition()
        tap("Журнал")
        tap("Расходы")
        fromJournal("5,01", "Производственный", "Семена")
        see("Всего расходов: 5,01 BYN")
        tap("Все")
        tap("+ Операция")
        find(hasText("Урожай") and hasClickAction() and !isSelectable()).performClick()
        tap("Позиция: Выберите позицию")
        dialog("Картофель · Без сорта")
        type("Сколько собрали?", "3")
        see("0,003 т")
        find(hasText("Добавить комментарий") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        type("Комментарий (необязательно)", "Выкопали")
        tap("Сохранить")
        see("Всего урожая: 0,003 т")
        see("Всего расходов: 5,01 BYN")
        history("Семена")
        history("Выкопали").performClick()
        see("Выкопали")
        type("Сколько собрали?", "0,004")
        tap("Сохранить")
        history("Всего урожая: 0,004 т")
        find(hasText("Урожай") and isSelectable()).performClick()
        find(hasText("Урожай") and isSelected())
        find(hasText("+ Операция") and hasClickAction()).assertIsEnabled()
        compose.onNodeWithText("Всего расходов: 5,01 BYN").assertDoesNotExist()
        runBlocking { assertTrue(cycles.setHarvestCompletedOn(id, LocalDate.now(clock)) is HarvestResult.Success) }
        history("Выкопали").performClick()
        find(hasText("Удалить сбор") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        dialog("Удалить")
        see("Подтвердить нулевой урожай?")
        dialog("Отмена")
        assertEquals(4000L, snapshot(id).harvests.items.single().harvest.weightGrams)
        find(hasText("Удалить сбор") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        dialog("Удалить")
        dialog("Подтвердить")
        see("Всего урожая: 0 т")
        assertEquals(LocalDate.now(clock), snapshot(id).harvestCompletedOn)
        assertTrue(snapshot(id).harvests.items.isEmpty())
    }

    @Test fun emptyCompletionAndLateHarvestRequireExplicitConsent() {
        val id = harvestPosition()
        tap("Без сорта")
        tap("Управление выращиванием")
        tap("Завершить сбор")
        dialog("Завершить")
        see("Подтвердить нулевой урожай?")
        dialog("Подтвердить")
        see("Возобновить сбор")
        val yesterday = LocalDate.now(clock).minusDays(1)
        runBlocking {
            val result = cycles.setHarvestCompletedOn(id, yesterday) as HarvestResult.ZeroHarvestRequired
            assertTrue(cycles.setHarvestCompletedOn(id, yesterday,
                HarvestConfirmations(zero = result.required)) is HarvestResult.Success)
        }
        tap("Назад")
        tap("Добавить урожай")
        type("Сколько собрали?", "2")
        tap("Сохранить")
        dialog("Отмена")
        assertEquals(yesterday, snapshot(id).harvestCompletedOn)
        assertTrue(snapshot(id).harvests.items.isEmpty())
        tap("Сохранить")
        dialog("Возобновить и сохранить")
        see("0,002 т")
        val saved = snapshot(id)
        assertEquals(null, saved.harvestCompletedOn)
        assertEquals(2000L, saved.harvests.items.single().harvest.weightGrams)
    }
}
