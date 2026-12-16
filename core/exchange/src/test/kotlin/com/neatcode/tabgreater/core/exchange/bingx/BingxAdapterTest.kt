package com.neatcode.tabgreater.core.exchange.bingx

import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.exchange.ratelimit.TokenBucket
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BingxAdapterTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var scope: CoroutineScope

    @Before
    fun setup() {
        server = MockWebServer().apply { start() }
        client = OkHttpClient()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun teardown() {
        scope.cancel()
        server.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun `catalogue is local and forged requests send no traffic`() = runBlocking {
        val adapter = adapter()
        val markets = adapter.listMarkets()
        val symbols = listOf("DXY", "DJI", "SP500", "NASDAQ100", "RUSSELL2000")
        assertEquals(symbols.map { "bingx:PERP_$it/USDT" }, markets.map { it.key.value })
        assertEquals(symbols.map { "$it/USDT.P" }, markets.map { it.displayName })
        assertEquals(
            listOf("NCSIDXY2USD-USDT", "NCSIDOWJONES2USD-USDT", "NCSISP5002USD-USDT",
                "NCSINASDAQ1002USD-USDT", "NCSIRUSSELL20002USD-USDT"),
            markets.map { it.nativeSymbol },
        )
        assertEquals(listOf(2, 1, 1, 2, 2), markets.map { it.pricePrecision })
        assertTrue(markets.all { it.instrumentKind == InstrumentKind.PERPETUAL })

        val dxy = markets.first()
        assertEquals(0, server.requestCount)
        val wrongSymbol = dxy.copy(nativeSymbol = "BTC-USDT")
        val wrongKind = dxy.copy(instrumentKind = InstrumentKind.SPOT)
        val unknownKey = dxy.copy(key = MarketKey("bingx:PERP_BTC/USDT"))
        assertTrue(adapter.fetchTickers(listOf(wrongSymbol, unknownKey)).isEmpty())
        assertTrue(adapter.fetchTickers(listOf(wrongKind)).isEmpty())
        assertTrue(adapter.fetchOHLCV(wrongSymbol, Timeframe.H1, null, 2).isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `ticker uses the reported statistics time and rejects a different coin`() = runBlocking {
        val adapter = adapter()
        val dxy = adapter.listMarkets().first()
        server.enqueue(ok(restTicker()))
        val ticker = adapter.fetchTickers(listOf(dxy)).single()
        assertEquals(dxy.key, ticker.key)
        assertEquals(105.42, ticker.last, 0.00001)
        assertEquals(-0.12, ticker.changePct24h!!, 0.00001)
        assertEquals(5863.39, ticker.volumeBase24h!!, 0.00001)
        assertEquals(618794.26, ticker.volumeQuote24h!!, 0.00001)
        assertEquals(105.39, ticker.bid!!, 0.00001)
        assertEquals(105.42, ticker.ask!!, 0.00001)
        assertEquals(CLOSE_TIME, ticker.timestamp)
        val request = server.takeRequest()
        assertEquals("/openApi/swap/v2/quote/ticker", request.url.encodedPath)
        assertEquals(setOf("symbol"), request.url.queryParameterNames)
        assertEquals(DXY_SYMBOL, request.url.queryParameter("symbol"))
        assertNull(request.headers["X-BX-APIKEY"])

        server.enqueue(ok(restTicker(symbol = "BTC-USDT")))
        val failure = adapter.fetchTickerBatch(listOf(dxy)).failures.getValue(dxy.key) as ExchangeHttpException
        assertEquals(ExchangeFailureKind.INVALID_RESPONSE, failure.kind)
    }

    @Test
    fun `candle snapshots use native bars and preserve gaps and exclusive pagination`() = runBlocking {
        val adapter = adapter()
        val dxy = adapter.listMarkets().first()
        val response = """
            {"code":0,"data":[
                {"open":"105.39","close":"105.42","high":"105.42","low":"105.37","volume":"97.4390","time":$LATEST_BAR},
                {"open":105.35,"close":105.39,"high":105.4,"low":105.3,"volume":0,"time":$OLDER_BAR}
            ]}
        """.trimIndent()
        server.enqueue(ok(response))
        val current = adapter.fetchOHLCV(dxy, Timeframe.H1, null, 2000)
        assertEquals(listOf(OLDER_BAR, LATEST_BAR), current.map { it.openTime })
        assertTrue(current.first().closed)
        assertFalse(current.last().closed)
        assertEquals(97.439, current.last().volume, 0.00001)
        val initial = server.takeRequest()
        assertEquals("/openApi/swap/v3/quote/klines", initial.url.encodedPath)
        assertEquals("1h", initial.url.queryParameter("interval"))
        assertEquals("1440", initial.url.queryParameter("limit"))
        assertNull(initial.url.queryParameter("startTime"))

        server.enqueue(ok(response))
        val prior = adapter.fetchOHLCV(dxy, Timeframe.H1, LATEST_BAR, 5)
        assertEquals(listOf(OLDER_BAR), prior.map { it.openTime })
        assertEquals((LATEST_BAR - 1).toString(), server.takeRequest().url.queryParameter("endTime"))
    }

    @Test
    fun `tile chart and automatic history requests share the same candle spacing`() = runBlocking {
        val arrivals = Channel<Long>(Channel.UNLIMITED)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                arrivals.trySend(System.nanoTime())
                if (request.url.queryParameter("interval") == "1d") {
                    return ok("""{"code":0,"data":[
                        {"open":99,"close":100,"high":101,"low":98,"volume":5,"time":1700000000000}
                    ]}""")
                }
                return ok("""{"code":0,"data":[]}""")
            }
        }
        // Only the adapter's default candle limiter is under test here.
        val source = BingxAdapter(client, scope, restBase = server.url("/").toString(),
            requestBucket = TokenBucket(100.0, 100.0), wsUrl = null)
        val (dxy, dow) = source.listMarkets()
        val tile = async { source.fetchOHLCV(dxy, Timeframe.M15, null, 97) }
        val chart = async { source.fetchChartPage(dow, Timeframe.D1, null, 500) }
        val background = async { source.downloadPage(dxy, Timeframe.W1, null, 200) }
        tile.await()
        chart.await()
        background.await()
        val times = List(3) { withTimeout(TIMEOUT_MS) { arrivals.receive() } }
        assertTrue(times.zipWithNext().all { (a, b) -> TimeUnit.NANOSECONDS.toMillis(b - a) >= 2_490L })
    }

    @Test
    fun `provider rate limit also defers unrelated candle requests`() = runBlocking {
        val adapter = adapter()
        val dxy = adapter.listMarkets().first()
        server.enqueue(ok("""{"code":100410,"msg":"request limit exceeded","data":null}"""))
        val failure = adapter.fetchTickerBatch(listOf(dxy)).failures.getValue(dxy.key) as ExchangeHttpException
        assertEquals(ExchangeFailureKind.RATE_LIMITED, failure.kind)
        assertEquals(900_000L, failure.retryAfterMs)

        val rejected = runCatching { adapter.fetchOHLCV(dxy, Timeframe.H1, null, 2) }
        assertTrue(rejected.exceptionOrNull() is ExchangeHttpException)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `cancelling the last consumer stops a pending REST call`() = runBlocking {
        val cancelled = Channel<Unit>(Channel.CONFLATED)
        client = client.newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                cancelled.trySend(Unit)
            }
        }).build()
        server.enqueue(MockResponse.Builder().body(restTicker()).bodyDelay(30, TimeUnit.SECONDS).build())
        val adapter = adapter()
        val dxy = adapter.listMarkets().first()
        val request = async(Dispatchers.IO) { adapter.fetchTickers(listOf(dxy)) }

        assertEquals(DXY_SYMBOL, server.takeRequest(TIMEOUT_MS, TimeUnit.MILLISECONDS)?.url?.queryParameter("symbol"))
        withTimeout(TIMEOUT_MS) { request.cancelAndJoin() }
        assertTrue(request.isCancelled)
        withTimeout(TIMEOUT_MS) { cancelled.receive() }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `simultaneous live subscribers share one ticker poll`() = runBlocking {
        server.enqueue(MockResponse.Builder().body(restTicker()).bodyDelay(200, TimeUnit.MILLISECONDS).build())
        val adapter = adapter()
        val dxy = adapter.listMarkets().first()
        val a = async { adapter.watchTickers(listOf(dxy)).first() }
        val b = async { adapter.watchTickers(listOf(dxy)).first() }

        assertEquals(dxy.key, withTimeout(TIMEOUT_MS) { a.await() }.key)
        assertEquals(dxy.key, withTimeout(TIMEOUT_MS) { b.await() }.key)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `REST requests for five markets stay paced using the production bucket`() = runBlocking {
        val requests = Channel<Pair<String, Long>>(Channel.UNLIMITED)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val symbol = requireNotNull(request.url.queryParameter("symbol"))
                requests.trySend(symbol to System.nanoTime())
                return ok(restTicker(symbol))
            }
        }
        val adapter = BingxAdapter(client, scope, restBase = server.url("/").toString(), wsUrl = null)
        val markets = adapter.listMarkets()

        assertEquals(markets.map { it.key }, withTimeout(12_000) { adapter.fetchTickers(markets) }.map { it.key })
        val seen = List(markets.size) { withTimeout(TIMEOUT_MS) { requests.receive() } }
        assertEquals(markets.map { it.nativeSymbol }, seen.map { it.first })
        assertTrue(seen.zipWithNext().all { (first, next) -> next.second - first.second >= 900_000_000L })
    }

    @Test
    fun `live REST poll recovers after temporary HTTP error and stops when unsubscribed`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(503).build())
        server.enqueue(ok(restTicker()))
        val adapter = adapter(tickerPollMs = 50)
        val dxy = adapter.listMarkets().first()
        val updates = Channel<Ticker>(Channel.UNLIMITED)
        val subscription = launch { adapter.watchTickers(listOf(dxy)).collect { updates.send(it) } }
        val ticker = withTimeout(TIMEOUT_MS) { updates.receive() }
        assertEquals(105.42, ticker.last, 0.00001)
        subscription.cancelAndJoin()
        delay(100)
        val requestsAfterCancel = server.requestCount
        delay(150)
        assertEquals(requestsAfterCancel, server.requestCount)
        assertTrue(requestsAfterCancel >= 2)

        server.enqueue(ok(restTicker()))
        assertEquals(dxy.key, withTimeout(TIMEOUT_MS) { adapter.watchTickers(listOf(dxy)).first() }.key)
    }

    @Test
    fun `ticker WebSocket subscribes to the native symbol and handles gzip heartbeats and quotes`() = runBlocking {
        val messages = Channel<String>(Channel.UNLIMITED)
        val websocket = Channel<WebSocket>(Channel.UNLIMITED)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                websocket.trySend(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                messages.trySend(text)
            }
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.url.encodedPath == "/swap-market") {
                    MockResponse.Builder().webSocketUpgrade(listener).build()
                } else {
                    ok(restTicker())
                }
        }
        val wsUrl = "ws://${server.hostName}:${server.port}/swap-market"
        val adapter = adapter(wsUrl = wsUrl)
        val dxy = adapter.listMarkets().first()
        val received = Channel<Ticker>(Channel.UNLIMITED)
        val stream = launch { adapter.watchTickers(listOf(dxy)).collect { received.send(it) } }

        val socket = withTimeout(TIMEOUT_MS) { websocket.receive() }
        val subscription = withTimeout(TIMEOUT_MS) { messages.receive() }
        assertTrue(subscription.contains("\"reqType\":\"sub\""))
        assertTrue(subscription.contains("\"dataType\":\"$DXY_SYMBOL@ticker\""))
        assertTrue(withTimeout(TIMEOUT_MS) { messages.receive() }.contains("$DXY_SYMBOL@bookTicker"))
        socket.send(gzip("Ping"))
        assertEquals("Pong", withTimeout(TIMEOUT_MS) { messages.receive() })

        assertEquals(CLOSE_TIME, withTimeout(TIMEOUT_MS) { received.receive() }.timestamp)
        socket.send(gzip(streamTicker("BTC-USDT", price = "777.00")))
        socket.send(gzip(streamTicker(DXY_SYMBOL)))
        val ticker = withTimeout(TIMEOUT_MS) { received.receive() }
        assertEquals(dxy.key, ticker.key)
        assertEquals(105.4, ticker.last, 0.00001)
        assertEquals(105.42, ticker.ask!!, 0.00001)
        assertEquals(105.39, ticker.bid!!, 0.00001)
        assertEquals(-0.14211, ticker.changePct24h!!, 0.00001)
        assertEquals(CLOSE_TIME + 1, ticker.timestamp)
        socket.send(gzip("""{"dataType":"$DXY_SYMBOL@bookTicker","data":{
            "e":"bookTicker","s":"$DXY_SYMBOL","E":$CLOSE_TIME,"b":"105.38","a":"105.41","B":"12","A":"8"
        }}"""))
        socket.send(gzip(streamTicker(DXY_SYMBOL, "105.41")))
        val next = withTimeout(TIMEOUT_MS) { received.receive() }
        assertEquals(105.41, next.last, 0.00001)
        assertEquals(105.41, next.ask!!, 0.00001)
        assertEquals(105.38, next.bid!!, 0.00001)
        stream.cancelAndJoin()
    }

    @Test
    fun `stream change uses a recent full day open for the same instrument only`() {
        val key = MarketKey("bingx:PERP_DXY/USDT")
        val quote = Ticker(key, 105.4, timestamp = CLOSE_TIME + 1)
        val daily = Ticker(key, 105.42, open24h = 105.55, timestamp = CLOSE_TIME)
        assertEquals(-0.14211, quote.withRestSnapshot(daily).changePct24h!!, 0.00001)
        val book = daily.copy(bid = 105.39, ask = 105.42)
        assertNull(quote.copy(timestamp = CLOSE_TIME + 30_001L).withRestSnapshot(book).ask)
        assertEquals(quote, quote.withRestSnapshot(null))
        assertEquals(quote, quote.withRestSnapshot(daily.copy(timestamp = CLOSE_TIME - 200_000)))
        assertEquals(quote, quote.withRestSnapshot(daily.copy(key = MarketKey("bingx:PERP_DJI/USDT"))))
    }

    @Test
    fun `kline socket accepts live and documented layouts and rejects wrong topics and symbols`() = runBlocking {
        val messages = Channel<String>(Channel.UNLIMITED)
        val websocket = Channel<WebSocket>(Channel.UNLIMITED)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { websocket.trySend(webSocket) }
            override fun onMessage(webSocket: WebSocket, text: String) { messages.trySend(text) }
        }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(listener).build())
        val adapter = adapter(wsUrl = "ws://${server.hostName}:${server.port}/swap-market")
        val dxy = adapter.listMarkets().first()
        val received = Channel<Candle>(Channel.UNLIMITED)
        val stream = launch { adapter.watchKlines(dxy, Timeframe.H1).collect { received.send(it) } }
        val socket = withTimeout(TIMEOUT_MS) { websocket.receive() }
        assertTrue(withTimeout(TIMEOUT_MS) { messages.receive() }.contains("$DXY_SYMBOL@kline_1h"))
        val row = """{"c":"102","h":"103","l":"99","o":"100","v":"1.0","T":$LATEST_BAR}"""
        val topic = "$DXY_SYMBOL@kline_1h"
        socket.send(gzip("""{"dataType":"BTC-USDT@kline_1h","data":[$row]}"""))
        socket.send(gzip("""{"dataType":"$topic","data":{"s":"BTC-USDT","K":$row}}"""))
        socket.send(gzip("""{"dataType":"$topic","data":[$row]}"""))
        val first = withTimeout(TIMEOUT_MS) { received.receive() }
        assertEquals(LATEST_BAR, first.openTime)
        assertFalse(first.closed)
        assertEquals(102.0, first.close, 0.0)
        socket.send(gzip("""{"dataType":"$topic","data":{"s":"$DXY_SYMBOL","K":{
            "c":101,"h":105,"l":100,"o":103,"v":17,"t":$OLDER_BAR,"T":$LATEST_BAR
        }}}"""))
        val previous = withTimeout(TIMEOUT_MS) { received.receive() }
        assertEquals(OLDER_BAR, previous.openTime)
        assertTrue(previous.closed)
        assertEquals(1, server.requestCount)
        server.enqueue(ok("""{"code":109415}"""))
        server.enqueue(ok("""{"code":0,"data":[]}"""))
        adapter.fetchTickerBatch(listOf(dxy))
        val changed = row.replace("102", "103")
        socket.send(gzip("""{"dataType":"$topic","data":[$changed]}"""))
        socket.send("Ping")
        assertEquals("Pong", withTimeout(TIMEOUT_MS) { messages.receive() })
        assertNull(kotlinx.coroutines.withTimeoutOrNull(200) { received.receive() })
        assertEquals(listOf(previous, first), adapter.fetchChartPage(dxy, Timeframe.H1, null, 500).candles)
        stream.cancelAndJoin()
    }

    @Test
    fun `returning to a recent chart reuses only the first page of that interval`() = runBlocking {
        val adapter = adapter()
        val market = adapter.listMarkets().first()
        val response = """{"code":0,"data":[{
            "open":"99","close":"100","high":"101","low":"98","volume":"5","time":$LATEST_BAR
        }]}"""
        server.enqueue(ok(response))
        server.enqueue(ok("""{"code":0,"data":[]}"""))
        server.enqueue(ok("""{"code":0,"data":[]}"""))
        val page = adapter.fetchChartPage(market, Timeframe.H1, null, 500)
        assertEquals(1, page.candles.size)
        assertEquals(page, adapter.fetchChartPage(market, Timeframe.H1, null, 500))
        assertEquals(1, server.requestCount)
        assertTrue(adapter.fetchChartPage(market, Timeframe.H1, LATEST_BAR, 500).candles.isEmpty())
        val emptyInit = runCatching { adapter.fetchChartPage(market, Timeframe.M15, null, 500) }
        assertTrue(emptyInit.exceptionOrNull() is java.io.IOException)
        assertEquals(page, adapter.fetchChartPage(market, Timeframe.H1, null, 500))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `chart pause offers only available bars without retrying or relabelling the interval`() = runBlocking {
        val adapter = adapter()
        val market = adapter.listMarkets().first()
        server.enqueue(ok("""{"code":0,"data":[
            {"open":"99","close":"100","high":"101","low":"98","volume":"5","time":$OLDER_BAR},
            {"open":"100","close":"101","high":"102","low":"99","volume":"4","time":$LATEST_BAR}
        ]}"""))
        val spark = adapter.fetchOHLCV(market, Timeframe.M15, null, 97)
        server.enqueue(ok("""{"code":100410,"data":null}"""))
        val failed = runCatching { adapter.fetchChartPage(market, Timeframe.D1, null, 500) }
        assertTrue(failed.exceptionOrNull() is ExchangeHttpException)
        assertEquals(Timeframe.M15, adapter.availableInterval(market.key, Timeframe.D1))
        assertNull(adapter.availableInterval(market.key, Timeframe.M15))
        val fallback = adapter.fetchChartPage(market, Timeframe.M15, null, 500)
        assertEquals(spark, fallback.candles)
        assertFalse(fallback.canLoadOlder)
        assertTrue(runCatching { adapter.fetchChartPage(market, Timeframe.M15, OLDER_BAR, 1000) }.isFailure)
        assertEquals(2, server.requestCount)
        assertEquals("97", server.takeRequest().url.queryParameter("limit"))
        assertEquals("200", server.takeRequest().url.queryParameter("limit"))
    }

    @Test
    fun `a long trading break keeps native chart and watchlist bars until the first successful reopen`() = runBlocking {
        var clock = NOW
        val adapter = BingxAdapter(client, scope, restBase = server.url("/").toString(),
            wsUrl = null, now = { clock }, candleGapMs = 0, requestBucket = TokenBucket(10.0, 10.0))
        val (dxy, dow) = adapter.listMarkets()
        val opensAt = NOW + 12_000_000L
        val response = """{"code":0,"data":[
            {"open":"99","close":"100","high":"101","low":"98","volume":"5","time":$OLDER_BAR},
            {"open":"100","close":"101","high":"102","low":"99","volume":"4","time":$LATEST_BAR}
        ]}"""
        server.enqueue(ok(response))
        val loaded = adapter.fetchOHLCV(dxy, Timeframe.H1, null, 169)
        server.enqueue(ok("""{"code":109415}"""))
        server.enqueue(ok("""{"code":0,"data":[{
            "symbol":"$DXY_SYMBOL","marketStatus":"close",
            "sessions":[{"startTime":$NOW,"endTime":$opensAt,"type":"NO_TRADING"}]
        }]}"""))
        adapter.fetchTickerBatch(listOf(dxy))
        assertEquals(BingxTradingPause(opensAt, true), adapter.observePause(dxy.key).first())
        assertNull(adapter.observePause(dow.key).first())
        clock = opensAt - 1
        val page = adapter.fetchChartPage(dxy, Timeframe.H1, null, 500)
        assertEquals(loaded, page.candles)
        assertFalse(page.canLoadOlder)
        assertEquals(loaded.take(1), adapter.fetchChartPage(dxy, Timeframe.H1, LATEST_BAR, 500).candles)
        assertEquals(Timeframe.H1, adapter.availableInterval(dxy.key, Timeframe.D1))
        assertNull(adapter.availableInterval(dow.key, Timeframe.D1))
        val noData = runCatching { adapter.fetchChartPage(dxy, Timeframe.D1, null, 500) }.exceptionOrNull()
        assertEquals(ExchangeFailureKind.MARKET_PAUSED, (noData as ExchangeHttpException).kind)
        assertEquals(3, server.requestCount)
        clock = opensAt
        server.enqueue(ok(response.replace("101","102")))
        assertEquals(102.0, adapter.fetchChartPage(dxy, Timeframe.H1, null, 500).candles.last().close, 0.0)
        assertNull(adapter.observePause(dxy.key).first())
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `history request that discovers the pause can immediately use the earlier chart`() = runBlocking {
        val adapter = adapter()
        val dxy = adapter.listMarkets().first()
        server.enqueue(ok("""{"code":0,"data":[
            {"open":"99","close":"100","high":"101","low":"98","volume":"5","time":$OLDER_BAR},
            {"open":"100","close":"101","high":"102","low":"99","volume":"4","time":$LATEST_BAR}
        ]}"""))
        val loaded = adapter.fetchChartPage(dxy, Timeframe.H1, null, 500)
        server.enqueue(ok("""{"code":109415}"""))
        server.enqueue(ok("""{"code":0,"data":[]}"""))
        val fallback = adapter.fetchChartPage(dxy, Timeframe.H1, null, 300)
        assertFalse(adapter.observePause(dxy.key).first()!!.scheduled)
        assertEquals(loaded.candles, fallback.candles)
        assertFalse(fallback.canLoadOlder)
        assertFalse(adapter.fetchChartPage(dxy, Timeframe.H1, null, 500).canLoadOlder)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `pause history merges real pages and live revisions within a fixed size`() {
        val window = BingxChartHistory(5)
        fun bar(t: Long) = Candle(t, 99.0, 102.0, 98.0, 100.0, 5.0)
        window.accept(listOf(bar(3), bar(5), bar(6)), null, 500, NOW)
        window.accept(listOf(bar(1), bar(2)), 3, 500, NOW)
        window.accept(listOf(bar(5), bar(6)), null, 2, NOW)
        window.live(bar(6).copy(close = 101.0))
        window.live(bar(7))
        val latest = window.history(null, 3)!!
        assertEquals(listOf(5L, 6L, 7L), latest.candles.map { it.openTime })
        assertEquals(101.0, latest.candles[1].close, 0.0)
        assertTrue(latest.canLoadOlder)
        val earlier = window.history(5, 5)!!
        assertEquals(listOf(2L, 3L), earlier.candles.map { it.openTime })
        assertFalse(earlier.canLoadOlder)
        assertNull(window.history(2, 5))
        assertNull(window.recent(500, NOW + 30_001L, 30_000L))
    }

    @Test
    fun `cold cache works on throttling but never hides refused access or invalid replies`() = runBlocking {
        var reads = 0
        val saved = listOf(OLDER_BAR, LATEST_BAR).map { Candle(it, 99.0, 102.0, 98.0, 100.0, 5.0) }
        val cache = object : BingxCandleCache {
            override suspend fun read(key: MarketKey, timeframe: Timeframe): List<Candle> {
                reads++
                return saved
            }
            override suspend fun write(key: MarketKey, timeframe: Timeframe, bars: List<Candle>) = error("No live data")
        }
        val source = BingxAdapter(client, scope, restBase = server.url("/").toString(), wsUrl = null,
            now = { NOW }, candleGapMs = 0, requestBucket = TokenBucket(10.0, 10.0), candleCache = cache)
        val dxy = source.listMarkets().first()
        for ((code, kind) in listOf(403 to ExchangeFailureKind.FORBIDDEN,
            451 to ExchangeFailureKind.REGION_RESTRICTED, 200 to ExchangeFailureKind.INVALID_RESPONSE)) {
            server.enqueue(MockResponse.Builder().code(code).body("bad response").build())
            val result = runCatching { source.fetchChartPage(dxy, Timeframe.H1, null, code) }
            assertEquals(kind, (result.exceptionOrNull() as ExchangeHttpException).kind)
        }
        assertEquals(0, reads)
        server.enqueue(ok("""{"code":100410}"""))
        assertEquals(saved, source.fetchChartPage(dxy, Timeframe.H1, null, 500).candles)
        assertTrue(source.observeCachedChart(dxy.key, Timeframe.H1).first())
        assertEquals(saved, source.fetchChartPage(dxy, Timeframe.H1, null, 500).candles)
        assertEquals(1, reads)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `restoring older data preserves a live revision and never marks it as freshly fetched`() {
        val window = BingxChartHistory(2)
        val candle = Candle(LATEST_BAR, 99.0, 102.0, 98.0, 100.0, 5.0)
        window.live(candle.copy(close = 101.0))
        window.restore(listOf(candle.copy(openTime = OLDER_BAR), candle))
        assertEquals(101.0, window.history(null, 2)!!.candles.last().close, 0.0)
        assertNull(window.recent(2, NOW, 30_000L))
    }

    @Test
    fun `trading break defers only the closed contract until its session resumes`() = runBlocking {
        var clock = NOW
        val adapter = BingxAdapter(client, scope, restBase = server.url("/").toString(),
            wsUrl = null, now = { clock }, candleGapMs = 0, requestBucket = TokenBucket(10.0, 10.0))
        val (dxy, dow) = adapter.listMarkets()
        val opensAt = NOW + 900_000L
        server.enqueue(ok("""{"code":109415,"msg":"Currently paused"}"""))
        server.enqueue(ok("""{"code":0,"data":[{
            "symbol":"$DXY_SYMBOL","marketStatus":"close",
            "sessions":[{"startTime":$NOW,"endTime":$opensAt,"type":"NO_TRADING"}]
        }]}"""))
        server.enqueue(ok(restTicker(dow.nativeSymbol)))
        val batch = adapter.fetchTickerBatch(listOf(dxy, dow))
        val error = batch.failures.getValue(dxy.key) as ExchangeHttpException
        assertEquals(ExchangeFailureKind.MARKET_PAUSED, error.kind)
        assertEquals(900_000L, error.retryAfterMs)
        assertEquals(dow.key, batch.values.keys.single())
        assertTrue(runCatching { adapter.fetchOHLCV(dxy, Timeframe.D1, null, 2) }.isFailure)
        assertEquals(3, server.requestCount)
        server.takeRequest()
        assertEquals("/openApi/swap/v1/quote/tradingSchedule", server.takeRequest().url.encodedPath)
        clock = opensAt
        server.enqueue(ok(restTicker()))
        assertEquals(dxy.key, adapter.fetchTickers(listOf(dxy)).single().key)
    }

    @Test
    fun coldSubscriptionsRestoreTheBreakBeforeAnySocketOrHttpTraffic() = runBlocking {
        val readStarted = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val cache = object : BingxCandleCache {
            override suspend fun read(key: MarketKey, timeframe: Timeframe) = emptyList<Candle>()
            override suspend fun write(key: MarketKey, timeframe: Timeframe, bars: List<Candle>) = error("Paused")
            override suspend fun reopenings(after: Long): Map<MarketKey, Long> {
                readStarted.complete(Unit)
                resume.await()
                return mapOf(MarketKey("bingx:PERP_DXY/USDT") to NOW + 60_000L)
            }
        }
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if ("@ticker" in text) webSocket.send(gzip(streamTicker(DXY_SYMBOL)))
            }
        }
        repeat(2) { server.enqueue(MockResponse.Builder().webSocketUpgrade(listener).build()) }
        val adapter = BingxAdapter(
            client, scope, restBase = server.url("/").toString(), wsUrl = server.url("/swap-market").toString(),
            now = { NOW }, candleCache = cache,
        )
        val dxy = adapter.listMarkets().first()
        val candles = launch { adapter.watchKlines(dxy, Timeframe.H1).collect { error("Paused") } }
        withTimeout(TIMEOUT_MS) { readStarted.await() }
        val quote = async { adapter.watchTickers(listOf(dxy)).first() }
        assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS))
        resume.complete(Unit)
        val ticker = withTimeout(TIMEOUT_MS) { quote.await() }
        assertTrue(ticker.tradingPaused)
        assertFalse(ticker.confirmsPrice)
        repeat(2) { assertEquals("/swap-market", server.takeRequest(2, TimeUnit.SECONDS)?.url?.encodedPath) }
        candles.cancelAndJoin()
    }

    @Test
    fun delayedHistoryCannotReplaceAStreamRevisionInTheChartOrCache() = runBlocking {
        var saved = emptyList<Candle>()
        val cache = object : BingxCandleCache {
            override suspend fun read(key: MarketKey, timeframe: Timeframe) = saved
            override suspend fun write(key: MarketKey, timeframe: Timeframe, bars: List<Candle>) { saved = bars }
        }
        val websocket = Channel<WebSocket>(1)
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { websocket.trySend(webSocket) }
        }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(listener).build())
        val adapter = BingxAdapter(
            client, scope, restBase = server.url("/").toString(), wsUrl = server.url("/swap-market").toString(),
            now = { NOW }, candleCache = cache,
        )
        val dxy = adapter.listMarkets().first()
        val stream = async { adapter.watchKlines(dxy, Timeframe.H1).first() }
        val socket = withTimeout(TIMEOUT_MS) { websocket.receive() }
        assertEquals("/swap-market", server.takeRequest().url.encodedPath)
        val download = async(Dispatchers.IO) { adapter.downloadPage(dxy, Timeframe.H1, null, 500) }
        assertEquals("1h", server.takeRequest(3, TimeUnit.SECONDS)?.url?.queryParameter("interval"))
        try {
            val row = """{"c":"102","h":"103","l":"99","o":"100","v":"12","T":$LATEST_BAR}"""
            socket.send(gzip("""{"dataType":"$DXY_SYMBOL@kline_1h","data":[$row]}"""))
            assertEquals(102.0, withTimeout(TIMEOUT_MS) { stream.await() }.close, 0.0)
        } finally {
            server.enqueue(ok("""{"code":0,"data":[
                {"open":100,"high":103,"low":99,"close":101,"volume":10,"time":$LATEST_BAR}
            ]}"""))
        }
        assertEquals(102.0, withTimeout(TIMEOUT_MS) { download.await() }.single().close, 0.0)
        assertEquals(12.0, saved.single().volume, 0.0)
        assertEquals(saved, adapter.fetchChartPage(dxy, Timeframe.H1, null, 500).candles)
    }

    @Test
    fun shortSnapshotsAndSlowOrEmptyResponsesPreserveOlderCachedSessions() = runBlocking {
        var disk = listOf(OLDER_BAR, LATEST_BAR).map { Candle(it, 99.0, 102.0, 98.0, 100.0, 5.0) }
        val cache = object : BingxCandleCache {
            override suspend fun read(key: MarketKey, timeframe: Timeframe) = disk
            override suspend fun write(key: MarketKey, timeframe: Timeframe, bars: List<Candle>) {
                disk = disk + bars
            }
        }
        val source = BingxAdapter(
            client, scope, restBase = server.url("/").toString(), wsUrl = null, now = { NOW },
            candleGapMs = 0, chartTimeoutMs = 500L, requestBucket = TokenBucket(10.0, 10.0), candleCache = cache,
        )
        val dxy = source.listMarkets().first()
        server.enqueue(ok("""{"code":100204}"""))
        assertEquals(disk, source.fetchChartPage(dxy, Timeframe.M1, null, 500).candles)
        assertTrue(source.observeCachedChart(dxy.key, Timeframe.M1).first())
        server.enqueue(ok("""{"code":0,"data":[
            {"open":99,"close":100,"high":101,"low":98,"volume":5,"time":1797367800000}
        ]}"""))
        source.fetchOHLCV(dxy, Timeframe.M1, null, 97)
        server.enqueue(MockResponse.Builder().code(200).headersDelay(2, TimeUnit.SECONDS).body("{}").build())
        val result = withTimeout(1_500) { source.fetchChartPage(dxy, Timeframe.M1, null, 500) }
        assertEquals(3, result.candles.size)
        assertEquals(disk.map { it.openTime }, result.candles.map { it.openTime })
        assertTrue(source.observeCachedChart(dxy.key, Timeframe.M1).first())
    }

    private fun adapter(wsUrl: String? = null, tickerPollMs: Long = 20_000): BingxAdapter = BingxAdapter(
        client = client,
        scope = scope,
        restBase = server.url("/").toString(),
        wsUrl = wsUrl,
        tickerPollMs = tickerPollMs,
        now = { NOW },
        candleGapMs = 0, requestBucket = TokenBucket(capacity = 10.0, refillPerSecond = 10.0),
    )

    private fun ok(body: String): MockResponse = MockResponse.Builder().code(200).body(body).build()

    private fun restTicker(symbol: String = DXY_SYMBOL): String = """
        {"code":0,"msg":"","data":{
            "symbol":"$symbol","lastPrice":"105.42","openPrice":"105.55",
            "priceChangePercent":"-0.12","highPrice":"105.77","lowPrice":"105.32",
            "volume":"5863.3900","quoteVolume":"618794.26","closeTime":$CLOSE_TIME,
            "bidPrice":"105.39","askPrice":"105.42"
        }}
    """.trimIndent()

    private fun streamTicker(symbol: String, price: String = "105.40"): String = """
        {"dataType":"$DXY_SYMBOL@ticker","data":{
            "e":"24hTicker","E":${CLOSE_TIME + 10},"s":"$symbol","P":"0.00","c":"$price",
            "h":"105.77","l":"105.32","v":"5866.54","q":"619126.25","o":"105.42",
            "C":${CLOSE_TIME + 1},"A":"105.79","B":"105.40"
        }}
    """.trimIndent()

    private fun gzip(text: String): okio.ByteString = ByteArrayOutputStream().let { bytes ->
        GZIPOutputStream(bytes).use { it.write(text.encodeToByteArray()) }
        bytes.toByteArray().toByteString()
    }

    private companion object {
        const val DXY_SYMBOL = "NCSIDXY2USD-USDT"
        const val CLOSE_TIME = 1797367682000L
        const val LATEST_BAR = 1797364800000L
        const val OLDER_BAR = 1797357600000L
        const val NOW = 1797367900000L
        const val TIMEOUT_MS = 5_000L
    }
}
