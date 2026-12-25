package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.neatcode.tabgreater.core.model.BinanceFuturesMetrics
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.IndexCaps
import com.neatcode.tabgreater.core.model.IndexSample
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.ui.theme.TabGreaterTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class FuturesAndIndexUiTest {
    @get:Rule val compose = createComposeRule()

    private val market = Market(MarketKey("binance:PERP_BTCDOM/USDT"), "BTCDOMUSDT", 1,
        instrumentKind = InstrumentKind.PERPETUAL, underlying = "BTCDOM", displayName = "BTCDOM/USDT.P")
    private val quote = ChartUiState(
        market.key, market, priceText = "5,360.5", lastPriceText = "5,360.5", changeText = "+10.21%", hasTrend = true,
        askText = "47,745.2", bidText = "47,745.1", highText = "48,723.0", lowText = "47,380.0",
        volumeText = "169,837.13",
    )

    @Test fun collapseKeepsPriceBasisAndOpenInterestSelection() {
        val now = System.currentTimeMillis()
        val metrics = BinanceFuturesMetrics(5360.55, 5373.29, .0001, now + 23_000_000L, now,
            BinanceOpenInterest(now, 2193.151, 11_772_000.0))
        compose.setContent {
            var expanded by remember { mutableStateOf(false) }
            var basis by remember { mutableStateOf(PriceBasis.LAST) }
            var interest by remember { mutableStateOf(false) }
            TabGreaterTheme {
                Column(Modifier.width(320.dp)) {
                    ChartStats(quote) { FuturesDisclosure(basis, expanded) { expanded = !expanded } }
                    if (expanded) FuturesPanel(
                        market, quote.priceText, metrics, Timeframe.H1, basis, { basis = it },
                        interest, historyLoaded = true, onInterest = { interest = it }, compact = false,
                    )
                }
            }
        }
        val button = compose.onNodeWithText("Futures")
        val mark = compose.onNodeWithText("Mark price")
        val oi = compose.onNodeWithContentDescription("Show open interest history")
        button.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        assertEquals("Collapsed", button.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        mark.assertDoesNotExist()
        button.performClick()
        assertEquals("Expanded", button.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertFits("2,193.151 BTCDOM · 11.772M USDT")
        mark.assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
        oi.assertHeightIsAtLeast(48.dp).performClick().assertIsOn()
        button.performClick()
        mark.assertDoesNotExist()
        compose.onNodeWithText("Mark").assertIsDisplayed()
        button.performClick()
        mark.assertIsSelected()
        oi.assertIsOn()
        compose.onNodeWithText("Index price").performClick().assertIsSelected()
        button.performClick()
        compose.onNodeWithText("Index").assertIsDisplayed()
    }

    @Test fun largeTypePreservesTheContractSuffixAndThePriceOnANarrowHeader() {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.5f)) {
                TabGreaterTheme {
                    Column(Modifier.width(320.dp)) {
                        ChartHeader(quote, compactStats = false, onBack = {}, onToggleStar = {})
                    }
                }
            }
        }
        assertFits("BTCDOM/USDT.P")
        assertFits(quote.priceText)
    }

    @Test fun shortWindowDetailsCloseWithoutClearingTheSelectedPrice() {
        val now = System.currentTimeMillis()
        val basis = mutableStateOf(PriceBasis.LAST)
        val visible = mutableStateOf(true)
        val metrics = BinanceFuturesMetrics(5363.385, 5371.477, .0001, now + 23_000_000L, now,
            BinanceOpenInterest(now, 2193.151, 11_772_000.0))
        compose.setContent {
            TabGreaterTheme {
                if (visible.value) FuturesPanel(
                    market, quote.priceText, metrics, Timeframe.H1, basis.value, { basis.value = it },
                    interest = false, historyLoaded = null, onInterest = {}, compact = false,
                    dismissSheet = { visible.value = false },
                )
            }
        }
        assertFits("5,363.385")
        assertFits("5,371.477")
        compose.onNodeWithText("Index price").performClick().assertIsSelected()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Mark price").assertDoesNotExist()
        assertEquals(PriceBasis.INDEX, basis.value)
    }

    @Test fun narrowToolbarRevealsTheActualPeriodAtStartupAndWhenSelectionChanges() {
        val selected = mutableStateOf(Timeframe.H1)
        val width = mutableStateOf(167.dp)
        compose.setContent {
            TabGreaterTheme {
                TimeframeStrip(selected.value, true, rememberLazyListState(), { selected.value = it },
                    Modifier.width(width.value).height(48.dp))
            }
        }
        compose.onNodeWithText("1H").assertIsDisplayed().assertIsSelected().assertWidthIsAtLeast(48.dp)
        compose.onNodeWithText("4H").performClick().assertIsSelected()
        compose.runOnIdle {
            width.value = 127.dp
            selected.value = Timeframe.MN1
        }
        compose.onNodeWithText("1M").assertIsDisplayed().assertIsSelected().assertWidthIsAtLeast(48.dp)
        compose.runOnIdle { selected.value = Timeframe.M1 }
        compose.onNodeWithText("1m").assertIsDisplayed().assertIsSelected().assertWidthIsAtLeast(48.dp)
    }

    @Test fun overflowControlsLeaveRoomForLongIntervalLabelsEvenWithLargeText() {
        val width = mutableStateOf(117.dp)
        val textSize = mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = textSize.value)) {
                TabGreaterTheme {
                    TimeframeStrip(Timeframe.M30, true, rememberLazyListState(), {},
                        Modifier.width(width.value).height(48.dp))
                }
            }
        }
        // Available width after the five chart actions and divider on typical phones.
        for (size in listOf(1f, 1.6f, 2f)) for (space in listOf(117, 157, 208)) {
            compose.runOnIdle {
                width.value = space.dp
                textSize.value = size
            }
            assertFits("30m", "$space dp, font scale $size")
            compose.onNodeWithText("30m").assertIsSelected()
            compose.onNodeWithContentDescription("Show shorter intervals").assertIsDisplayed()
            compose.onNodeWithContentDescription("Show longer intervals").assertIsDisplayed()
        }
    }

    @Test fun sixTradeStatisticsAndTheDisclosureFitNarrowAndLargerTextLayouts() {
        val scale = mutableStateOf(1f)
        val width = mutableStateOf(360.dp)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = scale.value)) {
                TabGreaterTheme {
                    Column(Modifier.width(width.value)) {
                        val split = separatePriceRow(width.value, scale.value)
                        ChartHeader(quote, compactStats = false, onBack = {}, onToggleStar = {}, showPrice = !split)
                        ChartStats(quote, split) { FuturesDisclosure(PriceBasis.INDEX, false) {} }
                    }
                }
            }
        }
        for (frame in listOf(320.dp, 360.dp)) {
            for (size in listOf(1f, 1.3f, 1.5f, 2f)) {
                compose.runOnIdle {
                    width.value = frame
                    scale.value = size
                }
                for (value in listOf("BTCDOM/USDT.P", quote.priceText, "Futures", "Index", quote.volumeText, quote.askText, quote.bidText,
                    quote.highText, quote.lowText, quote.changeText)) assertFits(value, "$frame at $size")
            }
        }
    }

    @Test fun tradFiIndicativeHeaderAndFuturesPanelShowRealLastAndFitNarrowLargeText() {
        val tradFiMarket = Market(
            MarketKey("gate:PERP_NVDA/USDT"), "NVDA_USDT", 2,
            instrumentKind = InstrumentKind.PERPETUAL, underlying = "NVDA",
            displayName = "NVDA/USDT.P", tradingSchedule = MarketHours.TRADFI_SESSION,
        )
        val tradFiQuote = ChartUiState(
            key = tradFiMarket.key,
            market = tradFiMarket,
            pair = "NVDA/USDT.P",
            priceText = "146.00",
            lastPriceText = "140.00",
            changeText = "+1.75%",
            hasTrend = true,
            indicativePrice = true,
            statsFromLast = true,
            askText = "140.10",
            bidText = "139.90",
            highText = "143.00",
            lowText = "138.00",
            volumeText = "12,345.67",
        )
        val now = System.currentTimeMillis()
        val metrics = BinanceFuturesMetrics(140.25, 146.00, .0001, now + 23_000_000L, now,
            BinanceOpenInterest(now, 1000.0, 140_250.0))
        val scale = mutableStateOf(1f)
        val width = mutableStateOf(360.dp)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = scale.value)) {
                TabGreaterTheme {
                    Column(Modifier.width(width.value)) {
                        val split = separatePriceRow(width.value, scale.value)
                        ChartHeader(tradFiQuote, compactStats = false, onBack = {}, onToggleStar = {}, showPrice = !split)
                        ChartStats(tradFiQuote, split) { FuturesDisclosure(PriceBasis.INDEX, true) {} }
                        FuturesPanel(
                            tradFiMarket, tradFiQuote.lastPriceText, metrics, Timeframe.H1, PriceBasis.INDEX, {},
                            interest = false, historyLoaded = true, onInterest = {}, compact = false,
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Idx").assertIsDisplayed()
        compose.onNodeWithText("24h stats from Last").assertIsDisplayed()
        compose.onNodeWithText("140.00").assertIsDisplayed()
        for (frame in listOf(320.dp, 360.dp)) {
            for (size in listOf(1f, 1.5f, 2f)) {
                compose.runOnIdle {
                    width.value = frame
                    scale.value = size
                }
                assertFits("Idx", "$frame at $size")
                assertFits("24h stats from Last", "$frame at $size")
                assertFits(tradFiQuote.priceText, "$frame at $size")
            }
        }
    }

    private fun assertFits(text: String, context: String = "") {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertFalse("$text at $context exceeds ${layout.size} at ${layout.layoutInput.style.fontSize} " +
            "(width=${layout.didOverflowWidth}, height=${layout.didOverflowHeight})", layout.hasVisualOverflow)
        assertFalse("$text at $context was truncated", layout.isLineEllipsized(0))
    }

    @Test fun basketShowsTheSelectedShareAndNeverConfusesRestWithOutsideTheTopTen() {
        val selected = mutableStateOf(MarketIndex.BTC_D)
        val caps = IndexCaps(100.0, 50.0, 12.0, 7.0, 88.0)
        compose.setContent { TabGreaterTheme { IndexBasket(selected.value, caps) } }
        compose.onNodeWithText("Rest").assertIsDisplayed()
        compose.onNodeWithText("31.00%").assertIsDisplayed()
        compose.runOnIdle { selected.value = MarketIndex.OTHERS_D }
        compose.onNodeWithText("Rest").assertDoesNotExist()
        compose.onNodeWithText("Top 10").assertIsDisplayed()
        compose.onNodeWithText("12.00%").assertIsDisplayed()
        compose.onNodeWithText("88.00%").assertIsDisplayed()
        compose.runOnIdle { selected.value = MarketIndex.TOTAL3 }
        compose.onNodeWithText("TOTAL3").assertIsDisplayed()
        compose.onNodeWithText("38.00%").assertIsDisplayed()
    }

    @Test fun overviewUsesTheHeaderReadingEvenWhenTheNewWeeklyCandleIsNotReady() {
        val sample = IndexSample(2 * MarketIndex.DAY_MS, IndexCaps(100.0, 50.0, 12.0, 7.0, 88.0))
        compose.setContent {
            TabGreaterTheme {
                IndexChartSummary(MarketIndex.TOTAL3, sample, MarketIndex.DAY_MS, archive = false, sharing = false)
            }
        }
        compose.onNodeWithText("Chart through 2 Jan 1970 UTC").assertIsDisplayed()
        compose.onNodeWithText("Overview").performClick()
        compose.onNodeWithText("TOTAL3 · Overview").assertIsDisplayed()
        compose.onNodeWithText("Market cap excluding Bitcoin and Ethereum").assertIsDisplayed()
        compose.onNodeWithText("38 USD").assertIsDisplayed()
        compose.onNodeWithText("38.00%").assertIsDisplayed()
        compose.onNodeWithText("Previous snapshot · 03 Jan 1970 · 00:00 UTC").assertIsDisplayed()
        compose.onNodeWithText("Daily market indices").assertDoesNotExist()
        compose.onNodeWithText("Open chart").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Share of the top 125").assertDoesNotExist()
        compose.onNodeWithText("Chart through 2 Jan 1970 UTC").assertIsDisplayed()
    }
}
