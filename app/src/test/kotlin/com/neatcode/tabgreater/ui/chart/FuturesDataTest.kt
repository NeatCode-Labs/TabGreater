package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.exchange.binance.BinanceFuturesData
import com.neatcode.tabgreater.core.model.BinanceFuturesMetrics
import com.neatcode.tabgreater.core.model.BinanceFuturesPrice
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.feature.chart.IndicatorCatalogue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuturesDataTest {
    private val now = 1_798_000_000_000L
    private val perp = Market(MarketKey("binance:PERP_BTC/USDT"), "BTCUSDT", 1,
        instrumentKind = InstrumentKind.PERPETUAL, underlying = "BTC", displayName = "BTC/USDT.P")

    @Test fun `only active Binance perpetuals expose the panel`() {
        assertTrue(perp.isBinancePerpetual)
        assertFalse(perp.copy(active = false).isBinancePerpetual)
        assertFalse(perp.copy(instrumentKind = InstrumentKind.SPOT).isBinancePerpetual)
        assertFalse(perp.copy(key = MarketKey("hyperliquid:BTC/USDC")).isBinancePerpetual)
        assertTrue(perp.supportsDerivatives)
        assertTrue(perp.copy(key = MarketKey("gate:PERP_EUR/USD")).supportsDerivatives)
        assertFalse(perp.copy(key = MarketKey("hyperliquid:NVDA/USDC")).supportsDerivatives)
        assertEquals(perp.displayName, perp.key.fallbackLabel)
        assertEquals(perp.key.pair, "PERP_BTC/USDT")
        assertEquals(listOf("VOL", "OBV"), IndicatorCatalogue.entries.filter { it.requiresTrades }.map { it.name })
    }

    @Test fun `interest pages only when the chart reaches older bars and never crosses the rolling limit`() = runTest {
        val source = Interest()
        val oldest = MutableStateFlow<Long?>(now - 450 * Timeframe.H1.millis)
        val rows = observeInterestHistory(source, perp, Timeframe.H1, oldest, clock = { now }).first()
        assertEquals(500, rows.size)
        assertEquals(1, source.requests.size)
        source.requests.clear()
        oldest.value = now - 4 * 365 * Timeframe.D1.millis
        val pages = observeInterestHistory(source, perp, Timeframe.H1, oldest, clock = { now }).take(2).toList()
        assertEquals(720, pages.last().size)
        assertTrue(pages.last().zipWithNext().all { (a, b) -> b.timestamp - a.timestamp == Timeframe.H1.millis })
        assertEquals(listOf(null, pages.first().first().timestamp), source.requests)
    }

    @Test fun `a historical day only asks for one archive and never mixes in live data`() = runTest {
        val source = Interest()
        val before = now - 90 * Timeframe.D1.millis
        val rows = observeInterestHistory(source, perp, Timeframe.M5, flowOf(now), before) { now }.toList()
        assertEquals(before - Timeframe.M5.millis, rows.single().single().timestamp)
        assertTrue(source.requests.isEmpty())
        assertEquals(listOf(before), source.days)
    }

    private inner class Interest : BinanceFuturesData {
        val requests = mutableListOf<Long?>()
        val days = mutableListOf<Long>()
        override fun watchFuturesMetrics(market: Market) = emptyFlow<BinanceFuturesMetrics>()
        override fun watchFuturesPriceCandles(market: Market, source: BinanceFuturesPrice, timeframe: Timeframe) = emptyFlow<Candle>()
        override suspend fun fetchFuturesPriceCandles(
            market: Market, source: BinanceFuturesPrice, timeframe: Timeframe, endTime: Long?, limit: Int,
        ) = emptyList<Candle>()
        override suspend fun fetchOpenInterestHistory(market: Market, timeframe: Timeframe, endTime: Long?, limit: Int):
            List<BinanceOpenInterest> {
            requests += endTime
            return (limit downTo 1).map { BinanceOpenInterest((endTime ?: now) - it * timeframe.millis, 10.0) }
        }
        override suspend fun fetchInterestDay(market: Market, timeframe: Timeframe, before: Long): List<BinanceOpenInterest> {
            days += before
            return listOf(BinanceOpenInterest(before - timeframe.millis, 12.0))
        }
    }

    @Test fun `funding formatting preserves the sign precision and next settlement`() {
        assertEquals("+0.01%", fundingPercent(0.0001))
        assertEquals("-0.000017%", fundingPercent(-0.00000017))
        assertEquals("0%", fundingPercent(0.0))
        assertEquals(PriceFormat.NO_VALUE, fundingPercent(Double.NaN))
        assertEquals("08:00:00", fundingTime(now + 28_800_000L, now))
        assertEquals("00:00:01", fundingTime(now + 20L, now))
        assertEquals(PriceFormat.NO_VALUE, fundingTime(now, now))
        assertEquals(PriceFormat.NO_VALUE, fundingTime(null, now))
    }

    @Test fun `stale prices funding and interest expire independently`() {
        val sample = BinanceOpenInterest(now - 12_000, 24.0)
        val data = BinanceFuturesMetrics(45.0, 46.0, .0001, now + 2000, now, sample)
        assertEquals(data, data.freshAt(now))
        assertEquals(BinanceFuturesMetrics(openInterest = sample), data.freshAt(now + 31_000))
        assertEquals(BinanceFuturesMetrics(), data.freshAt(now + 95_000))
        assertNull(data.copy(openInterest = sample.copy(timestamp = now - 100_000)).freshAt(now).openInterest)
        assertEquals("1.234M", compactInterest(1_234_000.0))
        assertEquals("1.235B", compactInterest(1_234_567_890.0))
    }

    @Test fun `current interest cannot invent history or append a duplicate or older timestamp`() {
        val sample = BinanceOpenInterest(now, 60.0)
        val history = listOf(sample.copy(timestamp = now - 300_000), sample)
        assertTrue(interestSeries(null, sample).isEmpty())
        assertEquals(history, interestSeries(history, null))
        assertEquals(history, interestSeries(history, sample.copy(timestamp = now - 1)))
        val revised = interestSeries(history, sample.copy(quantity = 90.0))
        assertEquals(2, revised.size)
        assertEquals(90.0, revised.last().quantity, 0.0)
        val fresh = sample.copy(timestamp = now + 1000)
        assertEquals(history + fresh, interestSeries(history, fresh))
    }
}
