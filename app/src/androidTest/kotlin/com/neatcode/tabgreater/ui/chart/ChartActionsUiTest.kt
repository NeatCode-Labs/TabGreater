package com.neatcode.tabgreater.ui.chart

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.feature.chart.ChartAvailability
import com.neatcode.tabgreater.feature.chart.ChartTarget
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TabGreaterTheme
import com.neatcode.tabgreater.ui.theme.ThemeColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ChartActionsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bingxPauseOffersACachedIntervalAndPreservesTheRequestedIntervalUntilTapped() {
        var selected = Timeframe.D1
        val target = ChartTarget(MarketKey("bingx:PERP_DXY/USDT"), selected)
        val pause = ChartAvailability.Unavailable(
            target, "Paused", retryable = true, retryAfterMs = 900_000L,
            failureKind = ExchangeFailureKind.RATE_LIMITED,
        )
        compose.setContent {
            TabGreaterTheme {
                ChartAvailabilityPanel(
                    state = pause,
                    availableInterval = { Timeframe.M15 },
                    onInterval = { selected = it },
                    onRetry = { error("Do not retry during the pause") },
                )
            }
        }
        compose.onNodeWithText("BingX has temporarily limited chart history", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.runOnIdle { assertEquals(Timeframe.D1, selected) }
        compose.onNodeWithText("Open cached 15m candles").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(Timeframe.M15, selected) }
    }

    @Test fun bingxPauseAllowsTogglingDownloadsInACompactPanel() {
        var enabled by mutableStateOf<Boolean?>(true)
        val pause = ChartAvailability.Unavailable(
            ChartTarget(MarketKey("bingx:PERP_DXY/USDT"), Timeframe.D1),
            "Paused", retryable = true, retryAfterMs = 900_000L,
            failureKind = ExchangeFailureKind.MARKET_PAUSED,
        )
        val reopening = System.currentTimeMillis() + 900_000L
        compose.setContent {
            TabGreaterTheme {
                ChartAvailabilityPanel(
                    state = pause,
                    availableInterval = { Timeframe.M15 },
                    onInterval = {},
                    onRetry = { error("Do not retry during the pause") },
                    modifier = Modifier.width(280.dp).height(190.dp),
                    scheduledOpen = reopening,
                    bingxHistoryEnabled = enabled,
                    onBingxHistoryChange = { enabled = it },
                )
            }
        }

        val switch = compose.onNodeWithText("Download BingX history")
        switch.performScrollTo().assertIsDisplayed().assertIsOn().performClick()
        switch.assertIsOff()
        compose.onNodeWithText("Automatic downloads are off", substring = true).assertExists()
        switch.performScrollTo().performClick().assertIsOn()
        compose.onNodeWithText("1,440 candles per interval", substring = true).assertExists()
        compose.onNodeWithText("Scheduled reopening", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("View 15m history").performScrollTo().assertIsDisplayed()

        compose.runOnIdle { enabled = null }
        switch.assertDoesNotExist()
    }

    @Test fun arrowsPageThroughEveryIntervalAndOnlyATabChangesTheChart() {
        var period by mutableStateOf(Timeframe.M1)
        compose.setContent {
            TabGreaterTheme {
                TimeframeStrip(period, true, rememberLazyListState(), { period = it },
                    Modifier.width(208.dp).height(48.dp))
            }
        }
        val left = compose.onNodeWithContentDescription("Show shorter intervals")
        val right = compose.onNodeWithContentDescription("Show longer intervals")
        left.assertDoesNotExist()
        for (page in listOf(listOf("1m", "5m", "15m"), listOf("30m", "1H", "4H"), listOf("1D", "1W", "1M"))) {
            if (page.first() != "1m") {
                right.assertIsDisplayed().assertHasClickAction().performClick()
                left.assertIsDisplayed().assertHasClickAction()
            }
            page.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        }
        right.assertDoesNotExist()
        compose.runOnIdle { assertEquals(Timeframe.M1, period) }
        compose.onNodeWithText("1M").performClick().assertIsSelected()
        left.performClick()
        compose.onNodeWithText("1H").assertIsDisplayed()
        right.assertIsDisplayed()
        left.performClick()
        left.assertDoesNotExist()
        compose.onNodeWithText("1m").assertIsDisplayed()
        compose.runOnIdle { assertEquals(Timeframe.MN1, period) }
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeLeft() }
        left.assertIsDisplayed()
        compose.runOnIdle { assertEquals(Timeframe.MN1, period) }
    }

    @Test fun intervalArrowsUseTheSecondaryColourInBothThemes() {
        var dark by mutableStateOf(true)
        compose.setContent {
            TabGreaterTheme(dark) {
                TimeframeStrip(Timeframe.H1, true, rememberLazyListState(), {},
                    Modifier.width(208.dp).height(48.dp).background(TG.NavSurface))
            }
        }
        for (night in listOf(true, false)) {
            compose.runOnIdle { dark = night }
            val colors = ThemeColors(night)
            for (label in listOf("Show shorter intervals", "Show longer intervals")) {
                val image = compose.onNodeWithContentDescription(label).captureToImage().toPixelMap()
                assertTrue("$label should match the other icons (dark=$night)", (0 until image.height).any { y ->
                    (0 until image.width).any { x -> image[x, y].toArgb() == colors.TextSecondary.toArgb() }
                })
            }
            compose.onNodeWithText("1H").assertIsSelected()
        }
    }

    @Test fun arrowsDisappearWhenTheSameListFitsAfterResizing() {
        var width by mutableStateOf(124.dp)
        compose.setContent {
            TabGreaterTheme {
                TimeframeStrip(Timeframe.MN1, true, rememberLazyListState(), {},
                    Modifier.width(width).height(48.dp), listOf(Timeframe.D1, Timeframe.W1, Timeframe.MN1))
            }
        }
        val left = compose.onNodeWithContentDescription("Show shorter intervals")
        val right = compose.onNodeWithContentDescription("Show longer intervals")
        compose.onNodeWithText("1M").assertIsDisplayed().assertIsSelected()
        left.assertIsDisplayed()
        right.assertDoesNotExist()
        compose.runOnIdle { width = 208.dp }
        left.assertDoesNotExist()
        right.assertDoesNotExist()
        for (label in listOf("1D", "1W", "1M")) compose.onNodeWithText(label).assertIsDisplayed()
        compose.runOnIdle { width = 124.dp }
        left.assertIsDisplayed()
        compose.onNodeWithText("1M").assertIsDisplayed().assertIsSelected()
    }

    @Test fun drawingListScrollsBothWaysWithAFixedTitleAndNoPagingButtons() {
        compose.setContent {
            TabGreaterTheme {
                ChartSheets(ChartSheet.DRAWING, ChartUiState(MarketIndex.TOTAL3.key), {}, {}, {})
            }
        }
        fun checkHeading() {
            compose.onNodeWithText("Draw").assertIsDisplayed()
            compose.onNodeWithContentDescription("Scroll up").assertDoesNotExist()
            compose.onNodeWithContentDescription("Scroll down").assertDoesNotExist()
        }
        checkHeading()
        compose.onNodeWithText("Delete all drawings").performScrollTo().assertIsDisplayed()
        checkHeading()
        compose.onNodeWithText("Precision cursor").performScrollTo().assertIsDisplayed()
        checkHeading()
    }

    @Test fun scrollbarIsVisibleBeforeTheFirstSwipeAndOnlyWhileTheListOverflows() {
        var tall by mutableStateOf(true)
        val thumb = ThemeColors(dark = true).TextSecondary.toArgb()
        compose.setContent {
            TabGreaterTheme {
                ChartToolList(Modifier.testTag("tools").height(160.dp).background(TG.NavSurface)) {
                    Spacer(Modifier.height(if (tall) 320.dp else 40.dp))
                    Spacer(Modifier.testTag("end").height(2.dp))
                }
            }
        }
        fun checkThumb(top: Boolean, bottom: Boolean) {
            val image = compose.onNodeWithTag("tools").captureToImage().toPixelMap()
            fun thumbAt(y: Int) = (0 until image.width).any { x -> image[x, y].toArgb() == thumb }
            assertEquals(top, thumbAt(image.height / 4))
            assertEquals(bottom, thumbAt(3 * image.height / 4))
        }
        checkThumb(top = true, bottom = false)
        compose.onNodeWithTag("end").performScrollTo()
        checkThumb(top = false, bottom = true)
        compose.runOnIdle { tall = false }
        checkThumb(top = false, bottom = false)
    }

    @Test fun shareAndSaveAreSeparateAndRunOnlyAfterTheMenuIsDismissed() {
        val events = mutableListOf<String>()
        compose.setContent {
            TabGreaterTheme {
                ChartSheets(ChartSheet.IMAGE, ChartUiState(MarketIndex.BTC_D.key), { events += "dismiss" }, {}, {},
                    onImageAction = { events += it.name })
            }
        }
        compose.onNodeWithText("BTC.D ·", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), events) }
        compose.onNodeWithText("Share image").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        val save = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "Save to gallery" else "Save image as…"
        compose.onNodeWithText(save).assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(listOf("dismiss", "SHARE", "dismiss", "SAVE"), events) }
    }
}
