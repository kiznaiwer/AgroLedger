package com.example.agroledger.feature.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.example.agroledger.ui.theme.AgroLedgerTheme
import com.example.agroledger.ui.theme.ThemeMode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RootBarTest {
    @get:Rule val compose = createComposeRule()

    @Test fun allTabsStayReadableAndSelectableAt360dpInBothThemes() {
        val scale = mutableStateOf(1f)
        val theme = mutableStateOf(ThemeMode.Light)
        val selected = mutableStateOf(Section.Overview)
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(scale.value)) {
                AgroLedgerTheme(theme.value) {
                    Box(Modifier.width(360.dp).testTag("viewport")) {
                        RootBar(selected.value) { selected.value = it }
                    }
                }
            }
        }
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) for (factor in listOf(1f, 1.5f, 2f)) {
            compose.runOnIdle {
                scale.value = factor
                theme.value = mode
            }
            compose.onNodeWithTag("viewport").assertWidthIsEqualTo(360.dp)
            compose.onAllNodes(tab).assertCountEquals(4)
            for (name in listOf("Обзор", "Культуры", "Журнал", "Аналитика")) {
                compose.onNode(tab and hasText(name)).assertIsDisplayed()
                    .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
                val target = compose.onNode(tab and hasText(name)).fetchSemanticsNode()
                val min = with(target.layoutInfo.density) { 48.dp.roundToPx() }
                val bounds = target.touchBoundsInRoot
                android.util.Log.i("UXI07", "tab=$name selected=true theme=$mode scale=$factor min=$min bounds=$bounds")
                assertTrue(bounds.width >= min && bounds.height >= min)
                compose.onAllNodes(tab and isSelected()).assertCountEquals(1)
                val layouts = mutableListOf<TextLayoutResult>()
                val node = compose.onNodeWithText(name, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                    .fetchSemanticsNode()
                val layout = layouts.single()
                assertEquals(factor, layout.layoutInput.density.fontScale, 0.001f)
                assertFalse("$name $factor $mode $layout", layout.hasVisualOverflow)
                assertEquals(name.length, layout.getLineEnd(layout.lineCount - 1))
                for (line in 0 until layout.lineCount) {
                    assertFalse(layout.isLineEllipsized(line))
                    assertTrue(layout.getLineRight(line) - layout.getLineLeft(line) <= node.boundsInRoot.width + 1)
                }
                assertTrue(layout.size.height <= node.boundsInRoot.height + 1)
            }
        }
    }
}
