package com.neatcode.tabgreater.core.exchange

import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.flow.Flow

/**
 * One implementation per exchange. All symbol normalisation lives behind this
 * interface: callers only ever see [com.neatcode.tabgreater.core.model.MarketKey].
 */
interface ExchangeAdapter {
    val id: ExchangeId

    /** Every active spot market with its native symbol and price precision. */
    suspend fun listMarkets(): List<Market>

    /**
     * Catalogue plus a completeness signal for sources whose product subcatalogues are fetched
     * separately. Repositories must not prune stored rows from an incomplete snapshot.
     */
    suspend fun listMarketSnapshot(): MarketSnapshot = MarketSnapshot(listMarkets())

    /** One-shot 24 h ticker snapshot for the given markets. */
    suspend fun fetchTickers(markets: List<Market>): List<Ticker>

    /** Detailed refresh outcome, including omissions and per-market failures. */
    suspend fun fetchTickerBatch(markets: List<Market>): TickerBatch = tickerBatch(markets) { fetchTickers(markets) }

    /**
     * Historical bars, oldest first. [endTime] is an exclusive upper bound in epoch millis
     * (`null` = now). Implementations clamp [limit] to the exchange maximum.
     */
    suspend fun fetchOHLCV(market: Market, timeframe: Timeframe, endTime: Long? = null, limit: Int): List<Candle>

    /** Chart-only paging. Sparks and live updates must never start a historical archive download. */
    suspend fun fetchChartPage(market: Market, timeframe: Timeframe, endTime: Long?, limit: Int): CandlePage =
        CandlePage(fetchOHLCV(market, timeframe, endTime, limit))

    /** Open an intraday chart ending on a particular UTC date, including days in the live window. */
    suspend fun fetchChartWindow(
        market: Market, timeframe: Timeframe, before: Long, limit: Int, download: ChartDownload? = null,
    ): CandlePage = fetchChartPage(market, timeframe, before, limit)

    /**
     * Live ticker updates for the given markets. Cold flow: subscribing opens/reuses the
     * exchange WebSocket (or polling fallback when an exchange has no stream); cancelling releases
     * the subscription.
     */
    fun watchTickers(markets: List<Market>): Flow<Ticker>

    /** Live (forming + closed) bars for one market. */
    fun watchKlines(market: Market, timeframe: Timeframe): Flow<Candle>

    /** Timeframes the exchange serves natively; others are aggregated client-side. */
    val nativeTimeframes: Set<Timeframe>
}

/** Only a user-initiated visit to a date may authorize a large download. */
interface ChartDownload {
    suspend fun confirm(networkBytes: Int, cacheBytes: Int): Boolean
    fun progress(received: Int, total: Int)
}

/** A provider may know a hard boundary even when its last page is full. */
data class CandlePage(
    val candles: List<Candle>,
    val canLoadOlder: Boolean = true,
    /** Exclusive upper bound of a separate archive if a gap prevents prepending it. */
    val earlierEnd: Long? = null,
)

data class MarketSnapshot(val markets: List<Market>, val isComplete: Boolean = true)

/** Thrown when the exchange refuses service for this region (e.g. Binance HTTP 451). */
class ExchangeUnavailableException(val exchange: ExchangeId, message: String) : Exception(message)

/** Thrown for non-2xx responses that are not regional blocks. */
class ExchangeHttpException(
    val exchange: ExchangeId,
    val code: Int,
    message: String,
    val kind: ExchangeFailureKind = httpFailureKind(code),
    var retryAfterMs: Long? = null,
) : Exception(message)
