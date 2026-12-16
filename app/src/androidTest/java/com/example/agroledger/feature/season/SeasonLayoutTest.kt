package com.example.agroledger.feature.season

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.espresso.Espresso
import androidx.test.espresso.action.ViewActions
import androidx.test.espresso.matcher.RootMatchers
import androidx.test.espresso.matcher.ViewMatchers
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.R
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.repository.SeasonRepositoryImpl
import com.example.agroledger.domain.repository.SelectedSeasonStore
import com.example.agroledger.feature.crop.DirectoryList
import com.example.agroledger.feature.crop.DirectoryNameDialog
import com.example.agroledger.feature.settings.SettingsScreen
import com.example.agroledger.feature.settings.ThemeStore
import com.example.agroledger.feature.settings.ThemeViewModel
import com.example.agroledger.ui.theme.ThemeMode
import java.io.IOException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.model.SeasonStatus
import com.example.agroledger.ui.theme.AgroLedgerTheme
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class SeasonLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun groupedSeasonsAt360BothThemesScale100150200() {
        val name = "Опытное поле за дальней теплицей, весна и осень"
        val rows = List(16) {
            Season(UUID.randomUUID(), "$name $it", LocalDate.of(2028, 2, 29), null,
                SeasonStatus.ACTIVE, null, Instant.EPOCH, Instant.EPOCH)
        }
        val state = SeasonUiState(list = SeasonListState.Content(rows), selectionLoad = SelectionLoad.ERROR)
        val config = mutableStateOf(false to 1f)
        compose.setContent {
            val (dark, scale) = config.value
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(scale)) {
                AgroLedgerTheme(darkTheme = dark) {
                    Box(Modifier.width(360.dp).testTag("viewport")) { SeasonScreen(state, {}) }
                }
            }
        }
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        for (dark in listOf(false, true)) for (scale in listOf(1f, 1.5f, 2f)) {
            compose.runOnIdle { config.value = dark to scale }
            list.performScrollToIndex(0)
            compose.onNodeWithTag("viewport").assertWidthIsEqualTo(360.dp)
            compose.onNodeWithText("Создать сезон").assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            val error = "Не удалось загрузить выбранный сезон"
            compose.onNodeWithText(error).assertIsDisplayed()
            layout(error, scale)
            list.performScrollToNode(hasText(rows.last().name))
            compose.onNodeWithText(rows.last().name).assertIsDisplayed()
            layout(rows.last().name, scale)
            layout("Активный", scale)
            val action = "Действия · ${rows.last().name}"
            list.performScrollToNode(hasText(action))
            compose.onNodeWithText(action).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            layout(action, scale)
        }
    }

    @Test fun compactViewportForcesScrollableSaveAtDoubleScale() {
        val actions = mutableListOf<SeasonAction>()
        val draft = SeasonFormState(UUID.randomUUID(), SeasonFormMode.CREATE,
            LocalDate.of(2028, 2, 29), "Весна", description = "Поле")
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(2f)) {
                AgroLedgerTheme {
                    Box(Modifier.width(360.dp).height(210.dp)) {
                        SeasonFormDialog(draft, false, null, { actions.add(it) })
                    }
                }
            }
        }
        val save = compose.onNodeWithText("Сохранить")
        save.assertIsNotDisplayed()
        save.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(listOf(SeasonAction.SaveForm), actions) }
    }

    private fun at360(content: @Composable () -> Unit, check: () -> Unit) {
        val config = mutableStateOf(false to 1f)
        compose.setContent {
            val (dark, scale) = config.value
            val density = Density(LocalWindowInfo.current.containerSize.width / 360f, scale)
            CompositionLocalProvider(LocalDensity provides density) {
                AgroLedgerTheme(darkTheme = dark) {
                    Box(Modifier.width(360.dp).testTag("width")) {
                        key(dark, scale) { content() }
                    }
                }
            }
        }
        for (dark in listOf(false, true)) for (scale in listOf(1f, 1.5f, 2f)) {
            compose.runOnIdle { config.value = dark to scale }
            val viewport = compose.onNodeWithTag("width").assertWidthIsEqualTo(360.dp)
            assertEquals(scale, viewport.fetchSemanticsNode().layoutInfo.density.fontScale, 0.001f)
            check()
        }
    }

    private fun target(label: String, scroll: Boolean = false): SemanticsNodeInteraction {
        val node = compose.onNode(hasText(label) and hasClickAction())
        if (scroll) node.performScrollTo()
        val semantics = node.assertIsDisplayed().fetchSemanticsNode()
        val bounds = semantics.touchBoundsInRoot
        val minimum = with(semantics.layoutInfo.density) { 48.dp.roundToPx() }
        assertTrue("$label $bounds minimum=$minimum", bounds.width >= minimum && bounds.height >= minimum)
        return node
    }

    @Test fun directoryActionsAt360BothThemesScale100150200() {
        val row = listOf(UUID.randomUUID() to "Лук")
        val crop = mutableStateOf(true)
        at360({
            DirectoryList("Справочники", if (crop.value) R.string.add_crop else R.string.add_variety,
                row, {}, { crop.value = false }, { _, _ -> }, if (crop.value) ({ _ -> }) else null)
        }) {
            target("Назад")
            target("Поиск по названию").performTextReplacement("Лук")
            Espresso.closeSoftKeyboard()
            target("Очистить поиск", true).performClick()
            target("Сорта · Лук", true)
            target("Переименовать", true)
            target("Добавить культуру", true).performClick()
            target("Добавить сорт", true)
            target("Переименовать", true)
            compose.runOnIdle { crop.value = true }
        }
    }

    @Test fun directoryNameAndDiscardTargetsAt360BothThemesScale100150200() {
        val discard = mutableStateOf(false)
        val token = Any()
        at360({
            DirectoryNameDialog(token, "Лук", R.string.add_crop, false, discard.value, null,
                { true }, {}, {}, { discard.value = true }, { discard.value = false })
        }) {
            // The focused editor belongs to a dialog window, not the Activity decor.
            compose.waitUntil(15000) {
                compose.onAllNodes(hasSetTextAction() and isFocused()).fetchSemanticsNodes().size == 1
            }
            Espresso.onView(ViewMatchers.isRoot()).inRoot(RootMatchers.isDialog())
                .perform(ViewActions.closeSoftKeyboard())
            target("Название", true)
            target("Сохранить")
            target("Отмена").performClick()
            target("Выйти")
            target("Продолжить ввод").performClick()
        }
    }

    @Test fun settingsAndRetryTargetsAt360BothThemesScale100150200() {
        val vm = compose.runOnUiThread {
            ThemeViewModel(object : ThemeStore {
                override val mode = flowOf(ThemeMode.System)
                override suspend fun save(mode: ThemeMode) { throw IOException() }
            })
        }
        try {
            compose.runOnUiThread { vm.choose(ThemeMode.Dark) }
            at360({ SettingsScreen(vm, {}, { true }) }) {
                for (label in listOf("Назад", "Системная", "Светлая", "Тёмная", "Повторить")) {
                    target(label, true)
                }
            }
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun seasonPickerAndRetryTargetsAt360BothThemesScale100150200() {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            AgroLedgerDatabase::class.java).build()
        val seasons = SeasonRepositoryImpl(db)
        val id = UUID.randomUUID()
        val old = UUID.randomUUID()
        val date = LocalDate.of(2028, 2, 29)
        runBlocking {
            seasons.create(id, "Весна", date, null, null)
            seasons.create(old, "Зима", date, null, null)
            seasons.complete(old)
            seasons.archive(old)
        }
        val vm = compose.runOnUiThread {
            SeasonViewModel(seasons, object : SelectedSeasonStore {
                override val selectedSeasonId = flowOf<UUID?>(null)
                override suspend fun selectSeason(id: UUID) { throw IOException() }
            }, SavedStateHandle())
        }
        try {
            compose.waitUntil(15000) { vm.uiState.value.rows.size == 2 }
            compose.runOnUiThread { vm.onAction(SeasonAction.SelectSeason(id)) }
            at360({ SeasonPicker(vm, { true }, {}, {}, {}) }) {
                target("Управление сезонами")
                target("Отмена")
                target("Повторить выбор", true)
                target("Весна", true)
                target("Архивные сезоны (1) ▾", true).performClick()
                target("Зима", true)
            }
        } finally {
            vm.viewModelScope.cancel()
            db.close()
        }
    }

    private fun layout(text: String, scale: Float) {
        val results = mutableListOf<TextLayoutResult>()
        val node = compose.onAllNodes(hasText(text), useUnmergedTree = true)[0]
        val size = node.fetchSemanticsNode().size
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertEquals(scale, layout.layoutInput.density.fontScale, 0.001f)
        // As in FieldThemeTest, GetTextLayoutResult can lay out a simple Text at
        // parent width. Check every rendered line against the actual text node.
        val detail = "$text scale=$scale node=$size measured=${layout.size} paragraph=${layout.multiParagraph.width}"
        if (layout.hasVisualOverflow) android.util.Log.i("UXI03", detail)
        assertEquals(text, layout.layoutInput.text.text)
        assertEquals(detail, text.length, layout.getLineEnd(layout.lineCount - 1))
        assertFalse(detail, layout.didOverflowHeight)
        assertTrue(detail, layout.size.height <= size.height + 1)
        assertTrue(detail, layout.size.width <= size.width + 1)
        for (line in 0 until layout.lineCount) {
            assertFalse(detail, layout.isLineEllipsized(line))
            assertTrue(detail, layout.getLineLeft(line) >= -1f)
            assertTrue(detail, layout.getLineRight(line) <= size.width + 1)
            assertTrue(detail, layout.getLineBottom(line) <= size.height + 1)
        }
    }
}
