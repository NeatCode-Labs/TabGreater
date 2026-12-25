package com.neatcode.tabgreater.core.exchange.gate

import com.neatcode.tabgreater.core.exchange.CandlePage
import com.neatcode.tabgreater.core.exchange.DerivativesData
import com.neatcode.tabgreater.core.exchange.ExchangeAdapter
import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.exchange.ExchangeRequests
import com.neatcode.tabgreater.core.exchange.ExchangeUnavailableException
import com.neatcode.tabgreater.core.exchange.MarketSnapshot
import com.neatcode.tabgreater.core.exchange.SingleFlight
import com.neatcode.tabgreater.core.exchange.TickerBatch
import com.neatcode.tabgreater.core.exchange.ohlc.CandleAggregator
import com.neatcode.tabgreater.core.exchange.ratelimit.TokenBucket
import com.neatcode.tabgreater.core.exchange.tickerBatch
import com.neatcode.tabgreater.core.exchange.tickerBatches
import com.neatcode.tabgreater.core.exchange.ws.ExchangeSocket
import com.neatcode.tabgreater.core.exchange.ws.SocketState
import com.neatcode.tabgreater.core.exchange.ws.SubscriptionBook
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.DerivativesMetrics
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap

/**
 * Gate.io Spot (`/api/v4/spot/...`) and USDT Futures (`/api/v4/futures/usdt/...`) adapter over
 * public keyless v4 endpoints.
 *
 * Spot and Futures keep separate [ExchangeSocket] and [SubscriptionBook] instances so Spot lives on
 * `wss://api.gateio.ws/ws/v4/` (`spot.ping`) and Futures lives on
 * `wss://fx-ws.gateio.ws/v4/ws/usdt` (`futures.ping`).
 */
