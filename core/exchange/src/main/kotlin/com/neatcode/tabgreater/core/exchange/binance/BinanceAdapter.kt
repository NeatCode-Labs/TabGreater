package com.neatcode.tabgreater.core.exchange.binance

import com.neatcode.tabgreater.core.exchange.CandlePage
import com.neatcode.tabgreater.core.exchange.ExchangeAdapter
import com.neatcode.tabgreater.core.exchange.MarketSnapshot
import com.neatcode.tabgreater.core.exchange.TickerBatch
import com.neatcode.tabgreater.core.exchange.retryDelayMs
import com.neatcode.tabgreater.core.exchange.tickerBatch
import com.neatcode.tabgreater.core.model.BinanceFuturesMetrics
import com.neatcode.tabgreater.core.model.BinanceFuturesPrice
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.OkHttpClient

/** Public Binance Spot and USDⓈ-M perpetual data under one stable exchange id. */
class BinanceAdapter(
    client: OkHttpClient,
    scope: CoroutineScope,
    restBase: String = DEFAULT_REST_BASE,
    wsBase: String = DEFAULT_WS_BASE,
    private val logger: (String) -> Unit = {},
    // A custom spot fixture only serves the original spot API unless it also supplies a futures base.
    futuresRestBase: String? = DEFAULT_FUTURES_REST_BASE.takeIf { restBase == DEFAULT_REST_BASE },
    futuresWsBase: String = if (wsBase == DEFAULT_WS_BASE) DEFAULT_FUTURES_WS_BASE else wsBase,
    interestBase: String? = BinanceInterestArchive.BASE.takeIf { futuresRestBase == DEFAULT_FUTURES_REST_BASE },
    archiveBase: String? = BinanceArchives.BASE.takeIf { futuresRestBase == DEFAULT_FUTURES_REST_BASE },
) : ExchangeAdapter, BinanceFuturesData {
    override val id: ExchangeId = ExchangeId.BINANCE
    override val nativeTimeframes: Set<Timeframe> = Timeframe.entries.toSet()

    private val interestArchive = interestBase?.let { BinanceInterestArchive(client, it) }
    private val klineArchives = archiveBase?.let { BinanceArchives(client, it) }
    private val spotRest = BinanceRest(client, restBase, futures = false, logger)
    // Share the connection pool while keeping the two APIs' request-weight cooldowns independent.
    private val futuresRest = futuresRestBase?.let { BinanceRest(client.newBuilder().build(), it, futures = true, logger) }
    private val spotStreams = BinanceStreams(client, scope, wsBase.trimEnd('/') + "/stream", "binance-spot", logger)
    private val futuresMarketStreams = BinanceStreams(client, scope, futuresWsBase.trimEnd('/') + "/market/stream", "binance-futures-market", logger)
    private val futuresPublicStreams = BinanceStreams(client, scope, futuresWsBase.trimEnd('/') + "/public/stream", "binance-futures-public", logger)

    override suspend fun listMarkets(): List<Market> = listMarketSnapshot().markets

    override suspend fun listMarketSnapshot(): MarketSnapshot = coroutineScope {
        val futures = futuresRest ?: return@coroutineScope MarketSnapshot(spotRest.listMarkets())
        // A 200 response with no usable rows is not evidence that an entire venue disappeared.
        // Only a complete snapshot may archive cached markets from either side.
        val spot = async { binanceAttempt { spotRest.listMarkets().also { check(it.isNotEmpty()) { "Empty spot catalogue" } } } }
        val contracts = async { binanceAttempt { futures.listMarkets().also { check(it.isNotEmpty()) { "Empty futures catalogue" } } } }
        val spotResult = spot.await().onFailure { logger("binance: spot catalogue failed: ${it.message}") }
        val futuresResult = contracts.await().onFailure { logger("binance: futures catalogue failed: ${it.message}") }
        if (spotResult.isFailure && futuresResult.isFailure) spotResult.getOrThrow()
        MarketSnapshot(
            spotResult.getOrNull().orEmpty() + futuresResult.getOrNull().orEmpty(),
            isComplete = spotResult.isSuccess && futuresResult.isSuccess,
        )
    }

    override suspend fun fetchTickers(markets: List<Market>): List<Ticker> {
        val batch = fetchTickerBatch(markets)
        if (batch.values.isEmpty()) batch.failures.values.firstOrNull()?.let { throw it }
        return batch.values.values.toList()
    }

    override suspend fun fetchTickerBatch(markets: List<Market>): TickerBatch = coroutineScope {
        val (contracts, spots) = markets.distinctBy(Market::key).partition(Market::isBinanceFuture)
        if (contracts.isEmpty()) return@coroutineScope spotRest.fetchTickerBatch(spots)
        val spotTask = async { spotRest.fetchTickerBatch(spots) }
        val futuresTask = async {
            futuresRest?.fetchTickerBatch(contracts) ?: tickerBatch(contracts) { unavailableFutures() }
        }
        val spot = spotTask.await()
        val futures = futuresTask.await()
        TickerBatch(spot.values + futures.values, spot.failures + futures.failures, spot.missing + futures.missing)
    }

    override suspend fun fetchChartPage(
        market: Market, timeframe: Timeframe, endTime: Long?, limit: Int,
    ): CandlePage {
        val restRows = fetchOHLCV(market, timeframe, endTime, limit)
        if (restRows.isNotEmpty() || endTime == null || !market.isBinanceFuture) {
            return CandlePage(restRows)
        }
        return klineArchives?.before(market, PriceBasis.LAST, timeframe, endTime, limit) ?: CandlePage(emptyList(), false)
    }

    override suspend fun fetchOHLCV(market: Market, timeframe: Timeframe, endTime: Long?, limit: Int): List<Candle> =
        (if (market.isBinanceFuture) futuresRest ?: unavailableFutures() else spotRest)
            .candles(market, timeframe, endTime, limit)

    override fun watchTickers(markets: List<Market>): Flow<Ticker> = flow {
        if (markets.isEmpty()) awaitCancellation()
        val bySocket = linkedMapOf<BinanceStreams, MutableMap<String, Market>>()
        for (market in markets) {
            val marketSocket = if (market.isBinanceFuture) futuresMarketStreams else spotStreams
            val bookSocket = if (market.isBinanceFuture) futuresPublicStreams else spotStreams
            bySocket.getOrPut(marketSocket, ::linkedMapOf)[market.stream("miniTicker")] = market
            bySocket.getOrPut(bookSocket, ::linkedMapOf)[market.stream("bookTicker")] = market
            if (market.isBinanceFuture && market.tradingSchedule == MarketHours.TRADFI_SESSION) {
                bySocket.getOrPut(marketSocket, ::linkedMapOf)[market.stream("markPrice")] = market
            }
        }
        val latest = HashMap<MarketKey, Ticker>()
        val lastQuoteAt = HashMap<MarketKey, Long>()
        val earlyBooks = HashMap<MarketKey, Pair<Long, BookTickerEvent>>()
        val earlyMarkPrices = HashMap<MarketKey, Pair<Double?, Double?>>()
        bySocket.map { (socket, routes) ->
            socket.watch(routes.keys).map { (stream, data) -> TickerFrame(routes.getValue(stream), stream, data) }
        }.merge().collect { (market, stream, data) ->
            val ticker = when {
                stream.endsWith("@markPrice") -> {
                    val event = data.decodeOrNull<MarkPriceEvent>() ?: return@collect
                    val mark = event.markPrice.positivePrice()
                    val index = event.indexPrice.positivePrice()
                    if (mark == null && index == null) return@collect
                    earlyMarkPrices[market.key] = mark to index
                    val base = latest[market.key] ?: return@collect
                    base.copy(
                        markPrice = mark ?: base.markPrice,
                        indexPrice = index ?: base.indexPrice,
                        confirmsPrice = false,
                    )
                }
                stream.endsWith("@bookTicker") -> {
                    val now = System.nanoTime()
                    val previous = lastQuoteAt[market.key]
                    if (previous != null && now - previous < QUOTE_PUSH_INTERVAL_NS) return@collect
                    val quote = data.decodeOrNull<BookTickerEvent>() ?: return@collect
                    val base = latest[market.key]
                    if (base == null) {
                        // The two futures sockets can connect in either order. Never emit a book
                        // as a trade, but keep the most recent quote for the first mini ticker.
                        earlyBooks[market.key] = now to quote
                        return@collect
                    }
                    lastQuoteAt[market.key] = now
                    quote.applyTo(base, confirmsPrice = false)
                }
                else -> {
                    val event = data.decodeOrNull<MiniTickerEvent>() ?: return@collect
                    val now = System.nanoTime()
                    val previous = latest[market.key]?.takeIf {
                        now - (lastQuoteAt[market.key] ?: now) < QUOTE_TTL_NS
                    }
                    val trade = event.toTicker(market.key, previous) ?: return@collect
                    val marks = earlyMarkPrices[market.key]
                    val enriched = if (marks == null) trade else trade.copy(
                        markPrice = marks.first ?: trade.markPrice,
                        indexPrice = marks.second ?: trade.indexPrice,
                    )
                    val early = earlyBooks.remove(market.key)?.takeIf { now - it.first < QUOTE_TTL_NS }
                    if (early == null) enriched else {
                        lastQuoteAt[market.key] = early.first
                        early.second.applyTo(enriched, confirmsPrice = true)
                    }
                }
            }
            latest[market.key] = ticker
            emit(ticker)
        }
    }

    override fun watchKlines(market: Market, timeframe: Timeframe): Flow<Candle> {
        val socket = if (market.isBinanceFuture) futuresMarketStreams else spotStreams
        return socket.watch(setOf(market.stream("kline_${timeframe.id}"))).mapNotNull { (_, data) ->
            data.decodeOrNull<KlineEvent>()?.kline?.toCandle()
        }
    }

    override fun watchFuturesMetrics(market: Market): Flow<BinanceFuturesMetrics> = channelFlow {
        val rest = requireFutures(market)
        val state = MutableStateFlow(BinanceFuturesMetrics())
        fun updatePrices(update: BinanceFuturesMetrics) = state.update { previous ->
            if ((update.priceTimestamp ?: 0L) < (previous.priceTimestamp ?: 0L)) previous
            else update.copy(openInterest = previous.openInterest)
        }

        launch {
            futuresMarketStreams.watch(setOf(market.stream("markPrice"))).collect { (_, data) ->
                val event = data.decodeOrNull<MarkPriceEvent>() ?: return@collect
                futuresMetrics(event.markPrice, event.indexPrice, event.fundingRate, event.nextFundingTime, event.eventTime)
                    ?.let(::updatePrices)
            }
        }
        launch {
            while (true) {
                // REST seeds the header and falls back when the mark-price stream is delayed or disconnected.
                val age = System.currentTimeMillis() - (state.value.priceTimestamp ?: 0L)
                val result = if (age >= PRICE_STALE_MS) binanceAttempt { rest.fetchPremiumIndex(market) } else null
                result?.getOrNull()?.let(::updatePrices)
                result?.exceptionOrNull()?.let { logger("binance: premiumIndex failed: ${it.message}") }
                delay(maxOf(PRICE_STALE_MS, result?.exceptionOrNull()?.retryDelayMs() ?: 0L))
            }
        }
        launch {
            while (true) {
                val result = binanceAttempt { rest.fetchOpenInterest(market) }
                result.getOrNull()?.let { interest ->
                    state.update { previous ->
                        if (interest.timestamp < (previous.openInterest?.timestamp ?: 0L)) previous
                        else previous.copy(openInterest = interest)
                    }
                }
                result.exceptionOrNull()?.let { logger("binance: openInterest failed: ${it.message}") }
                delay(maxOf(INTEREST_POLL_MS, result.exceptionOrNull()?.retryDelayMs() ?: 0L))
            }
        }
        state.collect { send(it) }
    }

    override suspend fun fetchFuturesPriceCandles(
        market: Market, source: BinanceFuturesPrice, timeframe: Timeframe, endTime: Long?, limit: Int,
    ): List<Candle> {
        val restRows = requireFutures(market).candles(market, timeframe, endTime, limit, source)
        if (restRows.isNotEmpty() || endTime == null) return restRows
        return klineArchives?.before(market, source.toPriceBasis(), timeframe, endTime, limit)?.candles.orEmpty()
    }

    override suspend fun fetchPriceCandles(
        market: Market, source: PriceBasis, timeframe: Timeframe, endTime: Long?, limit: Int,
    ): List<Candle> = when (source) {
        PriceBasis.LAST -> fetchChartPage(market, timeframe, endTime, limit).candles
        PriceBasis.MARK -> fetchFuturesPriceCandles(market, BinanceFuturesPrice.MARK, timeframe, endTime, limit)
        PriceBasis.INDEX -> fetchFuturesPriceCandles(market, BinanceFuturesPrice.INDEX, timeframe, endTime, limit)
    }

    override fun watchPriceCandles(market: Market, source: PriceBasis, timeframe: Timeframe): Flow<Candle> =
        when (source) {
            PriceBasis.LAST -> watchKlines(market, timeframe)
            PriceBasis.MARK -> watchFuturesPriceCandles(market, BinanceFuturesPrice.MARK, timeframe)
            PriceBasis.INDEX -> watchFuturesPriceCandles(market, BinanceFuturesPrice.INDEX, timeframe)
        }

    override fun watchFuturesPriceCandles(market: Market, source: BinanceFuturesPrice, timeframe: Timeframe): Flow<Candle> = flow {
        val rest = requireFutures(market)
        var previous = emptyList<Candle>()
        while (true) {
            // Binance streams mark/index ticks, while its dedicated candle feeds return the official OHLC.
            // Poll both sides of a rollover so minute/week/calendar-month boundaries are exchange-derived.
            val result = binanceAttempt { rest.candles(market, timeframe, null, 2, source) }
            result.getOrNull()?.takeIf(List<Candle>::isNotEmpty)?.let { latest ->
                for (candle in latest) if (candle !in previous) emit(candle)
                previous = latest
            }
            val failure = result.exceptionOrNull()
            if (failure != null) logger("binance: ${source.name.lowercase(Locale.ROOT)} candles failed: ${failure.message}")
            delay(if (failure == null) PRICE_CANDLE_POLL_MS else maxOf(PRICE_STALE_MS, failure.retryDelayMs()))
        }
    }

    override suspend fun fetchInterestDay(market: Market, timeframe: Timeframe, before: Long): List<BinanceOpenInterest> {
        requireFutures(market)
        return interestArchive?.day(market, timeframe, before).orEmpty()
    }

    override suspend fun fetchOpenInterestHistory(market: Market, timeframe: Timeframe, endTime: Long?, limit: Int): List<BinanceOpenInterest> =
        requireFutures(market).fetchOpenInterestHistory(market, timeframe, endTime, limit)

    private fun requireFutures(market: Market): BinanceRest {
        require(market.exchange == id && market.isBinanceFuture) { "Expected a Binance USDT perpetual" }
        return futuresRest ?: unavailableFutures()
    }

    private fun unavailableFutures(): Nothing = error("Binance futures REST endpoint was not configured")

    companion object {
        const val DEFAULT_REST_BASE = "https://data-api.binance.vision"
        const val DEFAULT_WS_BASE = "wss://data-stream.binance.vision"
        const val DEFAULT_FUTURES_REST_BASE = "https://fapi.binance.com"
        const val DEFAULT_FUTURES_WS_BASE = "wss://fstream.binance.com"

        private const val QUOTE_PUSH_INTERVAL_NS = 1_000_000_000L
        private const val QUOTE_TTL_NS = 30_000_000_000L
        private const val PRICE_CANDLE_POLL_MS = 3_000L
        private const val PRICE_STALE_MS = 15_000L
        private const val INTEREST_POLL_MS = 30_000L
    }
}

