package com.example.agroledger.feature.productioncycle

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.agroledger.MainActivity
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProductionJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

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

    // Uses the real Hilt graph only on a fresh emulator installation.
    @Test fun productionJourney() {
        assumeTrue(Build.MODEL.contains("sdk_gphone") || Build.HARDWARE.contains("ranchu"))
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
        see("Позиции: 0")
        compose.onNodeWithText("Гала").assertDoesNotExist()
    }
}
