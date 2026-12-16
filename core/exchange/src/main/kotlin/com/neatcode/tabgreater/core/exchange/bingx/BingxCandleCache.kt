package com.neatcode.tabgreater.core.exchange.bingx

import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe

/** Private, bounded cache shared by the chart and the watchlist. No tickers or account data. */
interface BingxCandleCache {
    suspend fun read(key: MarketKey, timeframe: Timeframe): List<Candle>
    suspend fun write(key: MarketKey, timeframe: Timeframe, bars: List<Candle>)

    /** Persist the venue-wide Retry-After across Android process restarts. */
    suspend fun retryAt(): Long = 0
    suspend fun deferUntil(timestamp: Long) = Unit

    /** Published opening times only. Never persist an estimated retry as a trading session. */
    suspend fun reopenings(after: Long): Map<MarketKey, Long> = emptyMap()
    suspend fun saveReopening(key: MarketKey, at: Long) = Unit

    companion object {
        const val MAX_BARS = 1_440
    }
}
