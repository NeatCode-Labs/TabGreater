package com.neatcode.tabgreater.core.exchange.bingx

import com.neatcode.tabgreater.core.exchange.CandlePage
import com.neatcode.tabgreater.core.exchange.ExchangeAdapter
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.exchange.ExchangeRequests
import com.neatcode.tabgreater.core.exchange.SingleFlight
import com.neatcode.tabgreater.core.exchange.TickerBatch
import com.neatcode.tabgreater.core.exchange.canRetryAutomatically
import com.neatcode.tabgreater.core.exchange.exchangeFailureKind
import com.neatcode.tabgreater.core.exchange.httpFailureKind
import com.neatcode.tabgreater.core.exchange.ohlc.CandleAggregator
import com.neatcode.tabgreater.core.exchange.ratelimit.TokenBucket
import com.neatcode.tabgreater.core.exchange.retryDelayMs
import com.neatcode.tabgreater.core.exchange.tickerBatches
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/** Only a published trading session supplies a reopening time. A local retry is not one. */
data class BingxTradingPause(val retryAt: Long, val scheduled: Boolean)

/** Read-only market data for the locally listed BingX USDT perpetuals. */
class BingxAdapter(
    client: OkHttpClient,
    private val scope: CoroutineScope,
    private val restBase: String = DEFAULT_REST_BASE,
    private val wsUrl: String? = DEFAULT_WS_URL,
    private val tickerPollMs: Long = 20_000,
    private val klinePollMs: Long = 30_000,
    private val now: () -> Long = System::currentTimeMillis,
    private val logger: (String) -> Unit = {},
    private val requestBucket: TokenBucket = TokenBucket(capacity = 1.0, refillPerSecond = 0.9),
    private val candleCache: BingxCandleCache? = null,
    private val candleGapMs: Long = 2_500L,
    private val chartTimeoutMs: Long = 16_000L,
) : ExchangeAdapter {
    init {
        require(tickerPollMs > 0 && klinePollMs > 0)
    }

    override val id = ExchangeId.BINGX
    override val nativeTimeframes = Timeframe.entries.toSet()

    private val client = client.newBuilder()
        .cache(null)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val requests = SingleFlight<HttpUrl, JsonElement?>()
    private val candleLane = Mutex()
    private var lastCandleResponseNs: Long? = null
    private val cooldownLock = Mutex()
    private var resumeRestAt: Long? = null

    private val tickerFlows = mutableMapOf<MarketKey, Flow<Ticker>>()
    private val candleFlows = mutableMapOf<Pair<MarketKey, Timeframe>, Flow<Candle>>()

    private data class Snapshot(val ticker: Ticker, val received: Long)
    private val snapshots = ConcurrentHashMap<MarketKey, Snapshot>()
    private val pauses = MutableStateFlow<Map<String, BingxTradingPause>>(emptyMap())
    private val scheduleLock = Mutex()
    @Volatile private var schedulesRestored = false
    private val schedules = SingleFlight<String, BingxTradingPause>()
    private val history = ConcurrentHashMap<Pair<MarketKey, Timeframe>, BingxChartHistory>()
    private val cachedCharts = MutableStateFlow<Set<Pair<MarketKey, Timeframe>>>(emptySet())

    fun observeCachedChart(key: MarketKey, frame: Timeframe): Flow<Boolean> =
        cachedCharts.map { (key to frame) in it }.distinctUntilChanged()

    fun observePause(key: MarketKey): Flow<BingxTradingPause?> {
        val symbol = MARKETS[key]?.nativeSymbol ?: return emptyFlow()
        return pauses.map { it[symbol] }.distinctUntilChanged()
    }

    private fun window(key: MarketKey, timeframe: Timeframe): BingxChartHistory =
        history.computeIfAbsent(key to timeframe) { BingxChartHistory(BingxCandleCache.MAX_BARS) }

    private suspend fun restore(key: MarketKey, frame: Timeframe) {
        val cache = candleCache ?: return
        val window = window(key, frame)
        if (window.restored) return
        try {
            val time = now()
            val bars = cache.read(key, frame).filter { it.openTime in 1 until time }
            window.restore(bars)
            if (bars.isNotEmpty()) logger("Restored " + frame.id + " candles " + bars.size)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            logger("Candle cache read failed")
        }
    }

    private suspend fun persist(key: MarketKey, frame: Timeframe, bars: List<Candle>) {
        try {
            candleCache?.write(key, frame, bars)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Eviction, a full disk or a missing cache must not take down live pricing.
            logger("Candle cache write failed")
        }
    }

    override suspend fun listMarkets(): List<Market> = MARKETS.values.toList()

    override suspend fun fetchTickers(markets: List<Market>): List<Ticker> =
        fetchTickerBatch(markets).values.values.toList()

    override suspend fun fetchTickerBatch(markets: List<Market>): TickerBatch =
        tickerBatches(markets.distinctBy { it.key }.map { listOf(it) }) { batch ->
            val market = knownMarket(batch.single())
            if (market != null) listOfNotNull(fetchTicker(market)) else emptyList()
        }

    /** A different native interval always needs an explicit selection. */
    fun availableInterval(key: MarketKey, current: Timeframe): Timeframe? {
        if (key !in MARKETS) return null
        return Timeframe.entries.firstOrNull { interval ->
            interval != current && history[key to interval]?.available() == true
        }
    }

    override suspend fun fetchChartPage(
        market: Market, timeframe: Timeframe, endTime: Long?, limit: Int,
    ): CandlePage {
        val known = knownMarket(market) ?: return CandlePage(emptyList())
        val window = window(known.key, timeframe)
        val count = limit.coerceIn(1, if (timeframe == Timeframe.D1) 200 else MAX_CANDLES)
        val target = known.key to timeframe
        if (endTime == null && !isPaused(known.nativeSymbol)) {
            window.recent(count, now(), CHART_REUSE_MS)?.let { page ->
                cachedCharts.update { it - target }
                return page
            }
        }
        return try {
            // Leave time for a local fallback and bridge delivery before the 20 s JS deadline.
            val bars = withTimeoutOrNull(chartTimeoutMs) {
                fetchOHLCV(known, timeframe, endTime, count)
            } ?: throw IOException("BingX chart request timed out")
            if (endTime == null) {
                if (bars.isEmpty()) throw IOException("BingX returned no current candles")
                cachedCharts.update { it - target }
            }
            CandlePage(bars)
        } catch (error: Exception) {
            // Recover only from market pauses, throttling and connectivity failures.
            // Never replace a rejected market, access restriction or malformed reply with cache.
            if (error !is IOException && (error !is ExchangeHttpException || !error.canRetryAutomatically())) {
                throw error
            }
            restore(known.key, timeframe)
            if (endTime == null && !window.available()) {
                // A previous watchlist session may have seeded just one other interval.
                for (other in Timeframe.entries) {
                    if (other == timeframe) continue
                    restore(known.key, other)
                    if (window(known.key, other).available()) break
                }
            }
            val page = window.history(endTime, count) ?: throw error
            if (endTime == null) cachedCharts.update { it + target }
            logger("Using cached candles " + timeframe.id + " " + error.exchangeFailureKind())
            page
        }
    }

    override suspend fun fetchOHLCV(market: Market, timeframe: Timeframe, endTime: Long?, limit: Int): List<Candle> =
        candles(market, timeframe, endTime, limit, background = false)

    /** Never treat a cached chart fallback or a failed disk write as a completed download. */
    internal suspend fun downloadPage(market: Market, frame: Timeframe, before: Long?, limit: Int): List<Candle> =
        candles(market, frame, before, limit, background = true)

    private suspend fun candles(
        market: Market, timeframe: Timeframe, endTime: Long?, limit: Int, background: Boolean,
    ): List<Candle> {
        val known = knownMarket(market) ?: return emptyList()
        if (timeframe !in nativeTimeframes || endTime != null && endTime <= 0) return emptyList()
        val window = window(known.key, timeframe)
        val revision = window.writeLock.withLock { window.revision }
        val wanted = limit.coerceIn(1, MAX_CANDLES)
        val data = getData(KLINES_PATH, known.nativeSymbol) {
            addQueryParameter("interval", timeframe.id)
            addQueryParameter("limit", wanted.toString())
            // BingX's bound may be inclusive. Keep the public adapter boundary exclusive.
            if (endTime != null) addQueryParameter("endTime", (endTime - 1).toString())
        } ?: return emptyList()
        val rows = data as? JsonArray ?: throw invalidResponse("Expected an array of candles")
        val fetchedAt = now()
        val candles = rows.mapNotNull { row ->
            decodeOrNull<CandleDto>(row)?.toCandle(timeframe, fetchedAt)
        }
        if (rows.isNotEmpty() && candles.isEmpty()) throw invalidResponse("Invalid candle response")
        val upper = endTime ?: fetchedAt
        val bars = candles.asSequence().filter { it.openTime < upper }.distinctBy { it.openTime }
            .sortedBy { it.openTime }.toList().takeLast(wanted)
        if (endTime == null && bars.isNotEmpty()) confirmOpen(known.nativeSymbol)
        return window.writeLock.withLock {
            val merged = window.withNewerUpdates(bars, revision)
            val accepted = window.accept(merged, endTime, wanted, fetchedAt, background)
            if (background && merged.isNotEmpty()) {
                checkNotNull(candleCache).write(known.key, timeframe, merged)
            } else if (accepted) {
                persist(known.key, timeframe, merged)
            }
            merged
        }
    }

    override fun watchTickers(markets: List<Market>): Flow<Ticker> {
        val known = markets.mapNotNull(::knownMarket).distinctBy { it.key }
        return channelFlow {
            for (market in known) {
                val updates = synchronized(tickerFlows) {
                    tickerFlows.getOrPut(market.key) {
                        tickerUpdates(market).shareIn(scope, SharingStarted.WhileSubscribed())
                    }
                }
                launch { updates.collect { send(it) } }
            }
        }.buffer(0)
    }

    override fun watchKlines(market: Market, timeframe: Timeframe): Flow<Candle> {
        val known = knownMarket(market) ?: return emptyFlow()
        if (timeframe !in nativeTimeframes) return emptyFlow()
        return synchronized(candleFlows) {
            candleFlows.getOrPut(known.key to timeframe) {
                candleUpdates(known, timeframe).shareIn(scope, SharingStarted.WhileSubscribed())
            }
        }
    }

    private fun candleUpdates(market: Market, timeframe: Timeframe): Flow<Candle> = channelFlow {
        restoreReopenings()
        val lastBar = AtomicLong(0L)
        val topic = market.nativeSymbol + "@kline_" + timeframe.id
        if (wsUrl != null) launch {
            marketFrames(wsUrl, listOf(topic)).collect { frame ->
                if (isPaused(market.nativeSymbol)) return@collect
                val bars = frame.candles(market.nativeSymbol, timeframe, now())
                if (bars.isNotEmpty()) {
                    if (lastBar.getAndSet(System.nanoTime()) == 0L) logger("Live candles " + timeframe.id)
                    for (bar in bars) {
                        val window = window(market.key, timeframe)
                        window.writeLock.withLock {
                            if (!isPaused(market.nativeSymbol) && window.live(bar)) {
                                persist(market.key, timeframe, listOf(bar))
                            }
                        }
                        if (!isPaused(market.nativeSymbol)) send(bar)
                    }
                }
            }
        }
        // History loads separately on entry. Only request a short page if live updates stop.
        delay(klinePollMs)
        poll(klinePollMs) {
            if (!isPaused(market.nativeSymbol) && lastBar.get().recent(WS_QUIET_MS)) emptyList()
            else fetchOHLCV(market, timeframe, endTime = null, limit = 2)
        }.collect { send(it) }
    }.distinctUntilChanged()

    private fun tickerUpdates(market: Market): Flow<Ticker> {
        val endpoint = wsUrl ?: return poll(tickerPollMs) { listOfNotNull(fetchTicker(market)) }
        val updates = channelFlow {
            restoreReopenings()
            val lastFrame = AtomicLong(0L)
            launch {
                val tickerTopic = market.nativeSymbol + "@ticker"
                val bookTopic = market.nativeSymbol + "@bookTicker"
                var book: BookTicker? = null
                marketFrames(endpoint, listOf(tickerTopic, bookTopic)).collect { frame ->
                    if (frame.dataType == bookTopic) {
                        val value = decodeOrNull<BookTicker>(frame.data) ?: return@collect
                        if (value.event == "bookTicker" && value.symbol == market.nativeSymbol) book = value
                        return@collect
                    }
                    val data = decodeOrNull<StreamTicker>(frame.data) ?: return@collect
                    if (data.event != "24hTicker" || data.symbol != market.nativeSymbol) return@collect
                    val price = data.ticker(market.key) ?: return@collect
                    if (lastFrame.getAndSet(System.nanoTime()) == 0L) logger("Ticker stream connected")
                    if (isPaused(market.nativeSymbol)) {
                        send(price.copy(tradingPaused = true, confirmsPrice = false))
                        return@collect
                    }
                    val ticker = price.withRestSnapshot(snapshots[market.key]?.ticker)
                    // The ticker's A/B fields can disagree with the actual best quotes.
                    // Book frames never renew a trade's timestamp.
                    send(book?.applyTo(ticker, data.E ?: price.timestamp) ?: ticker)
                }
            }
            poll(tickerPollMs) {
                val lastSnapshot = snapshots[market.key]
                val maxAge = if (lastFrame.get().recent(WS_QUIET_MS)) BASELINE_REFRESH_MS else tickerPollMs
                if (!isPaused(market.nativeSymbol) && lastSnapshot?.received?.recent(maxAge) == true) emptyList()
                else listOfNotNull(fetchTicker(market))
            }.collect { send(it) }
        }
        return flow {
            var lastTimestamp = 0L
            updates.distinctUntilChanged().collect { ticker ->
                if (ticker.timestamp >= lastTimestamp) {
                    lastTimestamp = ticker.timestamp
                    emit(ticker)
                }
            }
        }
    }

    private fun marketFrames(endpoint: String, topics: List<String>): Flow<MarketFrame> = flow {
        var backoff = WS_MIN_BACKOFF_MS
        while (true) {
            try {
                marketSocket(endpoint, topics).collect { frame ->
                    backoff = WS_MIN_BACKOFF_MS
                    emit(frame)
                }
            } catch (e: IOException) {
                if (e is WebSocketRefused) backoff = WS_MAX_BACKOFF_MS
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(WS_MAX_BACKOFF_MS)
        }
    }

    private fun marketSocket(endpoint: String, topics: List<String>): Flow<MarketFrame> = callbackFlow {
        fun onFrame(socket: WebSocket, frame: String) {
            if (frame == "Ping") {
                socket.send("Pong")
                return
            }
            val message = decodeOrNull<MarketFrame>(frame) ?: return
            if (message.dataType in topics) trySend(message)
        }
        val request = Request.Builder().url(endpoint).build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                for (topic in topics) {
                    webSocket.send(buildJsonObject {
                        put("id", topic)
                        put("reqType", "sub")
                        put("dataType", topic)
                    }.toString())
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) = onFrame(webSocket, text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                bytes.decodeFrame()?.let { onFrame(webSocket, it) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(NORMAL_CLOSURE, null)
                close(IOException("BingX market connection closed"))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                close(if (code == 403 || code == 429 || code == 451) WebSocketRefused() else IOException("BingX market connection failed", t))
            }
        })
        awaitClose { socket.cancel() }
    }

    private suspend fun fetchTicker(market: Market): Ticker? {
        val data = getData(TICKER_PATH, market.nativeSymbol) ?: return null
        val rows = when (data) {
            is JsonObject -> listOf(data)
            is JsonArray -> data
            else -> throw invalidResponse("Expected a ticker object or array")
        }
        if (rows.isEmpty()) return null
        val ticker = rows.asSequence().mapNotNull { decodeOrNull<TickerDto>(it) }
            .firstOrNull { it.symbol == market.nativeSymbol }
            ?: throw invalidResponse("Ticker symbol does not match the requested market")
        val value = ticker.ticker(market.key) ?: throw invalidResponse("Invalid ticker price or timestamp")
        confirmOpen(market.nativeSymbol)
        snapshots[market.key] = Snapshot(value, System.nanoTime())
        return value
    }

    private suspend fun getData(
        path: String,
        symbol: String,
        parameters: HttpUrl.Builder.() -> Unit = {},
    ): JsonElement? {
        restoreReopenings()
        if (path != SCHEDULE_PATH) checkSession(symbol)
        val url = (restBase.trimEnd('/') + path).toHttpUrl().newBuilder()
            .addQueryParameter("symbol", symbol).apply(parameters).build()
        val request = Request.Builder().url(url).build()
        val label = listOfNotNull(path.substringAfterLast('/'), url.queryParameter("interval"),
            url.queryParameter("limit")).joinToString(" ")
        return requests.run(url) {
            checkCooldown()
            if (path == KLINES_PATH) {
                // A watchlist seed can coincide with a chart and a background download.
                // Measure spacing from completion, even if the global bucket was busy.
                candleLane.withLock {
                    lastCandleResponseNs?.let { last ->
                        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - last)
                        if (elapsed < candleGapMs) delay(candleGapMs - elapsed)
                    }
                    checkSession(symbol)
                    checkCooldown()
                    try {
                        execute(request, path, symbol, label)
                    } finally {
                        lastCandleResponseNs = System.nanoTime()
                    }
                }
            } else {
                execute(request, path, symbol, label)
            }
        }
    }

    private suspend fun execute(request: Request, path: String, symbol: String, label: String): JsonElement? {
        requestBucket.acquire()
        if (path != SCHEDULE_PATH) checkSession(symbol)
        checkCooldown()
        return try {
            val response = ExchangeRequests.execute(id, client, request) { response, _ ->
                logger("$label HTTP " + response.code)
                ExchangeHttpException(id, response.code, "BingX market data HTTP request failed",
                    httpFailureKind(response.code))
            }
            decodeData(path, symbol, label, response.body)
        } catch (e: ExchangeHttpException) {
            if (e.kind == ExchangeFailureKind.RATE_LIMITED) saveCooldown(e.retryDelayMs())
            throw e
        }
    }

    // ExchangeRequests already enforces a monotonic in-process limit. A worker can also
    // restart Android's process, so remember the wall-clock deadline in the private cache.
    private suspend fun checkCooldown() {
        val store = candleCache ?: return
        val remaining = cooldownLock.withLock {
            val until = resumeRestAt ?: try {
                store.retryAt().also { resumeRestAt = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logger("Cannot read BingX cooldown")
                0L
            }
            until - now()
        }
        if (remaining > 0) throw ExchangeHttpException(
            id, 429, "Refresh is temporarily paused by BingX", ExchangeFailureKind.DEFERRED, remaining,
        )
    }

    private suspend fun saveCooldown(wait: Long) {
        val store = candleCache ?: return
        if (wait <= 0) return
        withContext(NonCancellable) {
            cooldownLock.withLock {
                val time = now()
                val until = maxOf(resumeRestAt ?: 0L, time + wait.coerceAtMost(Long.MAX_VALUE - time))
                resumeRestAt = until
                try {
                    store.deferUntil(until)
                } catch (_: Exception) {
                    logger("Cannot persist BingX cooldown")
                }
            }
        }
    }

    private suspend fun decodeData(path: String, symbol: String, label: String, body: String): JsonElement? {
        val envelope = decodeOrNull<Envelope>(body) ?: throw invalidResponse("Invalid market data envelope")
        logger("$label code " + envelope.code)
        return when (envelope.code) {
            0 -> envelope.data
            100204 -> null // No matching data in the requested range.
            109415 -> {
                if (path == SCHEDULE_PATH) throw invalidResponse("Trading schedule unavailable")
                // Only this contract is paused. Avoid repeated invalid calls during the break.
                rememberPause(symbol, BingxTradingPause(now() + UNKNOWN_PAUSE_MS, scheduled = false))
                val pause = schedules.run(symbol) { scheduledReopen(symbol) }
                rememberPause(symbol, pause)
                throw paused((pause.retryAt - now()).coerceAtLeast(1L))
            }
            100410, 109429 -> {
                ExchangeRequests.recordRateLimit(client, id)
                throw ExchangeHttpException(id, 429, "BingX request rate limit exceeded", retryAfterMs = RATE_LIMIT_MS)
            }
            100500 -> throw ExchangeHttpException(id, 503, "BingX market data is temporarily unavailable")
            else -> throw invalidResponse("BingX market data error code " + envelope.code)
        }
    }

    // A scheduled time is an estimate. Resume streaming only after valid REST data returns.
    private fun confirmOpen(symbol: String) {
        if (!isPaused(symbol)) return
        pauses.update { current ->
            if ((current[symbol]?.retryAt ?: Long.MAX_VALUE) <= now()) current - symbol else current
        }
    }

    private fun isPaused(symbol: String) = symbol in pauses.value

    private fun paused(remaining: Long) = ExchangeHttpException(
        id, 503, "Trading is paused for this contract", ExchangeFailureKind.MARKET_PAUSED, remaining,
    )

    private fun checkSession(symbol: String) {
        val remaining = (pauses.value[symbol]?.retryAt ?: return) - now()
        if (remaining > 0) throw paused(remaining)
    }

    // A process restart during a break must not cause another round of rejected
    // ticker and candle requests. An expired opening never suppresses a new request.
    private suspend fun restoreReopenings() {
        val store = candleCache ?: return
        if (schedulesRestored) return
        scheduleLock.withLock {
            if (schedulesRestored) return
            try {
                for ((key, at) in store.reopenings(now())) {
                    val symbol = MARKETS[key]?.nativeSymbol ?: continue
                    pauses.update { it + (symbol to BingxTradingPause(at, scheduled = true)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logger("Cannot read BingX reopenings")
            }
            schedulesRestored = true
        }
    }

    private suspend fun rememberPause(symbol: String, pause: BingxTradingPause) {
        pauses.update { it + (symbol to pause) }
        val market = MARKETS.values.firstOrNull { it.nativeSymbol == symbol } ?: return
        for (interval in Timeframe.entries) history[market.key to interval]?.invalidateRequest()
        if (pause.scheduled) {
            try {
                candleCache?.saveReopening(market.key, pause.retryAt)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logger("Cannot persist BingX reopening")
            }
        }
    }

    private suspend fun schedule(symbol: String): TradingSchedule? =
        (getData(SCHEDULE_PATH, symbol) as? JsonArray)?.asSequence()
            ?.mapNotNull { decodeOrNull<TradingSchedule>(it) }?.firstOrNull { it.symbol == symbol }

    private fun tradingPause(schedule: TradingSchedule?): BingxTradingPause {
        val time = now()
        val current = schedule?.takeIf { it.marketStatus == "close" }?.sessions
            ?.firstOrNull { it.type == "NO_TRADING" && time in it.startTime until it.endTime }
        return BingxTradingPause(current?.endTime ?: (time + UNKNOWN_PAUSE_MS), scheduled = current != null)
    }

    private suspend fun scheduledReopen(symbol: String): BingxTradingPause = try {
        tradingPause(schedule(symbol))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A schedule lookup is optional. Preserve the exchange's original pause signal.
        tradingPause(null)
    }

    /** Check the venue before starting a batch, including a background-only cold start. */
    internal suspend fun historySession(market: Market): BingxSession {
        val symbol = market.nativeSymbol
        restoreReopenings()
        // A 109415 can arrive just before this worker starts. Join the in-flight
        // schedule lookup rather than scheduling the temporary five-minute estimate.
        if (pauses.value[symbol]?.scheduled == true) checkSession(symbol)
        val calendar = schedule(symbol) ?: throw invalidResponse("Missing BingX schedule")
        if (calendar.marketStatus != "open") {
            val pause = tradingPause(calendar)
            rememberPause(symbol, pause)
            throw paused((pause.retryAt - now()).coerceAtLeast(1L))
        }
        val time = now()
        val next = calendar.sessions.filter { it.type == "NO_TRADING" && it.startTime > time }
            .minByOrNull { it.startTime }
        val start = calendar.sessions.firstOrNull { it.type == "REGULAR" && time in it.startTime until it.endTime }
            ?.startTime
        return BingxSession(start, next?.startTime, next?.endTime)
    }

    private fun <T> poll(intervalMs: Long, fetch: suspend () -> List<T>): Flow<T> = flow {
        var backoff = intervalMs
        while (true) {
            val items = try {
                fetch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val wait = if (e.canRetryAutomatically()) backoff else maxOf(backoff, NON_RETRYABLE_POLL_MS)
                delay(maxOf(wait, e.retryDelayMs()))
                backoff = (backoff * 2).coerceAtMost(maxOf(intervalMs, MAX_POLL_BACKOFF_MS))
                continue
            }
            for (item in items) emit(item)
            backoff = intervalMs
            delay(intervalMs)
        }
    }

    private fun knownMarket(market: Market): Market? =
        MARKETS[market.key]?.takeIf {
            market.active && market.instrumentKind == InstrumentKind.PERPETUAL && market.nativeSymbol == it.nativeSymbol
        }

    private fun invalidResponse(reason: String) =
        ExchangeHttpException(id, 502, reason, ExchangeFailureKind.INVALID_RESPONSE)

    private companion object {
        const val DEFAULT_REST_BASE = "https://open-api.bingx.com"
        const val DEFAULT_WS_URL = "wss://open-api-swap.bingx.com/swap-market"
        const val TICKER_PATH = "/openApi/swap/v2/quote/ticker"
        const val UNKNOWN_PAUSE_MS = 300_000L
        const val SCHEDULE_PATH = "/openApi/swap/v1/quote/tradingSchedule"
        const val KLINES_PATH = "/openApi/swap/v3/quote/klines"
        const val MAX_CANDLES = 1440
        const val CHART_REUSE_MS = 30_000L
        const val BASELINE_REFRESH_MS = 60_000L
        const val WS_QUIET_MS = 45_000L
        const val WS_MIN_BACKOFF_MS = 1_000L
        const val WS_MAX_BACKOFF_MS = 60_000L
        const val MAX_POLL_BACKOFF_MS = 120_000L
        const val NON_RETRYABLE_POLL_MS = 300_000L
        const val RATE_LIMIT_MS = 900_000L
        const val NORMAL_CLOSURE = 1000

        val MARKETS = listOf(
            indexPerpetual("DXY", "NCSIDXY2USD-USDT", "US Dollar Index", 2),
            indexPerpetual("DJI", "NCSIDOWJONES2USD-USDT", "Dow Jones Industrial Average", 1),
            indexPerpetual("SP500", "NCSISP5002USD-USDT", "S&P 500", 1),
            indexPerpetual("NASDAQ100", "NCSINASDAQ1002USD-USDT", "Nasdaq-100", 2),
            indexPerpetual("RUSSELL2000", "NCSIRUSSELL20002USD-USDT", "Russell 2000", 2),
        ).associateBy { it.key }

        fun indexPerpetual(symbol: String, nativeSymbol: String, title: String, precision: Int): Market = Market(
            key = MarketKey.of(ExchangeId.BINGX, "PERP_$symbol", "USDT"),
            nativeSymbol = nativeSymbol,
            pricePrecision = precision,
            instrumentKind = InstrumentKind.PERPETUAL,
            underlying = symbol,
            displayName = "$symbol/USDT.P",
            description = "$title · Perpetual contract",
        )
    }
}

private class WebSocketRefused : IOException()
private const val MAX_FRAME_BYTES = 64 * 1024
private val json = Json { ignoreUnknownKeys = true }

private inline fun <reified T> decodeOrNull(element: JsonElement): T? =
    runCatching { json.decodeFromJsonElement<T>(element) }.getOrNull()

private inline fun <reified T> decodeOrNull(text: String): T? =
    runCatching { json.decodeFromString<T>(text) }.getOrNull()

private fun ByteString.decodeFrame(): String? {
    if (size > MAX_FRAME_BYTES) return null
    if (size < 2 || this[0] != 0x1f.toByte() || this[1] != 0x8b.toByte()) return utf8()
    return try {
        GZIPInputStream(toByteArray().inputStream()).use { input ->
            val expanded = ByteArray(MAX_FRAME_BYTES + 1)
            var size = 0
            while (size < expanded.size) {
                val count = input.read(expanded, size, expanded.size - size)
                if (count < 0) return expanded.decodeToString(endIndex = size)
                size += count
            }
            null
        }
    } catch (_: IOException) {
        null
    }
}

private fun JsonPrimitive?.number(): Double? = this?.doubleOrNull?.takeIf(Double::isFinite)
private fun JsonPrimitive?.price(): Double? = number()?.takeIf { it > 0 }
private fun JsonPrimitive?.volume(): Double? = number()?.takeIf { it >= 0 }

@Serializable
private data class Envelope(val code: Int, val data: JsonElement? = null)

@Serializable
private data class TradingSchedule(val symbol: String, val marketStatus: String, val sessions: List<TradingSession>)

@Serializable
private data class TradingSession(val startTime: Long, val endTime: Long, val type: String)

@Serializable
private data class TickerDto(
    val symbol: String,
    val lastPrice: JsonPrimitive,
    val openPrice: JsonPrimitive? = null,
    val highPrice: JsonPrimitive? = null,
    val lowPrice: JsonPrimitive? = null,
    val volume: JsonPrimitive? = null,
    val quoteVolume: JsonPrimitive? = null,
    val priceChangePercent: JsonPrimitive? = null,
    val bidPrice: JsonPrimitive? = null,
    val askPrice: JsonPrimitive? = null,
    val closeTime: Long,
) {
    fun ticker(key: MarketKey): Ticker? {
        return Ticker(
            key = key,
            last = lastPrice.price() ?: return null,
            open24h = openPrice.price(),
            high24h = highPrice.price(),
            low24h = lowPrice.price(),
            volumeBase24h = volume.volume(),
            volumeQuote24h = quoteVolume.volume(),
            changePct24h = priceChangePercent.number(),
            bid = bidPrice.price(),
            ask = askPrice.price(),
            // This is the end of BingX's statistics window, which is not the last execution time.
            timestamp = closeTime.takeIf { it > 0 } ?: return null,
        )
    }
}

private fun Long.recent(windowMs: Long): Boolean =
    this != 0L && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - this) < windowMs

@Serializable
private data class MarketFrame(val dataType: String, val data: JsonElement) {
    fun candles(symbol: String, timeframe: Timeframe, now: Long): List<Candle> {
        // The live swap stream returns an array with T as the open time. The documented
        // nested payload instead uses K.t as the open time and K.T as the close time.
        val rows = when (data) {
            is JsonArray -> data
            is JsonObject -> {
                if ((data["s"] as? JsonPrimitive)?.content != symbol) return emptyList()
                listOf(data["K"] ?: return emptyList())
            }
            else -> return emptyList()
        }
        return rows.mapNotNull { item ->
            val row = item as? JsonObject ?: return@mapNotNull null
            val start = (row[if (data is JsonArray) "T" else "t"] as? JsonPrimitive)?.longOrNull
                ?: return@mapNotNull null
            CandleDto(
                time = start,
                open = row["o"] as? JsonPrimitive ?: return@mapNotNull null,
                high = row["h"] as? JsonPrimitive ?: return@mapNotNull null,
                low = row["l"] as? JsonPrimitive ?: return@mapNotNull null,
                close = row["c"] as? JsonPrimitive ?: return@mapNotNull null,
                volume = row["v"] as? JsonPrimitive ?: return@mapNotNull null,
            ).toCandle(timeframe, now)
        }.sortedBy { it.openTime }
    }
}

@Serializable
private data class BookTicker(
    @SerialName("e") val event: String,
    @SerialName("s") val symbol: String,
    val E: Long,
    val b: JsonPrimitive,
    val a: JsonPrimitive,
) {
    fun applyTo(ticker: Ticker, time: Long): Ticker {
        if (time - E !in -2_000L..15_000L) return ticker
        val bid = b.price() ?: return ticker
        val ask = a.price() ?: return ticker
        if (bid > ask) return ticker
        return ticker.copy(bid = bid, ask = ask)
    }
}

@Serializable
private data class StreamTicker(
    @SerialName("e") val event: String,
    @SerialName("s") val symbol: String,
    val c: JsonPrimitive,
    val h: JsonPrimitive? = null,
    val l: JsonPrimitive? = null,
    val v: JsonPrimitive? = null,
    val q: JsonPrimitive? = null,
    val C: Long? = null,
    val E: Long? = null,
) {
    fun ticker(key: MarketKey): Ticker? {
        return Ticker(
            key = key,
            last = c.price() ?: return null,
            high24h = h.price(),
            low24h = l.price(),
            volumeBase24h = v.volume(),
            volumeQuote24h = q.volume(),
            timestamp = (C?.takeIf { it > 0 } ?: E?.takeIf { it > 0 }) ?: return null,
        )
    }
}

// Even a "24hTicker" frame can report an intraday open and percent for index contracts.
// Use the rolling 24-hour REST window, or leave these fields unknown while it is unavailable.
internal fun Ticker.withRestSnapshot(snapshot: Ticker?): Ticker {
    if (snapshot == null || snapshot.key != key) return this
    val age = timestamp - snapshot.timestamp
    if (age !in 0L..180_000L) return this
    val open = snapshot.open24h?.takeIf { it > 0 }
    return copy(
        open24h = open,
        changePct24h = open?.let { (last / it - 1.0) * 100.0 },
        bid = snapshot.bid?.takeIf { age <= 30_000L },
        ask = snapshot.ask?.takeIf { age <= 30_000L },
    )
}

@Serializable
private data class CandleDto(
    val time: Long,
    val open: JsonPrimitive,
    val high: JsonPrimitive,
    val low: JsonPrimitive,
    val close: JsonPrimitive,
    val volume: JsonPrimitive,
) {
    fun toCandle(timeframe: Timeframe, now: Long): Candle? {
        if (time <= 0 || time > now) return null
        val openPrice = open.price() ?: return null
        val highPrice = high.price() ?: return null
        val lowPrice = low.price() ?: return null
        val closePrice = close.price() ?: return null
        if (lowPrice > minOf(openPrice, closePrice) || highPrice < maxOf(openPrice, closePrice)) return null
        return Candle(
            openTime = time,
            open = openPrice,
            high = highPrice,
            low = lowPrice,
            close = closePrice,
            volume = volume.volume() ?: return null,
            closed = CandleAggregator.nextBucketStart(time, timeframe) <= now,
        )
    }
}
