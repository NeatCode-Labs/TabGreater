package com.neatcode.tabgreater.ui.watchlist

import com.neatcode.tabgreater.core.data.repo.HistoryState
import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Ticker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TileMathTest {

    private val key = MarketKey("binance:BTC/USDT")

    private fun ticker(
        last: Double = 100.0,
        open24h: Double? = null,
        high24h: Double? = null,
        low24h: Double? = null,
        volumeBase24h: Double? = null,
        changePct24h: Double? = null,
        indexPrice: Double? = null,
    ) = Ticker(
        key = key,
        last = last,
        open24h = open24h,
        high24h = high24h,
        low24h = low24h,
        volumeBase24h = volumeBase24h,
        changePct24h = changePct24h,
        indexPrice = indexPrice,
        timestamp = 0L,
    )

    private fun spark(
        first: Double? = 90.0,
        last: Double? = 110.0,
        high: Double? = 120.0,
        low: Double? = 80.0,
        volume: Double? = 5_000.0,
        history: HistoryState = HistoryState.VERIFIED,
        priceBasis: PriceBasis = PriceBasis.LAST,
        forming: Boolean = true,
    ) = Sparkline(
        points = floatArrayOf(90f, 100f, 110f),
        firstClose = first,
        lastClose = last,
        high = high,
        low = low,
        volume = volume,
        updatedAt = 0L,
        history = history,
        forming = forming,
        priceBasis = priceBasis,
    )

    // ── price and percentage ─────────────────────────────────────────────────

    @Test
    fun `price prefers the live ticker over the sparkline`() {
        assertEquals(100.0, tileNumbers(SparkPeriod.HOURS_24, ticker(), spark()).price)
        assertEquals(110.0, tileNumbers(SparkPeriod.HOURS_24, null, spark()).price)
        assertNull(tileNumbers(SparkPeriod.HOURS_24, null, null).price)
    }

    @Test
    fun `24h change prefers the exchange statistic, then the open, then the window`() {
        val exchange = tileNumbers(SparkPeriod.HOURS_24, ticker(changePct24h = 6.52), spark())
        assertEquals(6.52, exchange.changePct!!, 1e-9)

        val open = tileNumbers(SparkPeriod.HOURS_24, ticker(last = 110.0, open24h = 100.0), spark())
        assertEquals(10.0, open.changePct!!, 1e-9)

        val window = tileNumbers(SparkPeriod.HOURS_24, ticker(), spark(first = 100.0, last = 105.0))
        assertEquals(5.0, window.changePct!!, 1e-9)
    }

    @Test
    fun `other periods always measure the window`() {
        val numbers = tileNumbers(
            SparkPeriod.DAYS_7,
            ticker(changePct24h = 6.52, open24h = 100.0),
            spark(first = 100.0, last = 90.0),
        )
        assertEquals(-10.0, numbers.changePct!!, 1e-9)
    }

    @Test
    fun `a zero base never divides`() {
        assertNull(tileNumbers(SparkPeriod.HOURS_24, ticker(open24h = 0.0), null).changePct)
        assertNull(tileNumbers(SparkPeriod.DAYS_30, null, spark(first = 0.0)).changePct)
    }

    // ── absolute change ──────────────────────────────────────────────────────

    @Test
    fun `24h absolute change uses the open price`() {
        val numbers = tileNumbers(SparkPeriod.HOURS_24, ticker(last = 2785.05, open24h = 2783.95), null)
        assertEquals(1.1, numbers.absChange!!, 1e-9)
    }

    @Test
    fun `24h absolute change reconstructs the open from the percentage`() {
        val numbers = tileNumbers(SparkPeriod.HOURS_24, ticker(last = 106.0, changePct24h = 6.0), null)
        assertEquals(6.0, numbers.absChange!!, 1e-9)
    }

    @Test
    fun `24h absolute change falls back to the window`() {
        val numbers = tileNumbers(SparkPeriod.HOURS_24, ticker(last = 110.0), spark(first = 100.0))
        assertEquals(10.0, numbers.absChange!!, 1e-9)
    }

    @Test
    fun `other periods take the absolute change from the window`() {
        val numbers = tileNumbers(
            SparkPeriod.HOUR_1,
            ticker(last = 110.0, open24h = 50.0),
            spark(first = 100.0),
        )
        assertEquals(10.0, numbers.absChange!!, 1e-9)
    }

    @Test
    fun `absolute change is unknown without a price or a reference`() {
        assertNull(tileNumbers(SparkPeriod.HOURS_24, null, null).absChange)
        assertNull(tileNumbers(SparkPeriod.HOURS_24, ticker(), spark(first = null)).absChange)
        // -100 % would reconstruct an infinite open price.
        assertNull(tileNumbers(SparkPeriod.HOURS_24, ticker(changePct24h = -100.0), null).absChange)
    }

    // ── high / low / volume ──────────────────────────────────────────────────

    @Test
    fun `24h high low volume prefer the exchange statistic`() {
        val numbers = tileNumbers(
            SparkPeriod.HOURS_24,
            ticker(high24h = 39_323.5, low24h = 38_186.0, volumeBase24h = 713e6),
            spark(),
        )
        assertEquals(39_323.5, numbers.high!!, 1e-9)
        assertEquals(38_186.0, numbers.low!!, 1e-9)
        assertEquals(713e6, numbers.volume!!, 1e-9)
    }

    @Test
    fun `24h high low volume fall back to the window aggregates`() {
        val numbers = tileNumbers(SparkPeriod.HOURS_24, ticker(), spark())
        assertEquals(120.0, numbers.high!!, 1e-9)
        assertEquals(80.0, numbers.low!!, 1e-9)
        assertEquals(5_000.0, numbers.volume!!, 1e-9)
    }

    @Test
    fun `other periods ignore the 24h statistic`() {
        val numbers = tileNumbers(
            SparkPeriod.DAYS_7,
            ticker(high24h = 39_323.5, low24h = 38_186.0, volumeBase24h = 713e6),
            spark(),
        )
        assertEquals(120.0, numbers.high!!, 1e-9)
        assertEquals(80.0, numbers.low!!, 1e-9)
        assertEquals(5_000.0, numbers.volume!!, 1e-9)
    }

    // ── the absolute-change line ─────────────────────────────────────────────

    @Test
    fun `renders the absolute change line`() {
        assertEquals("+1.10 (0.04%)", absChangeText(1.1, 0.04, 2))
        assertEquals("-159.0 (0.41%)", absChangeText(-159.0, -0.41, 1))
        assertEquals("-132.87 (0.35%)", absChangeText(-132.87, -0.345, 2))
        assertEquals("+0.000301 (0.42%)", absChangeText(0.000301, 0.42, 6))
    }

    @Test
    fun `the percentage inside the brackets is always unsigned`() {
        assertEquals("+2.920 (2.73%)", absChangeText(2.92, 2.73, 3))
        assertEquals("-2.920 (2.73%)", absChangeText(-2.92, -2.73, 3))
        assertNull(absChangeText(0.0, 0.0, 2))
        assertNull(absChangeText(0.00000000002, 0.10, 10))
        assertNull(absChangeText(-0.00000000002, -0.10, 10))
    }

    @Test
    fun `the absolute change line is null when a half is missing`() {
        assertNull(absChangeText(null, 1.0, 2))
        assertNull(absChangeText(1.0, null, 2))
        assertNull(absChangeText(1.0, Double.NaN, 2))
        assertNull(absChangeText(Double.NaN, 1.0, 2))
    }

    // ── the live last point ──────────────────────────────────────────────────

    @Test
    fun `the last point follows the live price`() {
        val moved = spark().withLast(130.0)
        assertEquals(130f, moved.points.last(), 0f)
        assertEquals(130.0, moved.lastClose!!, 1e-9)
        assertEquals(130.0, moved.high!!, 1e-9)
        assertEquals(80.0, moved.low!!, 1e-9)
        assertEquals(90.0, moved.firstClose!!, 1e-9)
        assertEquals(5_000.0, moved.volume!!, 1e-9)
    }

    @Test
    fun `a live price inside the window leaves the high and low alone`() {
        val moved = spark().withLast(105.0)
        assertEquals(120.0, moved.high!!, 1e-9)
        assertEquals(80.0, moved.low!!, 1e-9)
    }

    @Test
    fun `a live price under the window pulls the low down to it`() {
        val moved = spark().withLast(70.0)
        assertEquals(70.0, moved.low!!, 1e-9)
        assertEquals(120.0, moved.high!!, 1e-9)
    }

    @Test
    fun `a window with nothing to move is returned untouched`() {
        val window = spark()
        assertSame(window, window.withLast(null))
        assertSame(window, window.withLast(110.0))
    }

    @Test
    fun `an empty window is not given a last point`() {
        assertSame(Sparkline.EMPTY, Sparkline.EMPTY.withLast(100.0))
    }

    @Test
    fun `a period other than 24h measures its change against the live price`() {
        val numbers = tileNumbers(SparkPeriod.DAYS_7, ticker(last = 130.0), spark().withLast(130.0))
        assertEquals((130.0 - 90.0) / 90.0 * 100.0, numbers.changePct!!, 1e-9)
    }

    // ── what counts as a redraw ──────────────────────────────────────────────

    @Test
    fun `only the numbers a tile draws make a quote a redraw`() {
        val shown = ticker(
            open24h = 100.0,
            high24h = 120.0,
            low24h = 80.0,
            volumeBase24h = 10.0,
            changePct24h = 1.0,
        )
        // The fields a tile never prints, which most ticks are made of.
        val invisible = shown.copy(timestamp = 9_000L, bid = 1.0, ask = 2.0, volumeQuote24h = 3.0)
        assertFalse(redrawsTile(shown, invisible))
        assertTrue(redrawsTile(shown, shown.copy(last = 101.0)))
        assertTrue(redrawsTile(shown, shown.copy(changePct24h = 2.0)))
        assertTrue(redrawsTile(shown, shown.copy(open24h = 101.0)))
        assertTrue(redrawsTile(shown, shown.copy(high24h = 121.0)))
        assertTrue(redrawsTile(shown, shown.copy(low24h = 79.0)))
        assertTrue(redrawsTile(shown, shown.copy(volumeBase24h = 11.0)))
    }

    @Test
    fun `a window rewritten with the same candles is not a redraw`() {
        val shown = spark()
        assertFalse(redrawsTile(shown, shown.copy(updatedAt = 9_000L)))
        assertTrue(redrawsTile(shown, shown.copy(points = floatArrayOf(90f, 100f, 111f))))
        assertTrue(redrawsTile(shown, spark(first = 91.0)))
        assertTrue(redrawsTile(shown, spark(last = 111.0)))
        assertTrue(redrawsTile(shown, spark(high = 121.0)))
        assertTrue(redrawsTile(shown, spark(low = 79.0)))
        assertTrue(redrawsTile(shown, spark(volume = 6_000.0)))
        assertTrue(redrawsTile(shown, spark(priceBasis = PriceBasis.INDEX)))
    }

    // ── indicative TradFi index pricing ──────────────────────────────────────

    @Test
    fun `indicative 24h without index sparkline keeps absChange and changePct on Last when indexPrice is below open24h`() {
        // Reproduces EUR/USD bug: indexPrice < open24h < last previously yielded "-0.0001 (0.08%)" in green.
        val tick = ticker(
            last = 1.1582,
            open24h = 1.1573,
            high24h = 1.1600,
            low24h = 1.1560,
            volumeBase24h = 12_000.0,
            changePct24h = 0.08,
            indexPrice = 1.1572,
        )
        val numbers = tileNumbers(
            period = SparkPeriod.HOURS_24,
            ticker = tick,
            spark = null,
            priceOverride = tick.indexPrice,
            indicativeIndex = true,
        )

        assertEquals(1.1572, numbers.price!!, 1e-9)
        assertEquals(0.08, numbers.changePct!!, 1e-9)
        assertEquals(0.0009, numbers.absChange!!, 1e-9)
        assertTrue(numbers.changePct > 0.0 && numbers.absChange > 0.0)
        assertEquals("+0.0009 (0.08%)", absChangeText(numbers.absChange, numbers.changePct, 4))
    }

    @Test
    fun `indicative 24h without index sparkline keeps absChange and changePct on Last when last is below open24h`() {
        val tick = ticker(
            last = 99.0,
            open24h = 100.0,
            changePct24h = -1.0,
            indexPrice = 101.0,
        )
        val numbers = tileNumbers(
            period = SparkPeriod.HOURS_24,
            ticker = tick,
            spark = null,
            priceOverride = tick.indexPrice,
            indicativeIndex = true,
        )

        assertEquals(101.0, numbers.price!!, 1e-9)
        assertEquals(-1.0, numbers.changePct!!, 1e-9)
        assertEquals(-1.0, numbers.absChange!!, 1e-9)
        assertEquals("-1.00 (1.00%)", absChangeText(numbers.absChange, numbers.changePct, 2))
    }

    @Test
    fun `indicative 24h openChange and percentage reconstruction always use ticker last, never indexPrice`() {
        val noPct = ticker(last = 1.1582, open24h = 1.1573, indexPrice = 1.1572)
        val fromOpen = tileNumbers(
            period = SparkPeriod.HOURS_24,
            ticker = noPct,
            spark = null,
            priceOverride = noPct.indexPrice,
            indicativeIndex = true,
        )
        assertEquals((1.1582 - 1.1573) / 1.1573 * 100.0, fromOpen.changePct!!, 1e-9)
        assertEquals(1.1582 - 1.1573, fromOpen.absChange!!, 1e-9)

        val noOpen = ticker(last = 20_000.0, changePct24h = 0.08, indexPrice = 20_500.0)
        val reconstructed = tileNumbers(
            period = SparkPeriod.HOURS_24,
            ticker = noOpen,
            spark = null,
            priceOverride = noOpen.indexPrice,
            indicativeIndex = true,
        )
        val expectedAbs = 20_000.0 - 20_000.0 / 1.0008
        assertEquals(expectedAbs, reconstructed.absChange!!, 1e-9)
        assertEquals(0.08, reconstructed.changePct!!, 1e-9)
    }

    @Test
    fun `verified index 24h sparkline supplies changePct, absChange, high and low while keeping contract volume`() {
        val tick = ticker(
            last = 140.0,
            open24h = 139.0,
            high24h = 141.0,
            low24h = 138.0,
            volumeBase24h = 500_000.0,
            changePct24h = 0.72,
            indexPrice = 142.5,
        )
        val indexSpark = Sparkline(
            points = floatArrayOf(141f, 141.5f, 142f),
            firstClose = 141.0,
            lastClose = 142.0,
            high = 142.2,
            low = 140.5,
            volume = 0.0,
            updatedAt = 1L,
            history = HistoryState.VERIFIED,
            priceBasis = PriceBasis.INDEX,
        ).withLast(tick.indexPrice)

        val numbers = tileNumbers(
            period = SparkPeriod.HOURS_24,
            ticker = tick,
            spark = indexSpark,
            priceOverride = tick.indexPrice,
            indicativeIndex = true,
        )

        assertEquals(142.5, numbers.price!!, 1e-9)
        assertEquals((142.5 - 141.0) / 141.0 * 100.0, numbers.changePct!!, 1e-9)
        assertEquals(1.5, numbers.absChange!!, 1e-9)
        assertEquals(142.5, numbers.high!!, 1e-9)
        assertEquals(140.5, numbers.low!!, 1e-9)
        assertTrue(numbers.low <= numbers.price && numbers.price <= numbers.high)
        assertEquals(500_000.0, numbers.volume!!, 1e-9)
    }

    @Test
    fun `verified index non-24h sparkline clears volume and uses index history`() {
        val tick = ticker(last = 140.0, volumeBase24h = 500_000.0, indexPrice = 142.5)
        val indexSpark = Sparkline(
            points = floatArrayOf(145f, 143f, 142f),
            firstClose = 145.0,
            lastClose = 142.0,
            high = 146.0,
            low = 141.0,
            volume = 0.0,
            updatedAt = 1L,
            history = HistoryState.VERIFIED,
            priceBasis = PriceBasis.INDEX,
        ).withLast(tick.indexPrice)

        val numbers = tileNumbers(
            period = SparkPeriod.DAYS_7,
            ticker = tick,
            spark = indexSpark,
            priceOverride = tick.indexPrice,
            indicativeIndex = true,
        )

        assertEquals((142.5 - 145.0) / 145.0 * 100.0, numbers.changePct!!, 1e-9)
        assertEquals(-2.5, numbers.absChange!!, 1e-9)
        assertEquals(146.0, numbers.high!!, 1e-9)
        assertEquals(141.0, numbers.low!!, 1e-9)
        assertNull(numbers.volume)
    }

    @Test
    fun `unverified index sparkline falls back cleanly to Last 24h stats`() {
        val tick = ticker(
            last = 1.1582,
            open24h = 1.1573,
            high24h = 1.1600,
            low24h = 1.1560,
            volumeBase24h = 12_000.0,
            changePct24h = 0.08,
            indexPrice = 1.1572,
        )
        val cachedIndex = spark(
            first = 1.1500,
            last = 1.1572,
            high = 1.1580,
            low = 1.1490,
            volume = 0.0,
            history = HistoryState.CACHED,
            priceBasis = PriceBasis.INDEX,
        )

        val numbers = tileNumbers(
            period = SparkPeriod.HOURS_24,
            ticker = tick,
            spark = cachedIndex,
            priceOverride = tick.indexPrice,
            indicativeIndex = true,
        )

        assertEquals(1.1572, numbers.price!!, 1e-9)
        assertEquals(0.08, numbers.changePct!!, 1e-9)
        assertEquals(0.0009, numbers.absChange!!, 1e-9)
        assertEquals(1.1600, numbers.high!!, 1e-9)
        assertEquals(1.1560, numbers.low!!, 1e-9)
    }

    @Test
    fun `non-24h period with Last sparkline on indicative pair keeps absChange and changePct on the Last window`() {
        val tick = ticker(last = 100.0, indexPrice = 105.0)
        val lastSpark = Sparkline(
            points = floatArrayOf(102f, 101f, 100.5f),
            firstClose = 102.0,
            lastClose = 100.5,
            high = 103.0,
            low = 99.5,
            volume = 900.0,
            updatedAt = 1L,
            history = HistoryState.VERIFIED,
            priceBasis = PriceBasis.LAST,
        ).withLast(tick.last)

        val numbers = tileNumbers(
            period = SparkPeriod.DAYS_7,
            ticker = tick,
            spark = lastSpark,
            priceOverride = tick.indexPrice,
            indicativeIndex = true,
        )

        assertEquals(105.0, numbers.price!!, 1e-9)
        assertEquals((100.0 - 102.0) / 102.0 * 100.0, numbers.changePct!!, 1e-9)
        assertEquals(-2.0, numbers.absChange!!, 1e-9)
        assertEquals("-2.00 (1.96%)", absChangeText(numbers.absChange, numbers.changePct, 2))
    }

    @Test
    fun `verified non-forming index sparkline anchors changePct, absChange, high and low to displayed indexPrice`() {
        val highTick = ticker(
            last = 140.0,
            volumeBase24h = 500_000.0,
            changePct24h = -0.5,
            indexPrice = 143.0,
        )
        val closedBarSpark = Sparkline(
            points = floatArrayOf(140f, 140.5f, 141f),
            firstClose = 140.0,
            lastClose = 141.0,
            high = 141.5,
            low = 139.0,
            volume = null,
            updatedAt = 1L,
            history = HistoryState.VERIFIED,
            forming = false,
            priceBasis = PriceBasis.INDEX,
        ).withLast(highTick.indexPrice) // no-op when forming == false

        val highNumbers = tileNumbers(
            period = SparkPeriod.HOURS_24,
            ticker = highTick,
            spark = closedBarSpark,
            priceOverride = highTick.indexPrice,
            indicativeIndex = true,
        )
        val expectedHighPct = (143.0 - 140.0) / 140.0 * 100.0
        assertEquals(143.0, highNumbers.price!!, 1e-9)
        assertEquals(expectedHighPct, highNumbers.changePct!!, 1e-9)
        assertEquals(
            expectedHighPct,
            changePct(SparkPeriod.HOURS_24, highTick, closedBarSpark, highTick.indexPrice, indicativeIndex = true)!!,
            1e-9,
        )
        assertEquals(3.0, highNumbers.absChange!!, 1e-9)
        assertEquals(143.0, highNumbers.high!!, 1e-9)
        assertEquals(139.0, highNumbers.low!!, 1e-9)
        assertTrue(highNumbers.low <= highNumbers.price && highNumbers.price <= highNumbers.high)
        assertEquals(500_000.0, highNumbers.volume!!, 1e-9)

        // Also clamp low when displayed indexPrice falls below the last closed bar's low.
        val lowTick = highTick.copy(indexPrice = 138.0)
        val lowNumbers = tileNumbers(
            period = SparkPeriod.HOURS_24,
            ticker = lowTick,
            spark = closedBarSpark,
            priceOverride = lowTick.indexPrice,
            indicativeIndex = true,
        )
        assertEquals(138.0, lowNumbers.price!!, 1e-9)
        assertEquals((138.0 - 140.0) / 140.0 * 100.0, lowNumbers.changePct!!, 1e-9)
        assertEquals(-2.0, lowNumbers.absChange!!, 1e-9)
        assertEquals(141.5, lowNumbers.high!!, 1e-9)
        assertEquals(138.0, lowNumbers.low!!, 1e-9)
        assertTrue(lowNumbers.low <= lowNumbers.price && lowNumbers.price <= lowNumbers.high)
    }
}