class GateAdapter(
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    private val restBase: String = DEFAULT_REST_BASE,
    private val wsBase: String = DEFAULT_WS_BASE,
    private val logger: (String) -> Unit = {},
    private val pingIntervalMs: Long = PING_INTERVAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    archiveBase: String? = GateHistory.BASE.takeIf { restBase == DEFAULT_REST_BASE },
    private val bucketFactory: () -> TokenBucket = { TokenBucket(REST_CAPACITY, REST_REFILL_PER_SECOND) },
    private val futuresRestBase: String? = DEFAULT_REST_BASE.takeIf { restBase == DEFAULT_REST_BASE },
    private val futuresWsBase: String = if (wsBase == DEFAULT_WS_BASE) DEFAULT_FUTURES_WS_BASE else wsBase,
) : ExchangeAdapter, DerivativesData {
    private val history = archiveBase?.let { GateHistory(client, it) }

    override val id: ExchangeId = ExchangeId.GATE

    override val nativeTimeframes: Set<Timeframe> = Timeframe.entries.toSet()

    private val json = Json { ignoreUnknownKeys = true }

    private val buckets = ConcurrentHashMap<String, TokenBucket>()
    private val quantoByContract = ConcurrentHashMap<String, Double>()
    private val quantoFlight = SingleFlight<Unit, Unit>()
    @Volatile
    private var quantoLoaded = false

    // Spot socket state
    private val spotSocketLock = Any()
    private var spotSocket: ExchangeSocket? = null
    private var spotKeepaliveJob: Job? = null
    private val spotBook = SubscriptionBook(scope = scope, onFlush = ::flushSpotCommands)

    // Futures socket state
    private val futuresSocketLock = Any()
    private var futuresSocket: ExchangeSocket? = null
    private var futuresKeepaliveJob: Job? = null
    private val futuresBook = SubscriptionBook(scope = scope, onFlush = ::flushFuturesCommands)

    // ---------------------------------------------------------------- REST

    override suspend fun listMarkets(): List<Market> = listMarketSnapshot().markets

    override suspend fun listMarketSnapshot(): MarketSnapshot = coroutineScope {
        val fBase = futuresRestBase ?: return@coroutineScope MarketSnapshot(listSpotMarkets())
        val spot = async { attempt { listSpotMarkets().also { check(it.isNotEmpty()) { "Empty Gate spot catalogue" } } } }
        val futures = async { attempt { listFuturesMarkets(fBase).also { check(it.isNotEmpty()) { "Empty Gate futures catalogue" } } } }
        val spotResult = spot.await().onFailure { logger("${id.id}: spot catalogue failed: ${it.message}") }
        val futuresResult = futures.await().onFailure { logger("${id.id}: futures catalogue failed: ${it.message}") }
        if (spotResult.isFailure && futuresResult.isFailure) spotResult.getOrThrow()
        MarketSnapshot(
            spotResult.getOrNull().orEmpty() + futuresResult.getOrNull().orEmpty(),
            isComplete = spotResult.isSuccess && futuresResult.isSuccess,
        )
    }

    private suspend fun listSpotMarkets(): List<Market> = withContext(Dispatchers.IO) {
        val pairs = json.decodeFromString<List<CurrencyPairDto>>(get(restBase, PATH_CURRENCY_PAIRS))
        val underlyings = currencyUnderlyings()
        pairs.asSequence()
            .filter { it.tradeStatus == STATUS_TRADABLE }
            .filter { SYMBOL_PART.matches(it.base) && SYMBOL_PART.matches(it.quote) }
            .map { dto ->
                Market(
                    key = MarketKey.of(ExchangeId.GATE, dto.base, dto.quote),
                    nativeSymbol = dto.id,
                    pricePrecision = dto.precision.coerceAtLeast(0),
                    tickSize = tickSizeOf(dto.precision),
                    underlying = underlyings[dto.base],
                    description = dto.baseName?.takeIf(String::isNotBlank),
                )
            }
            .toList()
    }

    private suspend fun listFuturesMarkets(base: String): List<Market> = withContext(Dispatchers.IO) {
        val contracts = json.decodeFromString<List<GateFuturesContractDto>>(get(base, PATH_FUTURES_CONTRACTS))
        val markets = contracts.mapNotNull { dto ->
            val (market, quanto) = dto.toMarketOrNull() ?: return@mapNotNull null
            quantoByContract[dto.name] = quanto
            market
        }
        if (markets.isNotEmpty()) quantoLoaded = true
        markets
    }

    /**
     * Cold restarts read the cached catalogue from Room without calling [listMarkets], leaving
     * [quantoByContract] empty. Populate multipliers lazily once per process before scaling any
     * futures volume or open interest so contracts with `quanto_multiplier != 1` never inflate.
     */
    private suspend fun ensureFuturesQuanto(contracts: Collection<String>) {
        if (contracts.isEmpty() || quantoLoaded || contracts.all { quantoByContract.containsKey(it) }) return
        val fBase = futuresRestBase ?: return
        quantoFlight.run(Unit) {
            if (quantoLoaded || contracts.all { quantoByContract.containsKey(it) }) return@run
            attempt { listFuturesMarkets(fBase) }
                .onFailure { logger("${id.id}: lazy futures quanto load failed: ${it.message}") }
        }
    }

    private suspend fun currencyUnderlyings(): Map<String, String> {
        repeat(CURRENCIES_ATTEMPTS) { attempt ->
            try {
                return json.decodeFromString<List<CurrencyDto>>(get(restBase, PATH_CURRENCIES))
                    .mapNotNull { currency ->
                        currency.tokenizedSecurityInfo?.underlying?.takeIf(String::isNotBlank)?.let { currency.currency to it }
                    }.toMap()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("${id.id}: currency aliases attempt ${attempt + 1} failed: ${e.message}")
            }
        }
        return emptyMap()
    }

    override suspend fun fetchTickerBatch(markets: List<Market>): TickerBatch = coroutineScope {
        val (futures, spots) = markets.distinctBy(Market::key).partition(Market::isGateFuture)
        if (futures.isEmpty()) return@coroutineScope fetchSpotTickerBatch(spots)
        if (spots.isEmpty()) return@coroutineScope fetchFuturesTickerBatch(futures)
        val spotTask = async { fetchSpotTickerBatch(spots) }
        val futuresTask = async { fetchFuturesTickerBatch(futures) }
        val spotBatch = spotTask.await()
        val futuresBatch = futuresTask.await()
        TickerBatch(
            spotBatch.values + futuresBatch.values,
            spotBatch.failures + futuresBatch.failures,
            spotBatch.missing + futuresBatch.missing,
        )
    }

    private suspend fun fetchSpotTickerBatch(markets: List<Market>): TickerBatch =
        if (markets.isEmpty()) TickerBatch()
        else if (markets.size <= ALL_TICKERS_THRESHOLD) tickerBatches(markets.map { listOf(it) }, ::fetchSpotTickers)
        else tickerBatch(markets) { fetchSpotTickers(markets) }

    private suspend fun fetchFuturesTickerBatch(markets: List<Market>): TickerBatch =
        if (markets.isEmpty()) TickerBatch()
        else if (markets.size <= ALL_TICKERS_THRESHOLD) tickerBatches(markets.map { listOf(it) }, ::fetchFuturesTickers)
        else tickerBatch(markets) { fetchFuturesTickers(markets) }

    override suspend fun fetchTickers(markets: List<Market>): List<Ticker> {
        val batch = fetchTickerBatch(markets)
        if (batch.values.isEmpty()) batch.failures.values.firstOrNull()?.let { throw it }
        return batch.values.values.toList()
    }

    private suspend fun fetchSpotTickers(markets: List<Market>): List<Ticker> = withContext(Dispatchers.IO) {
        if (markets.isEmpty()) return@withContext emptyList()
        val byNativeSymbol = markets.associateBy { it.nativeSymbol }
        val dtos = if (markets.size <= ALL_TICKERS_THRESHOLD) {
            markets.flatMap { market ->
                decodeSpotTickers(get(restBase, PATH_TICKERS, listOf(PARAM_CURRENCY_PAIR to market.nativeSymbol)))
            }
        } else {
            decodeSpotTickers(get(restBase, PATH_TICKERS))
        }
        val now = clock()
        dtos.mapNotNull { dto -> byNativeSymbol[dto.currencyPair]?.let { dto.toTicker(it.key, now) } }
    }

    private suspend fun fetchFuturesTickers(markets: List<Market>): List<Ticker> = withContext(Dispatchers.IO) {
        if (markets.isEmpty()) return@withContext emptyList()
        val fBase = requireFuturesRestBase()
        ensureFuturesQuanto(markets.map(Market::nativeSymbol))
        val byContract = markets.associateBy { it.nativeSymbol }
        val dtos = if (markets.size <= ALL_TICKERS_THRESHOLD) {
            markets.flatMap { market ->
                decodeFuturesTickers(get(fBase, PATH_FUTURES_TICKERS, listOf(PARAM_CONTRACT to market.nativeSymbol)))
            }
        } else {
            decodeFuturesTickers(get(fBase, PATH_FUTURES_TICKERS))
        }
        val now = clock()
        dtos.mapNotNull { dto ->
            byContract[dto.contract]?.let { market ->
                dto.toTicker(market.key, now, quantoFor(market.nativeSymbol))
            }
        }
    }

    override suspend fun fetchChartPage(
        market: Market, timeframe: Timeframe, endTime: Long?, limit: Int,
    ): CandlePage = withContext(Dispatchers.IO) {
        if (market.isGateFuture) {
            return@withContext fetchFuturesChartPage(market, PriceBasis.LAST, timeframe, endTime, limit)
        }
        val step = timeframe.millis
        val floor = (clock() / step - (HISTORY_BARS - 2)) * step
        val archive = history?.takeIf { GateHistory.supported(timeframe) }
        if (endTime != null && endTime <= floor) {
            return@withContext archive?.before(market, timeframe, endTime, limit) ?: CandlePage(emptyList(), false)
        }
        val count = if (endTime == null) limit else minOf(limit.toLong(), (endTime - floor) / step).toInt()
        val rows = try {
            fetchSpotOHLCV(market, timeframe, endTime, count)
        } catch (e: ExchangeHttpException) {
            if (endTime == null || e.code != 400 || !e.message.orEmpty().contains("Candlestick too long ago")) throw e
            return@withContext archive?.before(market, timeframe, endTime, limit) ?: CandlePage(emptyList(), false)
        }
        CandlePage(rows, archive != null || (rows.firstOrNull()?.openTime ?: 0L) > floor)
    }

    private suspend fun fetchFuturesChartPage(
        market: Market,
        source: PriceBasis,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): CandlePage {
        val archive = history?.takeIf { source == PriceBasis.LAST && GateHistory.supported(timeframe) }
        val effectiveStep = if (timeframe == Timeframe.MN1) Timeframe.D1.millis else timeframe.millis
        val floor = (clock() / effectiveStep - (HISTORY_BARS - 2)) * effectiveStep
        if (endTime != null && endTime <= floor) {
            if (archive != null) ensureFuturesQuanto(listOf(market.nativeSymbol))
            return archive?.before(market, timeframe, endTime, limit, quantoFor(market.nativeSymbol))
                ?: CandlePage(emptyList(), false)
        }
        val rows = try {
            fetchFuturesOHLCV(market, source, timeframe, endTime, limit)
        } catch (e: ExchangeHttpException) {
            if (endTime == null || e.code != 400 || !e.message.orEmpty().contains("Candlestick too long ago")) throw e
            if (archive != null) ensureFuturesQuanto(listOf(market.nativeSymbol))
            return archive?.before(market, timeframe, endTime, limit, quantoFor(market.nativeSymbol))
                ?: CandlePage(emptyList(), false)
        }
        return CandlePage(rows, archive != null || (rows.firstOrNull()?.openTime ?: 0L) > floor)
    }

    override suspend fun fetchOHLCV(
        market: Market,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> = if (market.isGateFuture) {
        fetchFuturesOHLCV(market, PriceBasis.LAST, timeframe, endTime, limit)
    } else {
        fetchSpotOHLCV(market, timeframe, endTime, limit)
    }

    private suspend fun fetchSpotOHLCV(
        market: Market,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> = withContext(Dispatchers.IO) {
        val count = limit.coerceIn(1, MAX_CANDLES)
        val query = mutableListOf(
            PARAM_CURRENCY_PAIR to market.nativeSymbol,
            PARAM_INTERVAL to spotIntervalOf(timeframe),
        )
        if (endTime == null) {
            query += PARAM_LIMIT to count.toString()
        } else {
            val start = (endTime - count * timeframe.millis).coerceAtLeast(MILLIS_PER_SECOND)
            query += PARAM_FROM to (start / MILLIS_PER_SECOND).toString()
            query += PARAM_TO to ((endTime - 1) / MILLIS_PER_SECOND).toString()
        }
        val body = get(restBase, PATH_CANDLESTICKS, query)
        json.parseToJsonElement(body).jsonArray.mapNotNull { row -> rowToCandle(row.jsonArray) }
            .filter { endTime == null || it.openTime < endTime }.takeLast(count)
    }

    private suspend fun fetchFuturesOHLCV(
        market: Market,
        source: PriceBasis,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> = withContext(Dispatchers.IO) {
        if (timeframe == Timeframe.MN1) {
            // Gate Futures does NOT support 30d; aggregate monthly bars client-side from 1d.
            val desiredMonths = limit.coerceIn(1, MAX_MONTHLY_BARS)
            val dailyLimit = (desiredMonths * 32).coerceIn(32, MAX_FUTURES_CANDLES)
            val daily = fetchFuturesNativeOHLCV(market, source, Timeframe.D1, endTime, dailyLimit)
            return@withContext CandleAggregator.aggregate(daily, Timeframe.D1, Timeframe.MN1)
                .filter { endTime == null || it.openTime < endTime }
                .takeLast(desiredMonths)
        }
        fetchFuturesNativeOHLCV(market, source, timeframe, endTime, limit)
    }

    private suspend fun fetchFuturesNativeOHLCV(
        market: Market,
        source: PriceBasis,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> {
        val fBase = requireFuturesRestBase()
        val count = limit.coerceIn(1, MAX_FUTURES_CANDLES)
        val contractParam = gateFuturesContractParam(market.nativeSymbol, source)
        val query = mutableListOf(
            PARAM_CONTRACT to contractParam,
            PARAM_INTERVAL to futuresIntervalOf(timeframe),
        )
        if (endTime == null) {
            query += PARAM_LIMIT to count.toString()
        } else {
            val start = (endTime - count * timeframe.millis).coerceAtLeast(MILLIS_PER_SECOND)
            query += PARAM_FROM to (start / MILLIS_PER_SECOND).toString()
            query += PARAM_TO to ((endTime - 1) / MILLIS_PER_SECOND).toString()
        }
        val body = get(fBase, PATH_FUTURES_CANDLESTICKS, query)
        val dtos = json.decodeFromString<List<GateFuturesCandleDto>>(body)
        if (source == PriceBasis.LAST) ensureFuturesQuanto(listOf(market.nativeSymbol))
        val quanto = quantoFor(market.nativeSymbol)
        val now = clock()
        return dtos.mapNotNull { it.toCandle(source, quanto, timeframe.millis, now) }
            .filter { endTime == null || it.openTime < endTime }
            .sortedBy(Candle::openTime)
            .takeLast(count)
    }

    // --------------------------------------------------------- DerivativesData

    override fun watchMetrics(market: Market): Flow<DerivativesMetrics> = channelFlow {
        require(market.exchange == id && market.isGateFuture) { "Expected a Gate.io USDT perpetual" }
        val state = MutableStateFlow(DerivativesMetrics())
        ensureFuturesQuanto(listOf(market.nativeSymbol))
        val key = tickerKey(market.nativeSymbol)
        val (activeSocket, fresh) = acquireFutures(listOf(key))
        try {
            launch {
                activeSocket.messages
                    .onSubscription { futuresBook.queueSubscribe(fresh) }
                    .collect { text ->
                        val (root, items) = futuresUpdates(text, CHANNEL_FUTURES_TICKERS) ?: return@collect
                        val time = eventTime(root)
                        for (item in items) {
                            val dto = decodeOrNull<GateFuturesTickerDto>(item) ?: continue
                            if (dto.contract != market.nativeSymbol) continue
                            dto.toMetrics(time, quantoFor(market.nativeSymbol))?.let { update ->
                                state.update { prev ->
                                    if ((update.priceTimestamp ?: 0L) < (prev.priceTimestamp ?: 0L)) prev else update
                                }
                            }
                        }
                    }
            }
            launch {
                val fBase = futuresRestBase ?: return@launch
                while (isActive) {
                    val age = clock() - (state.value.priceTimestamp ?: 0L)
                    if (age >= METRICS_STALE_MS) {
                        attempt {
                            decodeFuturesTickers(get(fBase, PATH_FUTURES_TICKERS, listOf(PARAM_CONTRACT to market.nativeSymbol)))
                                .firstOrNull { it.contract == market.nativeSymbol }
                                ?.toMetrics(clock(), quantoFor(market.nativeSymbol))
                        }.getOrNull()?.let { update ->
                            state.update { prev ->
                                if ((update.priceTimestamp ?: 0L) < (prev.priceTimestamp ?: 0L)) prev else update
                            }
                        }
                    }
                    delay(METRICS_STALE_MS)
                }
            }
            state.collect { if (it.priceTimestamp != null) send(it) }
        } finally {
            releaseFutures(listOf(key))
        }
    }

    override suspend fun fetchPriceCandles(
        market: Market,
        source: PriceBasis,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> {
        require(market.exchange == id && market.isGateFuture) { "Expected a Gate.io USDT perpetual" }
        return fetchFuturesChartPage(market, source, timeframe, endTime, limit).candles
    }

    override fun watchPriceCandles(
        market: Market,
        source: PriceBasis,
        timeframe: Timeframe,
    ): Flow<Candle> {
        require(market.exchange == id && market.isGateFuture) { "Expected a Gate.io USDT perpetual" }
        return watchFuturesKlines(market, source, timeframe)
    }

    // ------------------------------------------------------------ WebSocket

    override fun watchTickers(markets: List<Market>): Flow<Ticker> {
        val (futures, spots) = markets.partition(Market::isGateFuture)
        if (futures.isEmpty()) return watchSpotTickers(spots)
        if (spots.isEmpty()) return watchFuturesTickers(futures)
        return merge(watchSpotTickers(spots), watchFuturesTickers(futures))
    }

    private fun watchSpotTickers(markets: List<Market>): Flow<Ticker> = channelFlow {
        val marketsByPair = LinkedHashMap<String, Market>()
        for (market in markets) marketsByPair[market.nativeSymbol] = market
        if (marketsByPair.isEmpty()) awaitCancellation()
        val keys = marketsByPair.keys.map(::tickerKey)
        val (activeSocket, fresh) = acquireSpot(keys)
        try {
            activeSocket.messages
                .onSubscription { spotBook.queueSubscribe(fresh) }
                .collect { text ->
                    val (root, result) = spotUpdate(text, CHANNEL_TICKERS) ?: return@collect
                    val dto = decodeOrNull<GateTickerDto>(result) ?: return@collect
                    val market = marketsByPair[dto.currencyPair] ?: return@collect
                    val ticker = dto.toTicker(market.key, eventTime(root)) ?: return@collect
                    this@channelFlow.send(ticker)
                }
        } finally {
            releaseSpot(keys)
        }
    }

    private fun watchFuturesTickers(markets: List<Market>): Flow<Ticker> = channelFlow {
        val marketsByContract = LinkedHashMap<String, Market>()
        for (market in markets) marketsByContract[market.nativeSymbol] = market
        if (marketsByContract.isEmpty()) awaitCancellation()
        ensureFuturesQuanto(marketsByContract.keys)
        val keys = marketsByContract.keys.map(::tickerKey)
        val (activeSocket, fresh) = acquireFutures(keys)
        try {
            activeSocket.messages
                .onSubscription { futuresBook.queueSubscribe(fresh) }
                .collect { text ->
                    val (root, items) = futuresUpdates(text, CHANNEL_FUTURES_TICKERS) ?: return@collect
                    val time = eventTime(root)
                    for (item in items) {
                        val dto = decodeOrNull<GateFuturesTickerDto>(item) ?: continue
                        val market = marketsByContract[dto.contract] ?: continue
                        val ticker = dto.toTicker(market.key, time, quantoFor(market.nativeSymbol)) ?: continue
                        this@channelFlow.send(ticker)
                    }
                }
        } finally {
            releaseFutures(keys)
        }
    }

    override fun watchKlines(market: Market, timeframe: Timeframe): Flow<Candle> =
        if (market.isGateFuture) watchFuturesKlines(market, PriceBasis.LAST, timeframe)
        else watchSpotKlines(market, timeframe)

    private fun watchSpotKlines(market: Market, timeframe: Timeframe): Flow<Candle> = channelFlow {
        val stream = candleStream(spotIntervalOf(timeframe), market.nativeSymbol)
        val key = candleKey(stream)
        val (activeSocket, fresh) = acquireSpot(listOf(key))
        try {
            activeSocket.messages
                .onSubscription { spotBook.queueSubscribe(fresh) }
                .collect { text ->
                    val (_, result) = spotUpdate(text, CHANNEL_CANDLES) ?: return@collect
                    if (stringOf(result, FIELD_NAME) != stream) return@collect
                    val candle = resultToCandle(result) ?: return@collect
                    this@channelFlow.send(candle)
                }
        } finally {
            releaseSpot(listOf(key))
        }
    }

    private fun watchFuturesKlines(
        market: Market,
        source: PriceBasis,
        timeframe: Timeframe,
    ): Flow<Candle> = channelFlow {
        val contractParam = gateFuturesContractParam(market.nativeSymbol, source)
        val wireFrame = if (timeframe == Timeframe.MN1) Timeframe.D1 else timeframe
        val interval = futuresIntervalOf(wireFrame)
        val stream = candleStream(interval, contractParam)
        val key = candleKey(stream)
        if (source == PriceBasis.LAST) ensureFuturesQuanto(listOf(market.nativeSymbol))
        val monthlyBuffer = if (timeframe == Timeframe.MN1) LinkedHashMap<Long, Candle>() else null
        if (monthlyBuffer != null) {
            val monthStart = CandleAggregator.bucketStart(clock(), Timeframe.MN1)
            attempt { fetchFuturesNativeOHLCV(market, source, Timeframe.D1, null, 35) }.getOrNull()
                ?.filter { it.openTime >= monthStart }
                ?.forEach { monthlyBuffer[it.openTime] = it }
        }
        val (activeSocket, fresh) = acquireFutures(listOf(key))
        try {
            activeSocket.messages
                .onSubscription { futuresBook.queueSubscribe(fresh) }
                .collect { text ->
                    val (_, items) = futuresUpdates(text, CHANNEL_FUTURES_CANDLES) ?: return@collect
                    for (item in items) {
                        if (stringOf(item, FIELD_NAME) != stream) continue
                        val candle = gateFuturesWsCandle(item, source, quantoFor(market.nativeSymbol)) ?: continue
                        if (monthlyBuffer == null) {
                            this@channelFlow.send(candle)
                        } else {
                            val monthStart = CandleAggregator.bucketStart(candle.openTime, Timeframe.MN1)
                            monthlyBuffer.keys.removeAll { it < monthStart }
                            monthlyBuffer[candle.openTime] = candle
                            val merged = CandleAggregator.aggregate(
                                monthlyBuffer.values.sortedBy(Candle::openTime),
                                Timeframe.D1,
                                Timeframe.MN1,
                            ).lastOrNull()
                            if (merged != null) this@channelFlow.send(merged)
                        }
                    }
                }
        } finally {
            releaseFutures(listOf(key))
        }
    }

    // --------------------------------------------------- Socket Management

    private fun acquireSpot(keys: Collection<String>): Pair<ExchangeSocket, List<String>> =
        synchronized(spotSocketLock) {
            val acquired = spotBook.acquire(keys)
            val current = spotSocket ?: createSocket(wsBase, id.id, CHANNEL_PING, spotSocketLock, spotBook) {
                spotSocket
            }.also {
                spotSocket = it
                it.connect()
                spotKeepaliveJob = launchKeepalive(it, CHANNEL_PING)
            }
            current to acquired.fresh
        }

    private fun releaseSpot(keys: Collection<String>) {
        var closing: ExchangeSocket? = null
        val released = synchronized(spotSocketLock) {
            val dropped = spotBook.release(keys)
            if (dropped.isEmpty) {
                closing = spotSocket
                spotSocket = null
                spotKeepaliveJob?.cancel()
                spotKeepaliveJob = null
                spotBook.clearPending()
            }
            dropped
        }
        val target = closing
        logger("${id.id}: release ${keys.size} key(s), ${spotBook.active.size} left, closeSocket=${target != null}")
        if (target != null) {
            target.close()
        } else if (released.gone.isNotEmpty()) {
            spotBook.queueUnsubscribe(released.gone)
        }
    }

    private fun acquireFutures(keys: Collection<String>): Pair<ExchangeSocket, List<String>> =
        synchronized(futuresSocketLock) {
            val acquired = futuresBook.acquire(keys)
            val current = futuresSocket ?: createSocket(
                futuresWsBase, "${id.id}-futures", CHANNEL_FUTURES_PING, futuresSocketLock, futuresBook,
            ) { futuresSocket }.also {
                futuresSocket = it
                it.connect()
                futuresKeepaliveJob = launchKeepalive(it, CHANNEL_FUTURES_PING)
            }
            current to acquired.fresh
        }

    private fun releaseFutures(keys: Collection<String>) {
        var closing: ExchangeSocket? = null
        val released = synchronized(futuresSocketLock) {
            val dropped = futuresBook.release(keys)
            if (dropped.isEmpty) {
                closing = futuresSocket
                futuresSocket = null
                futuresKeepaliveJob?.cancel()
                futuresKeepaliveJob = null
                futuresBook.clearPending()
            }
            dropped
        }
        val target = closing
        if (target != null) {
            target.close()
        } else if (released.gone.isNotEmpty()) {
            futuresBook.queueUnsubscribe(released.gone)
        }
    }

    private fun createSocket(
        url: String,
        name: String,
        pingChannel: String,
        lock: Any,
        book: SubscriptionBook,
        currentSocket: () -> ExchangeSocket?,
    ): ExchangeSocket {
        val created = ExchangeSocket(
            client = client,
            url = url,
            name = name,
            scope = scope,
            maxLifetimeMs = 0,
            pingIntervalMs = null,
            minSendGapMs = MIN_SEND_GAP_MS,
            logger = logger,
        )
        created.onReconnected = {
            if (synchronized(lock) { currentSocket() === created }) book.resubscribeAll()
        }
        return created
    }

    private fun launchKeepalive(target: ExchangeSocket, pingChannel: String): Job = scope.launch {
        while (isActive) {
            delay(pingIntervalMs)
            if (target.state.value != SocketState.OPEN) continue
            target.sendOnCurrentSession(
                buildJsonObject {
                    put(FIELD_TIME, System.currentTimeMillis() / MILLIS_PER_SECOND)
                    put(FIELD_CHANNEL, pingChannel)
                }.toString(),
            )
        }
    }

    private fun flushSpotCommands(subscribe: List<String>, unsubscribe: List<String>) {
        val target = synchronized(spotSocketLock) { spotSocket } ?: return
        send(target, unsubscribe, EVENT_UNSUBSCRIBE, CHANNEL_TICKERS, CHANNEL_CANDLES)
        send(target, subscribe, EVENT_SUBSCRIBE, CHANNEL_TICKERS, CHANNEL_CANDLES)
    }

    private fun flushFuturesCommands(subscribe: List<String>, unsubscribe: List<String>) {
        val target = synchronized(futuresSocketLock) { futuresSocket } ?: return
        send(target, unsubscribe, EVENT_UNSUBSCRIBE, CHANNEL_FUTURES_TICKERS, CHANNEL_FUTURES_CANDLES)
        send(target, subscribe, EVENT_SUBSCRIBE, CHANNEL_FUTURES_TICKERS, CHANNEL_FUTURES_CANDLES)
    }

    private fun send(
        target: ExchangeSocket,
        keys: List<String>,
        event: String,
        tickerChannel: String,
        candleChannel: String,
    ) {
        val pairs = keys.filter { it.startsWith(KEY_TICKERS) }.map { it.removePrefix(KEY_TICKERS) }
        for (batch in pairs.chunked(MAX_PAIRS_PER_FRAME)) {
            target.send(commandFrame(tickerChannel, event, batch))
        }
        for (key in keys.filter { it.startsWith(KEY_CANDLES) }) {
            val stream = key.removePrefix(KEY_CANDLES)
            target.send(
                commandFrame(candleChannel, event, listOf(stream.substringBefore('_'), stream.substringAfter('_'))),
            )
        }
    }

    private fun commandFrame(channel: String, event: String, payload: List<String>): String = buildJsonObject {
        put(FIELD_TIME, System.currentTimeMillis() / MILLIS_PER_SECOND)
        put(FIELD_CHANNEL, channel)
        put(FIELD_EVENT, event)
        putJsonArray(FIELD_PAYLOAD) { for (item in payload) add(item) }
    }.toString()

    // --------------------------------------------------- HTTP & Parsing

    private fun decodeSpotTickers(body: String): List<GateTickerDto> = json.decodeFromString(body)

    private fun decodeFuturesTickers(body: String): List<GateFuturesTickerDto> = json.decodeFromString(body)

    private suspend fun get(base: String, path: String, query: List<Pair<String, String>> = emptyList()): String =
        withContext(Dispatchers.IO) {
            buckets.computeIfAbsent(path) { bucketFactory() }.acquire()
            val url = (base.trimEnd('/') + path).toHttpUrl().newBuilder()
            for ((name, value) in query) url.addQueryParameter(name, value)
            val request = Request.Builder().url(url.build()).get().build()
            ExchangeRequests.execute(id, client, request, ::errorFor).body
        }

    private fun errorFor(response: Response, body: String): Exception {
        val code = response.code
        val detail = body.take(ERROR_BODY_CHARS)
        val label = labelOf(body)
        val labelSuffix = if (label != null) ", $label" else ""
        return when {
            code == HTTP_UNAVAILABLE_FOR_LEGAL_REASONS ->
                ExchangeUnavailableException(id, "Gate is unavailable in this region (HTTP $code): $detail")

            code == HTTP_FORBIDDEN && label?.contains(LABEL_FORBIDDEN) == true ->
                ExchangeUnavailableException(id, "Gate is unavailable in this region (HTTP $code$labelSuffix): $detail")

            code == HTTP_TOO_MANY_REQUESTS -> {
                val retryAfter = response.header(HEADER_RETRY_AFTER)
                val retrySuffix = if (retryAfter != null) ", retry after $retryAfter s" else ""
                ExchangeHttpException(id, code, "Gate rate limit hit (HTTP $code$labelSuffix$retrySuffix): $detail")
            }

            else -> ExchangeHttpException(id, code, "Gate request failed (HTTP $code$labelSuffix): $detail")
        }
    }

    private fun labelOf(body: String): String? {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        return stringOf(root, FIELD_LABEL)
    }

    private fun spotUpdate(text: String, channel: String): Pair<JsonObject, JsonObject>? {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        if (stringOf(root, FIELD_CHANNEL) != channel) return null
        if (stringOf(root, FIELD_EVENT) != EVENT_UPDATE) {
            val error = root[FIELD_ERROR] as? JsonObject
            if (error != null) logger("${id.id}: $channel ${stringOf(root, FIELD_EVENT)} rejected: $error")
            return null
        }
        val result = root[FIELD_RESULT] as? JsonObject ?: return null
        return root to result
    }

    /** Gate Futures WS wraps `result` as a `JsonArray` of objects (even for single updates). */
    private fun futuresUpdates(text: String, channel: String): Pair<JsonObject, List<JsonObject>>? {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        if (stringOf(root, FIELD_CHANNEL) != channel) return null
        if (stringOf(root, FIELD_EVENT) != EVENT_UPDATE) {
            val error = root[FIELD_ERROR] as? JsonObject
            if (error != null) logger("${id.id}: $channel ${stringOf(root, FIELD_EVENT)} rejected: $error")
            return null
        }
        val items = when (val result = root[FIELD_RESULT]) {
            is JsonArray -> result.mapNotNull { it as? JsonObject }
            is JsonObject -> listOf(result)
            else -> emptyList()
        }
        if (items.isEmpty()) return null
        return root to items
    }

    private fun eventTime(root: JsonObject): Long {
        (root[FIELD_TIME_MS] as? JsonPrimitive)?.longOrNull?.let { return it }
        (root[FIELD_TIME] as? JsonPrimitive)?.longOrNull?.let { return it * MILLIS_PER_SECOND }
        return clock()
    }

    private inline fun <reified T> decodeOrNull(element: JsonObject): T? =
        runCatching { json.decodeFromJsonElement<T>(element) }.getOrNull()

    private fun rowToCandle(cells: JsonArray): Candle? {
        if (cells.size <= IDX_BASE_VOLUME) return null
        val seconds = contentOf(cells, IDX_TIME)?.toLongOrNull() ?: return null
        return Candle(
            openTime = seconds * MILLIS_PER_SECOND,
            open = contentOf(cells, IDX_OPEN)?.toDoubleOrNull() ?: return null,
            high = contentOf(cells, IDX_HIGH)?.toDoubleOrNull() ?: return null,
            low = contentOf(cells, IDX_LOW)?.toDoubleOrNull() ?: return null,
            close = contentOf(cells, IDX_CLOSE)?.toDoubleOrNull() ?: return null,
            volume = contentOf(cells, IDX_BASE_VOLUME)?.toDoubleOrNull() ?: return null,
            closed = contentOf(cells, IDX_WINDOW_CLOSED)?.toBooleanStrictOrNull() ?: true,
        )
    }

    private fun resultToCandle(result: JsonObject): Candle? {
        val seconds = contentOf(result, FIELD_BAR_TIME)?.toLongOrNull() ?: return null
        return Candle(
            openTime = seconds * MILLIS_PER_SECOND,
            open = contentOf(result, FIELD_BAR_OPEN)?.toDoubleOrNull() ?: return null,
            high = contentOf(result, FIELD_BAR_HIGH)?.toDoubleOrNull() ?: return null,
            low = contentOf(result, FIELD_BAR_LOW)?.toDoubleOrNull() ?: return null,
            close = contentOf(result, FIELD_BAR_CLOSE)?.toDoubleOrNull() ?: return null,
            volume = contentOf(result, FIELD_BAR_AMOUNT)?.toDoubleOrNull() ?: return null,
            closed = contentOf(result, FIELD_BAR_CLOSED)?.toBooleanStrictOrNull() ?: false,
        )
    }

    private fun stringOf(obj: JsonObject, name: String): String? =
        (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun contentOf(obj: JsonObject, name: String): String? = (obj[name] as? JsonPrimitive)?.content

    private fun contentOf(cells: JsonArray, index: Int): String? =
        (cells.getOrNull(index) as? JsonPrimitive)?.content

    private fun tickerKey(pair: String): String = KEY_TICKERS + pair

    private fun candleKey(stream: String): String = KEY_CANDLES + stream

    private fun candleStream(interval: String, pair: String): String = "${interval}_$pair"

    private fun quantoFor(contract: String): Double = quantoByContract[contract] ?: 1.0

    private fun requireFuturesRestBase(): String =
        futuresRestBase ?: error("Gate.io futures REST endpoint was not configured")

    private fun spotIntervalOf(timeframe: Timeframe): String = when (timeframe) {
        Timeframe.M1 -> "1m"
        Timeframe.M5 -> "5m"
        Timeframe.M15 -> "15m"
        Timeframe.M30 -> "30m"
        Timeframe.H1 -> "1h"
        Timeframe.H4 -> "4h"
        Timeframe.D1 -> "1d"
        Timeframe.W1 -> "7d"
        Timeframe.MN1 -> "30d"
    }

    /** Gate Futures supports `1w` natively and does NOT support `30d` (`MN1` aggregates from `1d`). */
    private fun futuresIntervalOf(timeframe: Timeframe): String = when (timeframe) {
        Timeframe.M1 -> "1m"
        Timeframe.M5 -> "5m"
        Timeframe.M15 -> "15m"
        Timeframe.M30 -> "30m"
        Timeframe.H1 -> "1h"
        Timeframe.H4 -> "4h"
        Timeframe.D1 -> "1d"
        Timeframe.W1 -> "1w"
        Timeframe.MN1 -> error("Gate Futures does not serve 1M natively; aggregate from 1d")
    }

    private fun tickSizeOf(precision: Int): Double =
        BigDecimal.ONE.movePointLeft(precision.coerceAtLeast(0)).toDouble()

    private suspend inline fun <T> attempt(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    companion object {
        const val DEFAULT_REST_BASE: String = "https://api.gateio.ws"
        const val DEFAULT_WS_BASE: String = "wss://api.gateio.ws/ws/v4/"
        const val DEFAULT_FUTURES_WS_BASE: String = "wss://fx-ws.gateio.ws/v4/ws/usdt"

        const val REST_CAPACITY: Double = 200.0
        const val REST_REFILL_PER_SECOND: Double = 20.0
        const val PING_INTERVAL_MS: Long = 15_000
        const val ALL_TICKERS_THRESHOLD: Int = 25

        private const val MAX_CANDLES = 1000
        private const val MAX_FUTURES_CANDLES = 2000
        private const val MAX_MONTHLY_BARS = 60
        private const val HISTORY_BARS = 10_000
        private const val MAX_PAIRS_PER_FRAME = 50
        private const val CURRENCIES_ATTEMPTS = 2
        private const val MIN_SEND_GAP_MS = 100L
        private const val MILLIS_PER_SECOND = 1000L
        private const val METRICS_STALE_MS = 15_000L

        private const val PATH_CURRENCY_PAIRS = "/api/v4/spot/currency_pairs"
        private const val PATH_CURRENCIES = "/api/v4/spot/currencies"
        private const val PATH_TICKERS = "/api/v4/spot/tickers"
        private const val PATH_CANDLESTICKS = "/api/v4/spot/candlesticks"
        private const val PATH_FUTURES_CONTRACTS = "/api/v4/futures/usdt/contracts"
        private const val PATH_FUTURES_TICKERS = "/api/v4/futures/usdt/tickers"
        private const val PATH_FUTURES_CANDLESTICKS = "/api/v4/futures/usdt/candlesticks"

        private const val PARAM_CURRENCY_PAIR = "currency_pair"
        private const val PARAM_CONTRACT = "contract"
        private const val PARAM_INTERVAL = "interval"
        private const val PARAM_LIMIT = "limit"
        private const val PARAM_FROM = "from"
        private const val PARAM_TO = "to"

        private const val STATUS_TRADABLE = "tradable"
        private val SYMBOL_PART = Regex("[A-Za-z0-9]+")

        private const val ERROR_BODY_CHARS = 200
        private const val HEADER_RETRY_AFTER = "Retry-After"
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_UNAVAILABLE_FOR_LEGAL_REASONS = 451
        private const val LABEL_FORBIDDEN = "FORBIDDEN"

        private const val CHANNEL_TICKERS = "spot.tickers"
        private const val CHANNEL_CANDLES = "spot.candlesticks"
        private const val CHANNEL_PING = "spot.ping"
        private const val CHANNEL_FUTURES_TICKERS = "futures.tickers"
        private const val CHANNEL_FUTURES_CANDLES = "futures.candlesticks"
        private const val CHANNEL_FUTURES_PING = "futures.ping"
        private const val EVENT_SUBSCRIBE = "subscribe"
        private const val EVENT_UNSUBSCRIBE = "unsubscribe"
        private const val EVENT_UPDATE = "update"
        private const val KEY_TICKERS = "tickers:"
        private const val KEY_CANDLES = "candles:"

        private const val FIELD_TIME = "time"
        private const val FIELD_TIME_MS = "time_ms"
        private const val FIELD_CHANNEL = "channel"
        private const val FIELD_EVENT = "event"
        private const val FIELD_PAYLOAD = "payload"
        private const val FIELD_RESULT = "result"
        private const val FIELD_ERROR = "error"
        private const val FIELD_LABEL = "label"
        private const val FIELD_NAME = "n"
        private const val FIELD_BAR_TIME = "t"
        private const val FIELD_BAR_OPEN = "o"
        private const val FIELD_BAR_HIGH = "h"
        private const val FIELD_BAR_LOW = "l"
        private const val FIELD_BAR_CLOSE = "c"
        private const val FIELD_BAR_AMOUNT = "a"
        private const val FIELD_BAR_CLOSED = "w"

        private const val IDX_TIME = 0
        private const val IDX_CLOSE = 2
        private const val IDX_HIGH = 3
        private const val IDX_LOW = 4
        private const val IDX_OPEN = 5
        private const val IDX_BASE_VOLUME = 6
        private const val IDX_WINDOW_CLOSED = 7
    }
}

// ------------------------------------------------------------------- Spot DTOs

@Serializable
private data class CurrencyPairDto(
    val id: String,
    val base: String = "",
    val quote: String = "",
    val precision: Int = 0,
    @SerialName("trade_status") val tradeStatus: String = "",
    @SerialName("base_name") val baseName: String? = null,
)

@Serializable
private data class CurrencyDto(
    val currency: String = "",
    @SerialName("tokenized_security_info") val tokenizedSecurityInfo: TokenizedSecurityInfoDto? = null,
)

@Serializable
private data class TokenizedSecurityInfoDto(val underlying: String? = null)

@Serializable
private data class GateTickerDto(
    @SerialName("currency_pair") val currencyPair: String = "",
    val last: String = "",
    @SerialName("lowest_ask") val lowestAsk: String? = null,
    @SerialName("highest_bid") val highestBid: String? = null,
    @SerialName("change_percentage") val changePercentage: String? = null,
    @SerialName("base_volume") val baseVolume: String? = null,
    @SerialName("quote_volume") val quoteVolume: String? = null,
    @SerialName("high_24h") val high24h: String? = null,
    @SerialName("low_24h") val low24h: String? = null,
)

private fun GateTickerDto.toTicker(key: MarketKey, timestamp: Long): Ticker? {
    val lastVal = last.toDoubleOrNull() ?: return null
    val changePct = changePercentage?.toDoubleOrNull()
    val open = gateOpenFromChange(lastVal, changePct)
    return Ticker(
        key = key,
        last = lastVal,
        open24h = open,
        high24h = high24h?.toDoubleOrNull(),
        low24h = low24h?.toDoubleOrNull(),
        volumeBase24h = baseVolume?.toDoubleOrNull(),
        volumeQuote24h = quoteVolume?.toDoubleOrNull(),
        changePct24h = open?.let { changePct },
        bid = highestBid?.toDoubleOrNull(),
        ask = lowestAsk?.toDoubleOrNull(),
        timestamp = timestamp,
    )
}
