package com.neatcode.tabgreater.core.live

import com.neatcode.tabgreater.core.model.*
import org.junit.Assert.*
import org.junit.Test

class MarketStateTest {
    private val ticker = Ticker(MarketKey("binance:BTC/EUR"), 100.0, timestamp = Long.MAX_VALUE)
    @Test fun `disk timestamps never prove freshness even when in the future`() {
        assertEquals(PriceFreshness.CACHED, MarketState(ticker).aged(0).freshness)
    }
    @Test fun `freshness expires at ten minutes using receipt rather than exchange time`() {
        val state = MarketState(ticker, confirmedAtElapsedMs = 5_000)
        assertEquals(PriceFreshness.CURRENT, state.aged(604_999).freshness)
        assertEquals(PriceFreshness.OLD, state.aged(605_000).freshness)
    }
    @Test fun `missing data remains missing`() {
        assertEquals(PriceFreshness.MISSING, MarketState().aged(0).freshness)
    }

    @Test fun `daily indices age from the sample and reading the same snapshot cannot renew it`() {
        val day = MarketIndex.DAY_MS
        val sample = Ticker(MarketIndex.BTC_D.key, 51.0, timestamp = day)
        assertEquals(PriceFreshness.CACHED, MarketState(sample).aged(50L).freshness)
        val received = MarketState(sample, confirmedAtElapsedMs = 20L, confirmedAtEpochMs = day)
        assertEquals(PriceFreshness.CURRENT, received.aged(day + 19L).freshness)
        assertEquals(PriceFreshness.OLD, received.aged(day + 20L).freshness)
        val almostExpired = received.copy(confirmedAtEpochMs = 2L * day - 500L)
        assertEquals(PriceFreshness.CURRENT, almostExpired.aged(519L).freshness)
        assertEquals(PriceFreshness.OLD, almostExpired.aged(520L).freshness)
        assertEquals(PriceFreshness.OLD, received.copy(confirmedAtEpochMs = 3L * day).aged(20L).freshness)
        // Slight backward clock skew stays CURRENT; extreme future timestamps still age to OLD.
        assertEquals(PriceFreshness.CURRENT, received.copy(confirmedAtEpochMs = day - 1L).aged(20L).freshness)
        assertEquals(
            PriceFreshness.OLD,
            received.copy(confirmedAtEpochMs = day - MarketState.CLOCK_SKEW_TOLERANCE_MS - 1L).aged(20L).freshness,
        )
    }

    @Test fun `TradFi session reports MARKET_CLOSED when transport is fresh but last execution is old`() {
        val weekendTrade = Ticker(MarketKey("gate:PERP_AAPL/USDT"), 215.0, timestamp = 1_000_000L)
        val state = MarketState(
            ticker = weekendTrade,
            confirmedAtElapsedMs = 10_000L,
            confirmedAtEpochMs = 1_000_000L + 2L * 3_600_000L, // 2h after Friday close
            tradingSchedule = MarketHours.TRADFI_SESSION,
        )
        assertEquals(PriceFreshness.MARKET_CLOSED, state.aged(15_000L).freshness)
        // If transport itself goes stale (>10m since last confirmed receipt), it falls back to OLD.
        assertEquals(PriceFreshness.OLD, state.aged(10_000L + MarketState.STALE_AFTER_MS).freshness)
    }

    @Test fun `repeated last price from a paused market stays old even with a current stream timestamp`() {
        val quote = Ticker(MarketKey("hyperliquid:PERP_BTC/USD"), 101.0, timestamp = 2_000L,
            tradingPaused = true, confirmsPrice = false)
        val state = MarketState(quote, confirmedAtElapsedMs = 20L, confirmedAtEpochMs = 2_000L)
        assertEquals(PriceFreshness.OLD, state.aged(21L).freshness)
    }

    @Test fun `reading an old Hyperliquid execution does not make its price fresh`() {
        val oldTrade = Ticker(MarketKey("hyperliquid:PERP_BTC/USD"), 75.0, timestamp = 1_000_000L)
        val received = MarketState(oldTrade, confirmedAtElapsedMs = 8_000L, confirmedAtEpochMs = 1_590_000L)
        assertEquals(PriceFreshness.CURRENT, received.aged(8_000L).freshness)
        assertEquals(PriceFreshness.OLD, received.aged(18_000L).freshness)
        assertEquals(PriceFreshness.OLD, received.copy(confirmedAtEpochMs = 1_700_000L).aged(8_000L).freshness)
    }
}
