package com.neatcode.tabgreater.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.data.repo.SparklineRepository
import com.neatcode.tabgreater.core.live.LiveDiagnostics
import com.neatcode.tabgreater.core.live.LiveSettingsValues
import com.neatcode.tabgreater.core.live.TickerMode
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.ui.theme.TabGreaterTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.net.SocketTimeoutException

class WidgetStatusUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun timeoutFitsAndDisappearsAfterRecoveryWhileSettingsStaysOpen() {
        val diagnostics = LiveDiagnostics(InstrumentationRegistry.getInstrumentation().targetContext)
        val keys = setOf(MarketKey("binance:BTC/EUR"))
        var offline = true
        val charts = object : SparklineRepository {
            override fun observeSparkline(key: MarketKey, period: SparkPeriod) = error("No stream needed")
            override suspend fun refresh(keys: Collection<MarketKey>, period: SparkPeriod) {
                if (offline) throw SocketTimeoutException("timeout")
            }
            override suspend fun cached(key: MarketKey, period: SparkPeriod) =
                Sparkline.EMPTY.copy(points = floatArrayOf(3f, 4f), updatedAt = 42L)
        }
        compose.setContent {
            val state by diagnostics.state.collectAsState()
            val density = Density(LocalDensity.current.density, fontScale = 1.5f)
            CompositionLocalProvider(LocalDensity provides density) {
                TabGreaterTheme {
                    Box(Modifier.width(320.dp)) {
                        WidgetStatusRow(
                            LiveSettingsValues(),
                            state.copy(
                                serviceRunning = true,
                                mode = TickerMode.TICK,
                                widgetCount = 3,
                                lastWidgetRefreshAt = 1_700_000_000_000L,
                            ),
                        )
                    }
                }
            }
        }
        runBlocking { diagnostics.refreshWidgetCharts(keys, charts) }
        val warning = compose.onNodeWithText("Chart update timed out", substring = true)
        val layouts = mutableListOf<TextLayoutResult>()
        warning.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertFalse(layout.hasVisualOverflow)
        assertTrue(warning.fetchSemanticsNode().boundsInRoot.height + 1f >= layout.multiParagraph.height)
        compose.onNodeWithText("SocketTimeoutException", substring = true).assertDoesNotExist()
        offline = false
        runBlocking { diagnostics.refreshWidgetCharts(keys, charts) }
        warning.assertDoesNotExist()
        compose.onNodeWithText("Every 5 min · 3 widgets", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Last update", substring = true).assertIsDisplayed()
    }
}
