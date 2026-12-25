package com.neatcode.tabgreater.core.exchange

import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.DerivativesMetrics
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.flow.Flow

/**
 * Multi-venue public derivative market data (mark/index price series, funding, open interest),
 * implemented by both Binance USDⓈ-M Futures and Gate.io USDT Futures.
 */
interface DerivativesData {
    /** A cold stream of independent price and open interest updates. Inspect timestamps for freshness. */
    fun watchMetrics(market: Market): Flow<DerivativesMetrics>

    /** Historical bars for the requested [source] basis, oldest first, with exclusive epoch-millis [endTime]. */
    suspend fun fetchPriceCandles(
        market: Market,
        source: PriceBasis,
        timeframe: Timeframe,
        endTime: Long? = null,
        limit: Int,
    ): List<Candle>

    /** Live bars for the requested [source] basis. Volume is zero for [PriceBasis.MARK] and [PriceBasis.INDEX]. */
    fun watchPriceCandles(market: Market, source: PriceBasis, timeframe: Timeframe): Flow<Candle>

    suspend fun fetchOpenInterestHistory(
        market: Market,
        timeframe: Timeframe,
        endTime: Long? = null,
        limit: Int,
    ): List<BinanceOpenInterest> = emptyList()
}
