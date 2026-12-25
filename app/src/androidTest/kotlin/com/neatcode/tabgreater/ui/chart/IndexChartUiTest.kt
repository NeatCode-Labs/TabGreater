package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.core.model.IndexCaps
import com.neatcode.tabgreater.core.model.IndexSample
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.feature.chart.CandleType
import com.neatcode.tabgreater.feature.chart.ChartHistory
import com.neatcode.tabgreater.feature.chart.ChartSettings
import com.neatcode.tabgreater.feature.chart.HistoryTarget
import com.neatcode.tabgreater.ui.theme.TabGreaterTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class IndexChartUiTest {
    @get:Rule val compose = createComposeRule()
    private val source = (1..91).map { day ->
        IndexSample(day * MarketIndex.DAY_MS, IndexCaps(100.0, 40.0 + day * 0.1, 12.0, 7.0, 88.0))
    }
    private var type: CandleType? = null
    private var target: HistoryTarget? = null
    private var archived: Long? = null

    private fun openSheet(timeframe: Timeframe, rows: List<IndexSample> = source) {
        val key = MarketIndex.BTC_D
        val ranges = analysisRanges(key, rows).getValue(timeframe)
        val series = ranges.first()
        val bars = series.points
        compose.setContent {
            TabGreaterTheme {
                ChartSheets(
                    sheet = ChartSheet.CANDLE_TYPE,
                    state = ChartUiState(key.key, settings = series.settings(ChartSettings.DEFAULT)),
                    onDismiss = {}, onCandleType = { type = it }, onToggleIndicator = {},
                    indexSeries = series, indexRanges = ranges,
                    history = ChartHistory(bars.first().timestamp, bars.last().timestamp, bars.size, false, false, false),
                    onHistory = { target = it }, onIndexRange = { archived = it },
                )
            }
        }
        compose.waitForIdle()
    }

    @Test fun dailyHistoryExplainsSamplingAndKeepsNavigationWithoutUnavailableStyles() {
        openSheet(Timeframe.D1)
        compose.onNodeWithText("1D shows a line.", substring = true).assertIsDisplayed()
        for (label in listOf("Candles", "Hollow candles", "OHLC bars", "Overview", "Daily market indices")) {
            compose.onNodeWithText(label).assertDoesNotExist()
        }
        compose.onNodeWithText("Go to start").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(HistoryTarget.START, target) }
        compose.onNodeWithText("Latest").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(HistoryTarget.LATEST, target) }
    }

    @Test fun weeklyChartStillOffersAllCandleStyles() {
        openSheet(Timeframe.W1)
        compose.onNodeWithText("Hollow candles").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(CandleType.CANDLE_STROKE, type) }
        compose.onNodeWithText("About BTC.D").assertDoesNotExist()
        compose.onNodeWithText("Share of the top 125").assertDoesNotExist()
    }

    @Test fun monthlyChartSupportsOhlcAndArea() {
        openSheet(Timeframe.MN1)
        compose.onNodeWithText("OHLC bars").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(CandleType.OHLC, type) }
        compose.onNodeWithText("Area").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(CandleType.AREA, type) }
    }

    @Test fun compactOverviewShowsOnlyTheSelectedArchivedReadingAndScrollsAtLargeFont() {
        val sample = source.first().copy(sourceTimeMs = MarketIndex.DAY_MS - 60_000L)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                TabGreaterTheme {
                    Column(Modifier.width(210.dp)) {
                        IndexChartSummary(MarketIndex.BTC_D, sample, sample.fetchedAtMs, archive = true, sharing = false)
                    }
                }
            }
        }
        compose.onNodeWithText("Archive · 2 Jan 1970 UTC").assertIsDisplayed()
        compose.onNodeWithText("Overview").assertHasClickAction().performClick()
        compose.onNodeWithText("BTC.D · Overview").assertIsDisplayed()
        for (label in listOf(
            "Bitcoin dominance", "Share of the top 125", "Showing archived data through 02 Jan 1970",
            "Source update · 01 Jan 1970 · 23:59 UTC", "Powered by CoinGecko",
        )) {
            compose.onNodeWithText(label, substring = true).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("Daily market indices").assertDoesNotExist()
        compose.onNodeWithText("TOTAL3").assertDoesNotExist()
        compose.onNodeWithText("Go to start").assertDoesNotExist()
        val note = compose.onNodeWithText("We use the top 125 assets", substring = true)
        note.assertDoesNotExist()
        compose.onNodeWithText("How these indices work").performScrollTo().performClick()
        note.performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Weekly and monthly candles", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("BTC.D · Overview").assertDoesNotExist()
        compose.onNodeWithText("Overview").assertIsDisplayed()
    }

    @Test fun aSharedChartKeepsTheDateAndCreditWithoutAnOverviewControl() {
        val sample = source.first()
        compose.setContent {
            TabGreaterTheme {
                IndexChartSummary(MarketIndex.ETH_D, sample, sample.fetchedAtMs, archive = true, sharing = true)
            }
        }
        compose.onNodeWithText("Archive · 2 Jan 1970 UTC · Powered by CoinGecko").assertIsDisplayed()
        compose.onNodeWithText("Overview").assertDoesNotExist()
    }

    @Test fun previousRangeNavigationPreservesTheGapInTheOnlyChart() {
        openSheet(Timeframe.D1, rows = source.take(10) + source.drop(11))
        compose.onNodeWithText("2 Jan 1970 – 11 Jan 1970 UTC").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(source.first().fetchedAtMs, archived) }
    }
}
