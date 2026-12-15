package com.neatcode.tabgreater.core.exchange.binance

import com.neatcode.tabgreater.core.model.BinanceFuturesMetrics
import com.neatcode.tabgreater.core.model.BinanceFuturesPrice
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.flow.Flow

/** Additional public market data for Binance USDⓈ-M perpetual charts. */
interface BinanceFuturesData {
    /** A cold stream of independent price and open interest updates. Inspect timestamps for freshness. */
    fun watchFuturesMetrics(market: Market): Flow<BinanceFuturesMetrics>

    /** Historical price-only bars, oldest first, with exclusive epoch-millis [endTime]. */
    suspend fun fetchFuturesPriceCandles(
        market: Market,
        source: BinanceFuturesPrice,
        timeframe: Timeframe,
        endTime: Long? = null,
        limit: Int,
    ): List<Candle>

    /** Live price-only bars. The Candle volume field is zero because these series have no trade volume. */
    fun watchFuturesPriceCandles(market: Market, source: BinanceFuturesPrice, timeframe: Timeframe): Flow<Candle>

    /** Samples from the most recent month, with native periods clamped to 5m–1d and exclusive [endTime]. */
    suspend fun fetchInterestDay(market: Market, timeframe: Timeframe, before: Long): List<BinanceOpenInterest> = emptyList()

    suspend fun fetchOpenInterestHistory(
        market: Market,
        timeframe: Timeframe,
        endTime: Long? = null,
        limit: Int,
    ): List<BinanceOpenInterest>
}
