package com.example.agroledger.feature.productioncycle

import androidx.activity.BackEventCompat
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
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
@UninstallModules(SeasonDataModule::class)
@RunWith(AndroidJUnit4::class)
class ProductionJourneyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AgroLedgerDatabase::class.java)
        .addCallback(catalogCallback)
        .build()
    private val file = File(context.cacheDir, "journey-${UUID.randomUUID()}.preferences_pb")
    private val job = SupervisorJob()
    private val selection = DataStoreSelectedSeasonStore(
        PreferenceDataStoreFactory.create(
            scope = CoroutineScope(job + Dispatchers.IO),
            produceFile = { file },
        ),
    )
    private var pauseSelection: CompletableDeferred<Unit>? = null
    private val started = CompletableDeferred<UUID>()

    @BindValue @JvmField val seasons: SeasonRepository = SeasonRepositoryImpl(db)
    @BindValue @JvmField val crops: CropRepository = CropRepositoryImpl(db)
    @BindValue @JvmField val varieties: VarietyRepository = VarietyRepositoryImpl(db)
    @BindValue @JvmField val cycles: ProductionCycleRepository = ProductionCycleRepositoryImpl(db)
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
        dialog("Сохранить")
        tap("Выбрать сезон")
        see("Выбранный сезон")
        tap("Назад")
    }

    private fun potato() {
        tap("Создать позицию")
        tap("Культура: Выберите культуру")
        type("Поиск по названию", "Картофель")
        dialog("Картофель")
        see("Сорт: Без сорта")
    }

    @Test fun seasonWriteBlocksSystemAndPredictiveBackUntilSelectionCompletes() {
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle { pauseSelection = gate }
        tap("Сезоны")
        tap("Создать сезон")
        type("Название", "Лето")
        dialog("Сохранить")
        tap("Выбрать сезон")
        compose.waitUntil(15000) { started.isCompleted }
        try {
            find(hasText("Назад")).assertIsNotEnabled()
            Espresso.pressBack()
            see("Создать сезон")
            compose.runOnIdle {
                val dispatcher = compose.activity.onBackPressedDispatcher
                dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 50f, 0f, BackEventCompat.EDGE_LEFT))
                dispatcher.dispatchOnBackProgressed(BackEventCompat(150f, 50f, 0.8f, BackEventCompat.EDGE_LEFT))
                dispatcher.onBackPressed()
            }
            see("Создать сезон")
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
        tap("Справочники")
        type("Поиск по названию", "Картофель")
        tap("Сорта · Картофель")
        see("Гала")
        tap("Назад")
        see("Добавить культуру")
        tap("Назад")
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
        see("Суммарная площадь позиций: 1525 м²")
        tap("Гала")
        tap("Редактировать")
        type("Площадь", "1")
        tap("Сохранить")
        see("100 м²")
        see("Редактировать")
        compose.activityRule.scenario.recreate()
        see("Редактировать")
        tap("Назад")
        potato()
        type("Площадь", "0")
        tap("Сохранить")
        see("Позиции: 2")
        potato()
        type("Площадь", "1")
        tap("Сохранить")
        see("В этом сезоне уже есть позиция с такой культурой и сортом")
        tap("Назад")
        dialog("Выйти")
        tap("Сезоны")
        tap("Завершить")
        dialog("Завершить")
        see("Завершённый")
        tap("Назад")
        see("Весна · Завершённый")
        tap("Создать позицию")
        tap("Добавить культуру")
        type("Название", "Тестовая")
        dialog("Сохранить")
        tap("Добавить сорт")
        type("Название", "Тестовый")
        dialog("Сохранить")
        see("Сорт: Тестовый")
        type("Площадь", "2")
        tap("Сохранить")
        dialog("Отмена")
        see("Сорт: Тестовый")
        tap("Сохранить")
        dialog("Подтвердить")
        see("Позиции: 3")
        tap("Сезоны")
        tap("Архивировать")
        dialog("Архивировать")
        see("Архивный")
        tap("Назад")
        see("Весна · Архивный")
        tap("Гала")
        tap("Редактировать")
        type("Площадь", "3")
        tap("Сохранить")
        dialog("Подтвердить")
        see("300 м²")
        tap("Назад")
        tap("Сезоны")
        addSeason("Осень")
        see("Осень · Активный")
        runBlocking {
            val rows = seasons.observeSeasons().first()
            assertEquals(2, rows.size)
            assertEquals(rows.single { it.name == "Осень" }.id, selection.selectedSeasonId.first())
        }
        see("Позиции: 0")
        compose.onNodeWithText("Гала").assertDoesNotExist()
    }
}
