package com.example.agroledger.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.agroledger.domain.validation.AreaUnit
import com.example.agroledger.domain.validation.MassUnit
import com.example.agroledger.feature.productioncycle.Retry
import com.example.agroledger.ui.formatting.formatArea
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.AgroLedgerTheme
import com.example.agroledger.ui.theme.LocalSemanticColors
import com.example.agroledger.ui.theme.ThemeMode
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FieldThemeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun systemAndForcedThemesRenderFieldColors() {
        val systemDark = mutableStateOf(false)
        val mode = mutableStateOf<ThemeMode?>(null)
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.DarkMode(systemDark.value)) {
                val selected = mode.value
                if (selected == null) AgroLedgerTheme { Swatches() }
                else AgroLedgerTheme(selected) { Swatches() }
            }
        }

        fun checkPalette(dark: Boolean) {
            fun checkPixel(tag: String, expected: Color) {
                val pixels = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
                assertEquals(tag, expected.toArgb(), pixels[pixels.width / 2, pixels.height / 2].toArgb())
            }
            checkPixel("surface", if (dark) Color(0xFF101512) else Color(0xFFF6F5EF))
            checkPixel("card", if (dark) Color(0xFF1A211D) else Color.White)
            checkPixel("primary", if (dark) Color(0xFF8FD0A0) else Color(0xFF2C6A42))
            checkPixel("warning", if (dark) Color(0xFFF0C36A) else Color(0xFF805000))
        }

        checkPalette(false)
        compose.runOnIdle { systemDark.value = true }
        checkPalette(true)
        compose.runOnIdle { mode.value = ThemeMode.Light }
        checkPalette(false)
        compose.runOnIdle { mode.value = ThemeMode.System }
        checkPalette(true)
        compose.runOnIdle { systemDark.value = false }
        checkPalette(false)
        compose.runOnIdle { mode.value = ThemeMode.Dark }
        checkPalette(true)
    }

    @Composable
    private fun Swatches() {
        Column(Modifier.width(180.dp)) {
            Surface(Modifier.size(48.dp).testTag("surface")) {}
            AgroCard(Modifier.testTag("card")) { Box(Modifier.height(24.dp)) }
            Surface(Modifier.size(48.dp).testTag("primary"), color = MaterialTheme.colorScheme.primary) {}
            Surface(Modifier.size(48.dp).testTag("warning"), color = LocalSemanticColors.current.warning) {}
        }
    }

    @Test
    fun metricsFit360AtNormalScale() = checkMetrics(1f)

    @Test
    fun metricsFit360AtLargeScale() = checkMetrics(1.5f)

    @Test
    fun metricsFit360AtDoubleScale() = checkMetrics(2f)

    @Test
    fun narrowMetricExposesFullValueAndScrollAction() {
        val value = formatMass(Long.MIN_VALUE)
        val number = value.substringBeforeLast(' ')
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(2f)) {
                AgroLedgerTheme {
                    Metric("Масса", value, Modifier.width(96.dp))
                }
            }
        }

        val viewport = compose.onNodeWithContentDescription(value).assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(value)))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
        val range = viewport.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
        val start = range.value()
        val end = range.maxValue()
        assertTrue(end > start)
        compose.onNodeWithText(number).assertDoesNotExist()
        compose.onNodeWithText("т").assertDoesNotExist()

        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(number, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals(2f, layout.layoutInput.density.fontScale, 0.001f)
        assertEquals(1, layout.lineCount)
        assertEquals(number.length, layout.getLineEnd(0))
        assertFalse(layout.isLineEllipsized(0))

        viewport.performSemanticsAction(SemanticsActions.ScrollBy) { assertTrue(it(end, 0f)) }
        compose.runOnIdle {
            assertTrue(range.value() > start)
            assertEquals(end, range.value(), 1f)
        }
        viewport.assertIsDisplayed()
        compose.onNodeWithText("т", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun checkMetrics(scale: Float) {
        val values = listOf(
            formatMass(Long.MIN_VALUE),
            formatArea(BigInteger.TEN.pow(25) + BigInteger.ONE),
            "92\u00A0233\u00A0720\u00A0368\u00A0547\u00A0758,07 BYN",
        )
        val current = mutableStateOf(values.first())
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(scale)) {
                AgroLedgerTheme(ThemeMode.Light) {
                    AgroCard(Modifier.width(360.dp).testTag("metric")) {
                        Metric("Значение", current.value)
                        StatusText("Сбор открыт", StatusTone.Neutral)
                    }
                }
            }
        }
        for (value in values) {
            compose.runOnIdle { current.value = value }
            compose.onNodeWithTag("metric").assertWidthIsEqualTo(360.dp).assertIsDisplayed()
            compose.onNode(hasContentDescription(value) or hasText(value)).assertIsDisplayed()
            compose.onNodeWithText("Сбор открыт").assertIsDisplayed()
            val layouts = checkTextLayouts(scale)
            val actual = layouts.map { it.layoutInput.text.text }
                .filterNot { it == "Значение" || it == "Сбор открыт" }
            assertEquals(value.filterNot(Char::isWhitespace), actual.joinToString("").filterNot(Char::isWhitespace))
        }
    }

    // Inspect the individual rendered blocks, separately from the full accessible value.
    private fun checkTextLayouts(scale: Float): List<TextLayoutResult> {
        val nodes = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        assertTrue(nodes.isNotEmpty())
        return compose.runOnIdle {
            nodes.map { node ->
                val results = mutableListOf<TextLayoutResult>()
                val action = node.config[SemanticsActions.GetTextLayoutResult].action
                assertTrue(action?.invoke(results) == true)
                val result = results.single()
                val text = result.layoutInput.text.text
                assertEquals(scale, result.layoutInput.density.fontScale, 0.001f)
                // GetTextLayoutResult re-lays simple Text at the parent's max width.
                // Compare actual line extents, not that paragraph width, with the visible node.
                val bounds = node.boundsInRoot
                val details = "$text, visible=$bounds, measured=${result.size}"
                assertTrue(details, bounds.width + 1 >= result.size.width)
                assertTrue(details, bounds.height + 1 >= result.size.height)
                assertFalse(details, result.didOverflowHeight)
                assertEquals(details, text.length, result.getLineEnd(result.lineCount - 1))
                for (line in 0 until result.lineCount) {
                    assertFalse(details, result.isLineEllipsized(line))
                    assertTrue(details, result.getLineLeft(line) >= -1f)
                    assertTrue(details, result.getLineRight(line) <= bounds.width + 1)
                    assertTrue(details, result.getLineBottom(line) <= bounds.height + 1)
                }
                result
            }
        }
    }

    @Test
    fun zeroMissingLoadingAndFieldFeedbackRemainDistinct() {
        compose.setContent {
            AgroLedgerTheme(ThemeMode.Dark) {
                AgroCard(Modifier.width(360.dp)) {
                    Metric("Площадь", formatArea(0))
                    Metric("Урожай", null)
                    LoadingState("Загрузка данных")
                    StatusText("Сбор завершён без урожая", StatusTone.Warning)
                    EquivalentHint("0,001", MassUnit.KILOGRAM)
                    EquivalentHint("0,15", AreaUnit.HECTARE)
                    EquivalentHint("1,", MassUnit.KILOGRAM)
                    FieldMessage("Исправьте массу", isError = true)
                }
            }
        }
        for (label in listOf(
            "0 га", "— Нет данных", "Загрузка данных", "Сбор завершён без урожая",
            "Эквивалент: 0,000001 т", "Эквивалент: 15 сот.",
        )) compose.onNodeWithText(label).assertIsDisplayed()
        compose.onAllNodes(hasText("Эквивалент", substring = true)).assertCountEquals(2)
        compose.onNodeWithText("Исправьте массу")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Исправьте массу"))
            .assertIsDisplayed()
    }

    @Test
    fun emptyAndExistingRetryActionsAreAccessibleAtDoubleScale() {
        var creates = 0
        var retries = 0
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(2f)) {
                AgroLedgerTheme(ThemeMode.Dark) {
                    AgroCard(Modifier.width(360.dp)) {
                        EmptyState("Нет культур", "Добавьте первую культуру", "Добавить культуру", { creates++ })
                        Retry({ retries++ })
                    }
                }
            }
        }
        compose.onNodeWithText("Нет культур").assertIsDisplayed()
        compose.onNodeWithText("Добавьте первую культуру").assertIsDisplayed()
        compose.onNodeWithText("Не удалось загрузить данные").assertIsDisplayed()
        checkTextLayouts(2f)
        for (label in listOf("Добавить культуру", "Повторить")) {
            compose.onNodeWithText(label).assertIsDisplayed().assertHasClickAction()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        }
        compose.runOnIdle {
            assertEquals(1, creates)
            assertEquals(1, retries)
        }
    }
}
