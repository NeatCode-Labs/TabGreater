package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.core.model.IndexCaps
import com.neatcode.tabgreater.core.model.IndexSample
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.feature.chart.IndicatorCatalogue
import com.neatcode.tabgreater.ui.theme.TabGreaterTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class IndexToolsUiTest {
    @get:Rule val compose = createComposeRule()

    private val index = MarketIndex.TOTAL3
    private val series = analysisSeries(index, List(241) { day ->
        IndexSample((20_560L + day) * MarketIndex.DAY_MS, IndexCaps(1.7e12 + day * 1e9, 8e11, 2e11, 1.6e11, 1.55e12))
    })

    @Test fun allThreeIntervalsRemainVisibleAtDoubleTextSize() {
        var period by mutableStateOf(Timeframe.D1)
        compose.setContent {
            TabGreaterTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    TimeframeStrip(period, true, rememberLazyListState(), { period = it },
                        Modifier.width(156.dp).height(48.dp), series.keys.toList())
                }
            }
        }
        listOf("1D", "1W", "1M").forEach { label ->
            compose.onNodeWithText(label).assertIsDisplayed().assertWidthIsAtLeast(48.dp).performClick().assertIsSelected()
        }
        compose.onNodeWithText("1H").assertDoesNotExist()
    }

    @Test fun indicatorRowsExplainMissingInputsAndNeverToggleThem() {
        var period by mutableStateOf(Timeframe.D1)
        val toggled = mutableListOf<String>()
        compose.setContent {
            val current = series.getValue(period)
            TabGreaterTheme {
                ChartSheets(ChartSheet.INDICATORS, ChartUiState(index.key), {}, {}, { toggled += it },
                    indexSeries = current)
            }
        }
        for (frame in listOf(Timeframe.D1, Timeframe.W1, Timeframe.MN1)) {
            compose.runOnIdle { period = frame }
            val supported = when (frame) {
                Timeframe.D1 -> listOf("MA", "EMA", "BOLL", "MACD", "RSI")
                Timeframe.W1 -> listOf("MA", "EMA", "BOLL", "SAR", "MACD", "RSI", "KDJ", "CCI", "DMI")
                else -> listOf("MA", "EMA", "SAR", "RSI", "KDJ")
            }
            IndicatorCatalogue.entries.forEach { spec ->
                val row = compose.onNodeWithText(spec.name).performScrollTo().assertIsDisplayed()
                if (spec.name in supported) row.assertIsEnabled().performClick() else row.assertIsNotEnabled()
            }
            compose.runOnIdle {
                assertEquals(supported, toggled)
                toggled.clear()
            }
        }
    }

    @Test fun dailySnapshotNeverOffersHollowOrSolidCandlesOrOhlc() {
        var period by mutableStateOf(Timeframe.D1)
        compose.setContent {
            val current = series.getValue(period)
            TabGreaterTheme {
                ChartSheets(ChartSheet.CANDLE_TYPE, ChartUiState(index.key), {}, {}, {}, indexSeries = current)
            }
        }
        val choices = listOf("Candles", "Hollow candles", "OHLC bars")
        choices.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithText("Area").assertDoesNotExist()
        compose.onNodeWithText("1D shows a line.", substring = true).assertIsDisplayed()
        compose.runOnIdle { period = Timeframe.W1 }
        (choices + "Area").forEach { compose.onNodeWithText(it).assertIsEnabled() }
    }
}
