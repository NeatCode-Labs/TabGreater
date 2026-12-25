package com.neatcode.tabgreater.widget

import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.TGColors
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.TradFiGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class WidgetRenderModelTest {

    @Test
    fun `Binance perpetual shows exactly one contract suffix even during cold startup`() {
        val key = MarketKey("binance:PERP_BTC/USDT")
        val config = CONFIG.copy(key = key)
        val market = Market(key, "BTCUSDT", 1, instrumentKind = InstrumentKind.PERPETUAL, displayName = "BTC/USDT.P")
        for (meta in listOf(null, market)) {
            val model = WidgetModelFactory.build(config, null, 1, emptyList(), NOW, market = meta)
            assertEquals("BTC/USDT.P", model.pair)
        }
    }

    @Test
    fun `index widget shows percentage and measures freshness from its daily sample`() {
        val key = MarketKey("indices:BTC.D/PCT")
        val config = CONFIG.copy(key = key)
        val tick = Ticker(key, 53.854, timestamp = NOW - 3_600_000L)
        val model = WidgetModelFactory.build(config, tick, 2, emptyList(), NOW)
        assertEquals("53.85%", model.price)
        assertEquals("BTC.D", model.pair)
        assertFalse(model.stale)
        assertFalse(model.hasChange)
        assertTrue(WidgetModelFactory.build(config, tick, 2, emptyList(), NOW + 86_400_000L).stale)
    }

    @Test
    fun `widget and preview never infer daily change from a partial series or draw placeholder history`() {
        val config = CONFIG.copy(key = MarketKey("indices:BTC.D/PCT"))
        val tick = Ticker(config.key, 53.0, timestamp = NOW)
        val first = WidgetModelFactory.build(config, tick, 2, listOf(53f), NOW, ZoneId.of("UTC"))
        assertFalse(first.hasSparkline)
        assertFalse(first.hasChange)
        assertEquals(PriceFormat.NO_VALUE, first.change)
        assertEquals("Daily · ${first.updatedLabel}", first.detailLine { error("Time without a date") })
        assertTrue(first.updatedLabel.endsWith("14:05"))
        assertFalse(first.copy(spark = emptyList()).hasSparkline)
        assertFalse(first.copy(spark = listOf(52f, 53f)).hasSparkline)
        val partial = first.copy(spark = listOf(52f, 54f, 53f))
        assertTrue(partial.hasSparkline)
        assertEquals("BTC.D · 2D chart", partial.chartTitle)
        assertFalse(partial.copy(showSparkline = false).hasSparkline)
        assertEquals("BTC.D", partial.copy(showSparkline = false).chartTitle)
        val month = List(31) { 56f - 0.1f * it }
        val model = WidgetModelFactory.build(config, tick, 2, month, NOW)
        val scheme = WidgetPalette.of(config.blendedArgb)
        assertEquals("BTC.D · 30D chart", model.chartTitle)
        assertFalse(model.hasChange)
        assertEquals(scheme.secondary, model.sparkColor(scheme))
        val gain = WidgetModelFactory.build(config, tick.copy(changePct24h = 1.0), 2, month, NOW)
        assertEquals("+1.00%", gain.change)
        assertEquals(scheme.secondary, gain.sparkColor(scheme))
        val pair = build(ticker(), spark = listOf(52f, 53f))
        assertTrue(pair.hasSparkline)
        assertEquals(pair.pair, pair.chartTitle)
        assertEquals(scheme.up, pair.sparkColor(scheme))
        assertTrue(WidgetModelFactory.build(config, tick.copy(timestamp = NOW + 1), 2, emptyList(), NOW).stale)
        val empty = WidgetModelFactory.build(config, null, 2, emptyList(), NOW)
        assertEquals(PriceFormat.NO_VALUE, empty.price)
        assertEquals("Daily", empty.detailLine { error("Missing timestamp") })
    }

    @Test
    fun `price uses the market precision and en-US grouping`() {
        val model = build(ticker(last = 65_609.7031), precision = 2)

        assertEquals("65,609.7", model.price)
        assertTrue(model.hasData)
    }

    @Test
    fun `eight decimals survive for sub-cent markets`() {
        val model = build(ticker(last = 0.00012412), precision = 8)

        // Shrink zeros: 0.00012412 has three leading zeros -> 0.0₃12412.
        assertEquals("0.0₃12412", model.price)
    }

    @Test
    fun `a missing instrument list preserves prices above and below one`() {
        assertEquals("2.501", build(ticker(last = 2.501), precision = null).price)
        assertEquals("0.0₈12", build(ticker(last = 1.2e-9), precision = null).price)
        assertEquals("0.0₃12412", build(ticker(last = 0.00012412), precision = null).price)
    }

    @Test
    fun `change is signed with two decimals and drives the colour`() {
        assertEquals("+6.52%", build(ticker(changePct = 6.52)).change)
        assertTrue(build(ticker(changePct = 6.52)).changeUp)
        assertEquals("-3.47%", build(ticker(changePct = -3.47)).change)
        assertFalse(build(ticker(changePct = -3.47)).changeUp)
    }

    @Test
    fun `change is derived from the 24h open when the exchange sends no percentage`() {
        val model = build(ticker(last = 110.0, changePct = null, open = 100.0))

        assertEquals("+10.00%", model.change)
    }

    @Test
    fun `no ticker at all renders the em dash and counts as stale`() {
        val model = WidgetModelFactory.build(CONFIG, null, 2, emptyList(), NOW)

        assertEquals(PriceFormat.NO_VALUE, model.price)
        assertEquals(PriceFormat.NO_VALUE, model.change)
        assertFalse(model.hasData)
        assertTrue(model.stale)
        assertEquals("", model.updatedLabel)
    }

    @Test
    fun `a snapshot older than ten minutes is stale`() {
        assertFalse(build(ticker(timestamp = NOW - 9 * 60_000)).stale)
        assertFalse(build(ticker(timestamp = NOW - WidgetModelFactory.STALE_AFTER_MS)).stale)
        assertTrue(build(ticker(timestamp = NOW - WidgetModelFactory.STALE_AFTER_MS - 1)).stale)
    }

    @Test
    fun `updated label is hh mm ss in the given zone`() {
        // 2026-08-22T14:05:09Z
        val model = WidgetModelFactory.build(
            config = CONFIG,
            ticker = ticker(timestamp = 1_787_407_509_000),
            pricePrecision = 2,
            spark = emptyList(),
            now = 1_787_407_509_000,
            zone = ZoneId.of("UTC"),
        )

        assertEquals("14:05:09", model.updatedLabel)
    }

    @Test
    fun `exchange and pair come from the canonical key`() {
        val model = build(ticker())

        assertEquals("GATE.IO", model.exchange)
        assertEquals("BTC/EUR", model.pair)
        assertEquals("gate:BTC/EUR", model.key)
        assertEquals(MarketKey("gate:BTC/EUR"), model.marketKey)
    }

    @Test
    fun `previously saved widget keeps its instrument details on the first redraw`() {
        val model = build(ticker())
        val details = "Perpetual · xyz · USD per contract unit"
        assertEquals(details, model.copy(marketContext = "Unclassified · $details").contextForDisplay())
        assertEquals(details, model.copy(marketContext = details).contextForDisplay())
        assertEquals("Spot", model.copy(marketContext = "Stocks · Spot").contextForDisplay())
    }

    @Test
    fun `market display name and event context reach the widget model`() {
        val market = Market(
            key = MarketKey("hyperliquid:OUTCOME_37275_YES/USDC"),
            nativeSymbol = "#372750",
            pricePrecision = 3,
            instrumentKind = InstrumentKind.OUTCOME,
            displayName = "Will Team A win? · Yes",
            outcomeSide = "Yes",
            venue = "Sports",
            unit = "probability",
            expiresAt = NOW + 60_000,
        )
        val model = WidgetModelFactory.build(
            config = WidgetConfig(market.key),
            ticker = ticker(),
            pricePrecision = market.pricePrecision,
            spark = emptyList(),
            now = NOW,
            market = market,
        )

        assertTrue(model.pair.startsWith("Yes · Will Team A win?"))
        assertTrue(model.marketContext.startsWith("Outcome · Yes"))
        assertTrue(model.marketContext.contains("Sports"))
        assertTrue(model.marketContext.contains("probability"))
        assertTrue(model.marketContext.contains("Deadline"))
        assertTrue(model.pair.endsWith(" · probability"))
        val decoded = WidgetJson.format.decodeFromString<WidgetRenderModel>(
            WidgetJson.format.encodeToString(model),
        )
        assertEquals(model, decoded)
    }

    @Test
    fun `widget outcomes put the side first and compact market units`() {
        val market = Market(
            key = MarketKey("hyperliquid:OUTCOME_37275_NO/USDC"),
            nativeSymbol = "#372751",
            pricePrecision = 4,
            instrumentKind = InstrumentKind.OUTCOME,
            displayName = "Will Team A win the championship? · No",
            outcomeSide = "No",
            unit = "USDC per outcome token",
        )
        val model = WidgetModelFactory.build(
            config = WidgetConfig(market.key),
            ticker = ticker(last = 0.5),
            pricePrecision = market.pricePrecision,
            spark = emptyList(),
            now = NOW,
            market = market,
        )

        assertEquals("No · Will Team A win the championship? · USDC", model.pair)
        assertEquals("0.5", model.price)
    }

    @Test
    fun `widget keeps the participant beside its side for contest outcomes`() {
        val market = Market(
            key = MarketKey("hyperliquid:OUTCOME_37275_YES/USDC"),
            nativeSymbol = "#372750",
            pricePrecision = 4,
            instrumentKind = InstrumentKind.OUTCOME,
            displayName = "2026/2027 NBA winner · Oklahoma City Thunder · Yes",
            outcomeSide = "Yes",
        )
        val model = WidgetModelFactory.build(
            config = WidgetConfig(market.key),
            ticker = ticker(last = 0.5),
            pricePrecision = market.pricePrecision,
            spark = emptyList(),
            now = NOW,
            market = market,
        )

        assertEquals("Yes · OKC Thunder", model.pair)
    }

    @Test
    fun `change falls back to the 24h window when the ticker carries neither percentage nor open`() {
        // Ticker snapshot carrying neither 24 h change nor 24 h open falls back to the sparkline window.
        val model = build(ticker(last = 110.0, changePct = null, open = null), spark = listOf(100f, 104f, 108f))

        assertEquals("+10.00%", model.change)
        assertTrue(model.changeUp)
        assertTrue(model.hasChange)
    }

    @Test
    fun `the window fallback survives switching the sparkline off`() {
        val off = CONFIG.copy(showSparkline = false)
        val model = WidgetModelFactory.build(off, ticker(last = 95.0, changePct = null), 2, listOf(100f, 97f), NOW)

        assertEquals("-5.00%", model.change)
        assertFalse(model.changeUp)
        assertFalse(model.showSparkline)
        // The points stay in the state — drawing is gated by `showSparkline`, the change is not.
        assertEquals(listOf(100f, 97f), model.spark)
    }

    @Test
    fun `an unknown change is the em dash and is not painted as a gain`() {
        val model = build(ticker(changePct = null, open = null), spark = emptyList())

        assertEquals(PriceFormat.NO_VALUE, model.change)
        assertFalse(model.hasChange)
        assertTrue(build(ticker(changePct = 0.0)).hasChange)
        // A zero or non-finite first close cannot anchor a percentage either.
        assertFalse(build(ticker(changePct = null), spark = listOf(0f, 1f)).hasChange)
    }

    @Test
    fun `the exchange percentage wins over the open and the window`() {
        val model = build(ticker(last = 110.0, changePct = 1.5, open = 100.0), spark = listOf(50f, 110f))

        assertEquals("+1.50%", model.change)
    }

    @Test
    fun `a state written before hasChange existed still decodes`() {
        val legacy = """{"key":"gate:BTC/EUR","exchange":"GATE.IO","pair":"BTC/EUR","price":"1.00",""" +
            """"change":"+1.00%","changeUp":true,"hasData":true,"stale":false,"updatedLabel":"",""" +
            """"backgroundArgb":0,"showSparkline":true}"""

        val decoded = WidgetJson.format.decodeFromString<WidgetRenderModel>(legacy)
        assertTrue(decoded.hasChange)
        assertFalse(decoded.indicativePrice)
        assertFalse(decoded.statsFromLast)
        assertFalse(decoded.marketClosed)
    }

    @Test
    fun `background carries the configured colour and transparency`() {
        val config = CONFIG.copy(backgroundArgb = 0xFF000000L, alpha = 0f)

        assertEquals(0x00000000, WidgetModelFactory.build(config, ticker(), 2, emptyList(), NOW).backgroundArgb)
    }

    @Test
    fun `render model survives a json round trip`() {
        val model = build(ticker(), spark = listOf(1f, 2f, 3f))
        val json = WidgetJson.format.encodeToString(model)

        assertEquals(model, WidgetJson.format.decodeFromString<WidgetRenderModel>(json))
    }

    @Test
    fun `TradFi session market shows indicative indexPrice and treats MARKET_CLOSED as non-stale with Closed detail`() {
        val key = MarketKey("gate:PERP_NVDA/USDT")
        val market = Market(
            key = key,
            nativeSymbol = "NVDA_USDT",
            pricePrecision = 2,
            instrumentKind = InstrumentKind.PERPETUAL,
            displayName = "NVDA/USDT.P",
            tradingSchedule = MarketHours.TRADFI_SESSION,
            tradFiGroup = TradFiGroup.STOCKS,
        )
        val tick = Ticker(
            key = key,
            last = 140.0,
            indexPrice = 142.5,
            changePct24h = 1.75,
            timestamp = NOW - WidgetModelFactory.STALE_AFTER_MS - 60_000L,
        )
        val model = WidgetModelFactory.build(
            config = WidgetConfig(key),
            ticker = tick,
            pricePrecision = market.pricePrecision,
            spark = listOf(140f, 142.5f),
            now = NOW,
            zone = ZoneId.of("UTC"),
            confirmedAtEpochMs = NOW,
            isStale = false,
            market = market,
            marketClosed = true,
        )

        assertEquals("142.5", model.price)
        assertFalse("weekend closure must not dim the widget as stale", model.stale)
        assertTrue(model.marketClosed)
        assertTrue(model.indicativePrice)
        assertTrue(model.statsFromLast)
        val detail = model.detailLine { "Updated $it" }
        assertTrue(detail.contains("Idx · Last 24h"))
        assertTrue(detail.contains("Closed"))
    }

    @Test
    fun `TradFi widget with verified Index history computes 24h change on Index basis and shows Idx`() {
        val key = MarketKey("gate:PERP_NVDA/USDT")
        val market = Market(
            key = key,
            nativeSymbol = "NVDA_USDT",
            pricePrecision = 2,
            instrumentKind = InstrumentKind.PERPETUAL,
            displayName = "NVDA/USDT.P",
            tradingSchedule = MarketHours.TRADFI_SESSION,
            tradFiGroup = TradFiGroup.STOCKS,
        )
        val tick = Ticker(
            key = key,
            last = 140.0,
            indexPrice = 146.0,
            changePct24h = -2.0,
            open24h = 143.0,
            timestamp = NOW,
        )
        val model = WidgetModelFactory.build(
            config = WidgetConfig(key),
            ticker = tick,
            pricePrecision = market.pricePrecision,
            spark = listOf(142f, 144f, 146f),
            now = NOW,
            zone = ZoneId.of("UTC"),
            historyAnchor = 142.0,
            market = market,
            marketClosed = true,
            indicativeHistory = true,
        )

        assertEquals("146", model.price)
        // (146 - 142) / 142 * 100 = +2.8169...%
        assertEquals("+2.82%", model.change)
        assertTrue(model.changeUp)
        assertTrue(model.indicativePrice)
        assertFalse(model.statsFromLast)
        val detail = model.detailLine { "Updated $it" }
        assertTrue(detail.contains("Idx"))
        assertFalse(detail.contains("Last 24h"))
        assertTrue(detail.contains("Closed"))
    }

    @Test
    fun `TradFi widget without Index history never mixes indexPrice with open24h or Last anchor`() {
        val key = MarketKey("hyperliquid:NVDA/USDC")
        val market = Market(
            key = key,
            nativeSymbol = "xyz:NVDA",
            pricePrecision = 2,
            instrumentKind = InstrumentKind.PERPETUAL,
            displayName = "NVDA/USDC.P",
            tradingSchedule = MarketHours.TRADFI_SESSION,
            tradFiGroup = TradFiGroup.STOCKS,
        )
        // indexPrice (95) < open24h (100) < last (105): Last change is +5.00%, never -5.00%.
        val withOpen = WidgetModelFactory.build(
            config = WidgetConfig(key),
            ticker = Ticker(key = key, last = 105.0, indexPrice = 95.0, open24h = 100.0, timestamp = NOW),
            pricePrecision = market.pricePrecision,
            spark = listOf(100f, 103f, 105f),
            now = NOW,
            zone = ZoneId.of("UTC"),
            market = market,
            indicativeHistory = false,
        )
        assertEquals("95", withOpen.price)
        assertEquals("+5.00%", withOpen.change)
        assertTrue(withOpen.changeUp)
        assertTrue(withOpen.indicativePrice)
        assertTrue(withOpen.statsFromLast)
        assertTrue(withOpen.detailLine { "Updated $it" }.contains("Idx · Last 24h"))

        // Without changePct24h or open24h, windowChangePct also uses ticker.last against Last anchor.
        val withAnchor = WidgetModelFactory.build(
            config = WidgetConfig(key),
            ticker = Ticker(key = key, last = 105.0, indexPrice = 95.0, timestamp = NOW),
            pricePrecision = market.pricePrecision,
            spark = listOf(100f, 103f, 105f),
            now = NOW,
            zone = ZoneId.of("UTC"),
            historyAnchor = 100.0,
            market = market,
            indicativeHistory = false,
        )
        assertEquals("95", withAnchor.price)
        assertEquals("+5.00%", withAnchor.change)
        assertTrue(withAnchor.changeUp)
        assertTrue(withAnchor.statsFromLast)
    }

    @Test
    fun `sparkLastPriceOf grafts indexPrice only onto Index sparklines and never onto Last candles`() {
        val key = MarketKey("gate:PERP_NVDA/USDT")
        val tradFi = Market(
            key = key,
            nativeSymbol = "NVDA_USDT",
            pricePrecision = 2,
            instrumentKind = InstrumentKind.PERPETUAL,
            tradingSchedule = MarketHours.TRADFI_SESSION,
        )
        val crypto = tradFi.copy(tradingSchedule = MarketHours.ALWAYS_24_7)
        val tick = Ticker(key = key, last = 140.0, indexPrice = 146.0, timestamp = NOW)

        assertEquals(146.0, WidgetModelFactory.sparkLastPriceOf(tick, tradFi, PriceBasis.INDEX)!!, 0.0)
        assertEquals(140.0, WidgetModelFactory.sparkLastPriceOf(tick, tradFi, PriceBasis.LAST)!!, 0.0)
        assertEquals(140.0, WidgetModelFactory.sparkLastPriceOf(tick, crypto, PriceBasis.INDEX)!!, 0.0)
        assertEquals(140.0, WidgetModelFactory.sparkLastPriceOf(tick, crypto, PriceBasis.LAST)!!, 0.0)
    }

    // ---- helpers -------------------------------------------------------------------------

    private fun build(ticker: Ticker?, precision: Int? = 2, spark: List<Float> = emptyList()) =
        WidgetModelFactory.build(CONFIG, ticker, precision, spark, NOW, ZoneId.of("UTC"))

    private fun ticker(
        last: Double = 65_609.70,
        changePct: Double? = 6.52,
        open: Double? = null,
        timestamp: Long = NOW,
    ) = Ticker(
        key = CONFIG.key,
        last = last,
        open24h = open,
        changePct24h = changePct,
        timestamp = timestamp,
    )

    private companion object {
        const val NOW = 1_787_407_509_000L
        val CONFIG = WidgetConfig(MarketKey("gate:BTC/EUR"), TGColors.SURFACE, 1f, true)
    }
}