private val Market.isBinanceFuture: Boolean
    get() = instrumentKind == InstrumentKind.PERPETUAL || key.base.startsWith("PERP_")

private fun Market.stream(name: String) = "${nativeSymbol.lowercase(Locale.ROOT)}@$name"

private data class TickerFrame(val market: Market, val stream: String, val data: JsonObject)

private inline fun <reified T> JsonObject.decodeOrNull(): T? =
    runCatching { binanceJson.decodeFromJsonElement<T>(this) }.getOrNull()

@Serializable
private data class BookTickerEvent(@SerialName("b") val bidPrice: String = "0", @SerialName("a") val askPrice: String = "0") {
    fun applyTo(ticker: Ticker, confirmsPrice: Boolean) = ticker.copy(
        bid = bidPrice.positivePrice(), ask = askPrice.positivePrice(), confirmsPrice = confirmsPrice,
    )
}

@Serializable
private data class MiniTickerEvent(
    @SerialName("c") val closePrice: String,
    @SerialName("o") val openPrice: String? = null,
    @SerialName("h") val highPrice: String? = null,
    @SerialName("l") val lowPrice: String? = null,
    @SerialName("v") val baseVolume: String? = null,
    @SerialName("q") val quoteVolume: String? = null,
    @SerialName("E") val eventTime: Long = 0,
) {
    fun toTicker(key: MarketKey, previous: Ticker?): Ticker? {
        val last = closePrice.positivePrice() ?: return null
        val open = openPrice.finiteNumber()
        return Ticker(
            key = key,
            last = last,
            open24h = open,
            high24h = highPrice.finiteNumber(),
            low24h = lowPrice.finiteNumber(),
            volumeBase24h = baseVolume.finiteNumber(),
            volumeQuote24h = quoteVolume.finiteNumber(),
            changePct24h = changePct(last, open),
            bid = previous?.bid,
            ask = previous?.ask,
            timestamp = eventTime,
            indexPrice = previous?.indexPrice,
            markPrice = previous?.markPrice,
        )
    }
}

@Serializable
private data class KlineEvent(@SerialName("k") val kline: KlineDto)

@Serializable
private data class KlineDto(
    @SerialName("t") val openTime: Long,
    @SerialName("o") val openPrice: String,
    @SerialName("h") val highPrice: String,
    @SerialName("l") val lowPrice: String,
    @SerialName("c") val closePrice: String,
    @SerialName("v") val baseVolume: String,
    @SerialName("x") val isClosed: Boolean,
) {
    fun toCandle(): Candle? = Candle(
        openTime = openTime,
        open = openPrice.positivePrice() ?: return null,
        high = highPrice.positivePrice() ?: return null,
        low = lowPrice.positivePrice() ?: return null,
        close = closePrice.positivePrice() ?: return null,
        volume = baseVolume.finiteNumber() ?: return null,
        closed = isClosed,
    )
}

@Serializable
private data class MarkPriceEvent(
    @SerialName("p") val markPrice: String? = null,
    @SerialName("i") val indexPrice: String? = null,
    @SerialName("r") val fundingRate: String? = null,
    @SerialName("T") val nextFundingTime: Long = 0L,
    @SerialName("E") val eventTime: Long,
)
