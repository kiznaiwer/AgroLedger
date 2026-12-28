package com.example.agroledger.feature.sale

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.catalogCallback
import com.example.agroledger.data.mapper.toEntity
import com.example.agroledger.data.repository.*
import com.example.agroledger.domain.repository.HarvestInput
import com.example.agroledger.feature.operation.FormLayer
import com.example.agroledger.ui.theme.AgroLedgerTheme
import java.time.*
import java.util.UUID
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class SaleLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
        AgroLedgerDatabase::class.java).addCallback(catalogCallback).build()
    private val clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC)
    private val seasons = SeasonRepositoryImpl(db)
    private val cycles = ProductionCycleRepositoryImpl(db) { clock }
    private val vm = SaleFormViewModel(SaleRepositoryImpl(db) { clock }, seasons, cycles, { clock }, SavedStateHandle())
    private val season = UUID.randomUUID()
    private val cycle = UUID.randomUUID()

    @After fun close() {
        vm.viewModelScope.cancel()
        db.close()
    }

    private fun touch(label: String, prefix: Boolean = false) {
        val matcher = hasText(label, substring = prefix) and hasClickAction() and !hasSetTextAction()
        val node = compose.onNode(matcher)
        if (compose.onAllNodes(matcher and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty()) {
            node.performScrollTo()
        }
        val actual = node.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
        val min = with(actual.layoutInfo.density) { 48.dp.roundToPx() }
        val bounds = actual.touchBoundsInRoot
        assertTrue("$label $bounds min=$min", bounds.width >= min && bounds.height >= min)
    }

    @Test fun narrowSaleKeepsLargeTextAndQuoteConfirmationReachable() {
        fun harvest(grams: Long) = runBlocking {
            val now = clock.instant()
            db.harvestDao().insert(HarvestInput(UUID.randomUUID(), cycle, grams, LocalDate.now(clock)).toEntity(now, now))
        }
        runBlocking {
            seasons.create(season, "Длинное название сезона северного участка", LocalDate.now(clock), null, null)
            cycles.create(cycle, season, CropRepositoryImpl(db).observeCrops().first().first().id, null, 10)
        }
        harvest(1000)
        val width = mutableIntStateOf(360)
        compose.setContent {
            val w = width.intValue
            val window = LocalWindowInfo.current.containerSize
            val density = Density(minOf(window.width / w.toFloat(), window.height / 760f), 2f)
            CompositionLocalProvider(LocalDensity provides density) {
                AgroLedgerTheme(darkTheme = w == 320) {
                    Box(Modifier.width(w.dp).height(760.dp).testTag("viewport")) {
                        SaleScreen(vm, SaleMode.CYCLE, cycle, season, remember { FormLayer() }, { true }, vm::leave) {}
                    }
                }
            }
        }
        compose.waitUntil(15000) { vm.state.value.load == SaleLoad.READY }
        compose.runOnIdle {
            vm.mass(vm.state.value.massSession, "1")
            vm.price(vm.state.value.session, "0,01")
        }
        for (w in listOf(360, 320)) {
            compose.runOnIdle { width.intValue = w }
            val viewport = compose.onNodeWithTag("viewport").assertWidthIsEqualTo(w.dp)
            assertEquals(2f, viewport.fetchSemanticsNode().layoutInfo.density.fontScale, 0.001f)
            touch("Назад")
            touch("Сезон продажи:", true)
            touch("Позиция:", true)
            touch("Продать весь остаток")
            touch("кг")
            touch("т")
            touch("Дата продажи:", true)
            touch("Добавить комментарий")
            touch("Сохранить")
        }
        compose.runOnIdle { vm.all(vm.state.value.massSession, true) }
        harvest(1)
        compose.waitUntil(15000) { vm.state.value.comparison?.current?.weightGrams == 1001L }
        touch("Подтвердить новую массу и сохранить")
        compose.onNodeWithText("Сохранить").assertDoesNotExist()
    }
}
