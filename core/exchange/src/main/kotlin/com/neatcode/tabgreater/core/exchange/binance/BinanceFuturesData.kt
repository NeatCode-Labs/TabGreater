package com.neatcode.tabgreater.core.exchange.binance

import com.neatcode.tabgreater.core.exchange.DerivativesData
import com.neatcode.tabgreater.core.model.BinanceFuturesMetrics
import com.neatcode.tabgreater.core.model.BinanceFuturesPrice
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.flow.Flow

/**
 * Additional public market data for Binance USDⓈ-M perpetual charts.
 * Extends [DerivativesData] while keeping the legacy [BinanceFuturesPrice] methods compatible.
 */
interface BinanceFuturesData : DerivativesData {
    /** A cold stream of independent price and open interest updates. Inspect timestamps for freshness. */
    fun watchFuturesMetrics(market: Market): Flow<BinanceFuturesMetrics>

    override fun watchMetrics(market: Market): Flow<BinanceFuturesMetrics> = watchFuturesMetrics(market)

    /** Historical price-only bars, oldest first, with exclusive epoch-millis [endTime]. */
    suspend fun fetchFuturesPriceCandles(
        market: Market,
        source: BinanceFuturesPrice,
        timeframe: Timeframe,
        endTime: Long? = null,
        limit: Int,
    ): List<Candle>

    override suspend fun fetchPriceCandles(
        market: Market,
        source: PriceBasis,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> = when (source) {
        PriceBasis.MARK -> fetchFuturesPriceCandles(market, BinanceFuturesPrice.MARK, timeframe, endTime, limit)
        PriceBasis.INDEX -> fetchFuturesPriceCandles(market, BinanceFuturesPrice.INDEX, timeframe, endTime, limit)
        PriceBasis.LAST -> error("LAST candles should be fetched via ExchangeAdapter.fetchOHLCV or overridden")
    }

    /** Live price-only bars. The Candle volume field is zero because these series have no trade volume. */
    fun watchFuturesPriceCandles(market: Market, source: BinanceFuturesPrice, timeframe: Timeframe): Flow<Candle>

    override fun watchPriceCandles(market: Market, source: PriceBasis, timeframe: Timeframe): Flow<Candle> =
        when (source) {
            PriceBasis.MARK -> watchFuturesPriceCandles(market, BinanceFuturesPrice.MARK, timeframe)
            PriceBasis.INDEX -> watchFuturesPriceCandles(market, BinanceFuturesPrice.INDEX, timeframe)
            PriceBasis.LAST -> error("LAST candles should be streamed via ExchangeAdapter.watchKlines or overridden")
        }

    /** Samples from the most recent month, with native periods clamped to 5m–1d and exclusive [endTime]. */
    suspend fun fetchInterestDay(market: Market, timeframe: Timeframe, before: Long): List<BinanceOpenInterest> = emptyList()

    override suspend fun fetchOpenInterestHistory(
        market: Market,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<BinanceOpenInterest>
}
