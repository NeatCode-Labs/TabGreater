package com.neatcode.tabgreater.core.exchange.binance

import app.cash.turbine.test
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.exchangeFailureKind
import com.neatcode.tabgreater.core.model.BinanceFuturesPrice
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

class BinanceFuturesTest {
    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var adapter: BinanceAdapter
    @Volatile private var reply: (RecordedRequest) -> MockResponse = { fail(404) }

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = reply(request)
        }
        server.start()
        adapter = BinanceAdapter(
            client, scope, restBase = server.url("/").toString(), wsBase = "ws://${server.hostName}:${server.port}",
            futuresRestBase = server.url("/").toString(),
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun `catalogue preserves spot and includes trading USDT perpetual indices and coins`() = runTest {
        reply = { request ->
            when (request.url.encodedPath) {
                "/api/v3/exchangeInfo" -> ok(spotCatalogue)
                "/fapi/v1/exchangeInfo" -> if (request.url.query == null) ok(futuresCatalogue) else fail(400)
                else -> fail(404)
            }
        }
        val snapshot = adapter.listMarketSnapshot()
        val markets = snapshot.markets.associateBy { it.key.value }
        assertTrue(snapshot.isComplete)
        assertEquals(setOf("binance:BTC/USDT", "binance:PERP_BTC/USDT", "binance:PERP_BTCDOM/USDT", "binance:PERP_XAU/USDT", "binance:PERP_ETH/USDC"), markets.keys)
        assertEquals(InstrumentKind.SPOT, markets.getValue("binance:BTC/USDT").instrumentKind)
        with(markets.getValue("binance:PERP_BTC/USDT")) {
            assertEquals(InstrumentKind.PERPETUAL, instrumentKind)
            assertEquals("BTCUSDT", nativeSymbol)
            assertEquals("BTC", underlying)
            assertEquals("BTC/USDT.P", displayName)
            assertEquals(1, pricePrecision)
            assertEquals(0.1, tickSize!!, 0.0)
        }
        assertEquals("BTCDOM", markets.getValue("binance:PERP_BTCDOM/USDT").underlying)
    }

    @Test
    fun `empty successful catalogue cannot archive the other side of a partial refresh`() = runTest {
        val emptyCatalogue = """{"symbols":[]}"""
        reply = { request -> if (request.url.encodedPath.startsWith("/api/")) ok(spotCatalogue) else ok(emptyCatalogue) }
        val spot = adapter.listMarketSnapshot()
        assertFalse(spot.isComplete)
        assertEquals(listOf(spotMarket.key), spot.markets.map { it.key })
        reply = { request -> if (request.url.encodedPath.startsWith("/api/")) ok(emptyCatalogue) else ok(futuresCatalogue) }
        val futures = adapter.listMarketSnapshot()
        assertFalse(futures.isComplete)
        assertTrue(futures.markets.all { it.instrumentKind == InstrumentKind.PERPETUAL })
        assertTrue(futures.markets.any { it.key == futuresMarket.key })
    }

    @Test
    fun `catalogue marks each single-source failure as partial`() = runTest {
        reply = { request -> if (request.url.encodedPath.startsWith("/api/")) ok(spotCatalogue) else fail(503) }
        val spot = adapter.listMarketSnapshot()
        assertFalse(spot.isComplete)
        assertEquals(listOf(spotMarket.key), spot.markets.map { it.key })

        reply = { request -> if (request.url.encodedPath.startsWith("/fapi/")) ok(futuresCatalogue) else fail(451) }
        val futures = adapter.listMarketSnapshot()
        assertFalse(futures.isComplete)
        assertEquals(listOf(futuresMarket.key, MarketKey("binance:PERP_BTCDOM/USDT"), MarketKey("binance:PERP_XAU/USDT"), MarketKey("binance:PERP_ETH/USDC")), futures.markets.map { it.key })
    }

    @Test
    fun `REST tickers and klines for the same symbol take separate routes with distinct values`() = runTest {
        reply = { request ->
            when (request.url.encodedPath) {
                "/api/v3/ticker/24hr" -> ok("[${ticker("701")}]")
                "/fapi/v1/ticker/24hr" -> ok(ticker("702"))
                "/api/v3/ticker/bookTicker" -> ok("[${book("700.9", "701.1")}]")
                "/fapi/v1/ticker/bookTicker" -> ok(book("701.9", "702.1"))
                "/api/v3/klines" -> ok("[${bar("701", "21")}]")
                "/fapi/v1/klines" -> ok("[${bar("702", "11")}]")
                else -> fail(404)
            }
        }
        val tickers = adapter.fetchTickerBatch(listOf(spotMarket, futuresMarket))
        assertTrue(tickers.failures.isEmpty())
        assertEquals(701.0, tickers.values.getValue(spotMarket.key).last, 0.0)
        assertEquals(702.0, tickers.values.getValue(futuresMarket.key).last, 0.0)
        assertEquals(700.9, tickers.values.getValue(spotMarket.key).bid!!, 0.0)
        assertEquals(702.1, tickers.values.getValue(futuresMarket.key).ask!!, 0.0)
        val candle = adapter.fetchOHLCV(futuresMarket, Timeframe.H1, endTime = 3_600_000, limit = 10_000).single()
        assertEquals(702.0, candle.close, 0.0)
        assertEquals(11.0, candle.volume, 0.0)
        assertEquals(701.0, adapter.fetchOHLCV(spotMarket, Timeframe.H1, limit = 2).single().close, 0.0)
        val requests = List(6) { nextRequest() }.associateBy { it.url.encodedPath }
        assertEquals("BTCUSDT", requests.getValue("/fapi/v1/ticker/24hr").url.queryParameter("symbol"))
        assertEquals("BTCUSDT", requests.getValue("/fapi/v1/ticker/bookTicker").url.queryParameter("symbol"))
        assertEquals("1500", requests.getValue("/fapi/v1/klines").url.queryParameter("limit"))
        assertEquals("3599999", requests.getValue("/fapi/v1/klines").url.queryParameter("endTime"))
    }

    @Test
    fun `a futures rate limit defers other contracts without blocking spot`() = runTest {
        reply = { request ->
            when (request.url.encodedPath) {
                "/api/v3/ticker/24hr" -> ok("[${ticker("701")}]")
                "/api/v3/ticker/bookTicker" -> ok("[]")
                "/fapi/v1/ticker/24hr" -> MockResponse.Builder().code(429).addHeader("Retry-After", "60").build()
                else -> fail(404)
            }
        }
        val another = futuresMarket.copy(key = MarketKey("binance:PERP_NEO/USDT"), nativeSymbol = "NEOUSDT")
        val snapshot = adapter.fetchTickerBatch(listOf(spotMarket, futuresMarket, another))
        assertEquals(setOf(spotMarket.key), snapshot.values.keys)
        assertEquals(ExchangeFailureKind.RATE_LIMITED, snapshot.failures.getValue(futuresMarket.key).exchangeFailureKind())
        assertEquals(ExchangeFailureKind.RATE_LIMITED, snapshot.failures.getValue(another.key).exchangeFailureKind())
        assertEquals(1, List(3) { nextRequest() }.count { it.url.encodedPath.startsWith("/fapi/") })
        assertEquals(701.0, adapter.fetchTickers(listOf(spotMarket)).single().last, 0.0)
    }

    @Test
    fun `one historical interest file is sorted into exact UTC buckets and never crosses symbols or days`() = runTest {
        val before = 1_735_776_000_000L
        val archive = BinanceInterestArchive(client, server.url("/").toString())
        fun data(vararg rows: String) {
            val bytes = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("BTCUSDT-metrics-2025-01-01.csv"))
                zip.write("create_time,symbol,sum_open_interest,sum_open_interest_value,extra\n".toByteArray())
                for (line in rows) zip.write("$line\n".toByteArray())
            }
            reply = { MockResponse.Builder().body(okio.Buffer().write(bytes.toByteArray())).build() }
        }
        data("2025-01-01 01:00:00,BTCUSDT,89,222.3,1", "2025-01-01 00:05:00,BTCUSDT,80,200,2",
            "2025-01-01 00:00:00,BTCUSDT,81.01,190,3")
        val minute = archive.day(futuresMarket, Timeframe.M1, before)
        assertEquals(listOf(81.01, 80.0, 89.0), minute.map { it.quantity })
        assertEquals("/BTCUSDT/BTCUSDT-metrics-2025-01-01.zip", nextRequest().url.encodedPath)
        assertEquals(listOf(81.01, 89.0), archive.day(futuresMarket, Timeframe.H1, before).map { it.quantity })
        data("2025-01-02 00:00:00,BTCUSDT,1,1,1")
        assertTrue(archive.day(futuresMarket, Timeframe.H1, before).isEmpty())
        data("2025-01-01 00:00:00,ETHUSDT,99,1,1")
        assertTrue(archive.day(futuresMarket, Timeframe.H1, before).isEmpty())
        data("2025-01-01 00:00:00,BTCUSDT,2,1,1", "2025-01-01 00:00:00,BTCUSDT,3,1,1")
        assertTrue(archive.day(futuresMarket, Timeframe.H1, before).isEmpty())
        assertTrue(archive.day(futuresMarket, Timeframe.W1, before).isEmpty())
        assertEquals(5, server.requestCount)
    }

    @Test
    fun `official price candles have no traded volume and historical interest retains sample time and value`() = runTest {
        reply = { request ->
            when (request.url.encodedPath) {
                "/fapi/v1/markPriceKlines" -> ok("[${bar("703", "ignore")}]")
                "/fapi/v1/indexPriceKlines" -> ok("[${bar("704", "ignore")}]")
                "/futures/data/openInterestHist" -> ok("""[
                    {"symbol":"BTCUSDT","sumOpenInterest":"203.5","sumOpenInterestValue":"13.2","timestamp":300000},
                    {"symbol":"BTCUSDT","sumOpenInterest":"319.5","sumOpenInterestValue":"19.4","timestamp":600000},
                    {"symbol":"BTCUSDT","sumOpenInterest":"110.0","sumOpenInterestValue":"7.1","timestamp":100000}
                ]""")
                else -> fail(404)
            }
        }
        val mark = adapter.fetchFuturesPriceCandles(futuresMarket, BinanceFuturesPrice.MARK, Timeframe.M1, limit = 5).single()
        val index = adapter.fetchFuturesPriceCandles(futuresMarket, BinanceFuturesPrice.INDEX, Timeframe.MN1, limit = 5).single()
        assertEquals(703.0, mark.close, 0.0)
        assertEquals(704.0, index.close, 0.0)
        assertEquals(0.0, mark.volume, 0.0)
        assertEquals(0.0, index.volume, 0.0)
        val history = adapter.fetchOpenInterestHistory(futuresMarket, Timeframe.M1, endTime = 600_000, limit = 10_000)
        adapter.fetchOpenInterestHistory(futuresMarket, Timeframe.MN1, limit = 50)
        assertEquals(listOf(100_000L, 300_000L), history.map { it.timestamp })
        assertEquals(203.5, history.last().quantity, 0.0)
        assertEquals(13.2, history.last().notional!!, 0.0)

        val markQuery = nextRequest().url
        assertEquals("1m", markQuery.queryParameter("interval"))
        assertEquals("BTCUSDT", markQuery.queryParameter("symbol"))
        val indexQuery = nextRequest().url
        assertEquals("1M", indexQuery.queryParameter("interval"))
        assertEquals("BTCUSDT", indexQuery.queryParameter("pair"))
        assertNull(indexQuery.queryParameter("symbol"))
        val minuteInterest = nextRequest().url
        assertEquals("5m", minuteInterest.queryParameter("period"))
        assertEquals("500", minuteInterest.queryParameter("limit"))
        assertEquals("599999", minuteInterest.queryParameter("endTime"))
        assertEquals("1d", nextRequest().url.queryParameter("period"))
    }

    @Test
    fun `live index polling emits an official closing bar and next forming bar`() = runTest {
        val requests = AtomicInteger()
        val now = System.currentTimeMillis()
        reply = {
            if (requests.getAndIncrement() == 0) ok("[${bar("703", "ignore", now - 100, now + 100_000)}]")
            else ok("[${bar("704", "ignore", now - 100, now - 1)},${bar("705", "ignore", now, now + 100_000)}]")
        }
        val candles = adapter.watchFuturesPriceCandles(futuresMarket, BinanceFuturesPrice.INDEX, Timeframe.M1).take(3).toList()
        assertEquals(listOf(703.0, 704.0, 705.0), candles.map { it.close })
        assertEquals(listOf(false, true, false), candles.map { it.closed })
        assertTrue(candles.all { it.volume == 0.0 })
        assertEquals(2, requests.get())
    }

    @Test
    fun `price metrics seed from REST and stream independently of open interest`() = runBlocking {
        val marketSocket = WebSocketProbe()
        val now = System.currentTimeMillis()
        reply = { request ->
            when (request.url.encodedPath) {
                "/fapi/v1/premiumIndex" -> ok("""{"symbol":"BTCUSDT","markPrice":"701","indexPrice":"699","lastFundingRate":"0.0001","nextFundingTime":${now + 10_000},"time":$now}""")
                "/fapi/v1/openInterest" -> ok("""{"symbol":"BTCUSDT","openInterest":"19.5","time":$now}""")
                "/market/stream" -> marketSocket.upgrade()
                else -> fail(404)
            }
        }
        adapter.watchFuturesMetrics(futuresMarket).test(timeout = 15.seconds) {
            var seed = awaitItem()
            while (seed.markPrice == null || seed.openInterest == null) seed = awaitItem()
            assertEquals(701.0, seed.markPrice!!, 0.0)
            assertEquals(699.0, seed.indexPrice!!, 0.0)
            assertEquals(0.0001, seed.fundingRate!!, 0.0)
            assertEquals(19.5, seed.openInterest!!.quantity, 0.0)
            val socket = marketSocket.nextSocket()
            assertTrue(marketSocket.nextMessage().contains("btcusdt@markPrice"))
            socket.send("""{"stream":"btcusdt@markPrice","data":{"E":${now + 100},"p":"702","i":"700","r":"-0.001","T":${now + 20_000}}}""")
            val update = awaitItem()
            assertEquals(702.0, update.markPrice!!, 0.0)
            assertEquals(700.0, update.indexPrice!!, 0.0)
            assertEquals(-0.001, update.fundingRate!!, 0.0)
            assertEquals(now + 20_000, update.nextFundingTime)
            assertEquals(now + 100, update.priceTimestamp)
            assertEquals(seed.openInterest, update.openInterest)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `same-symbol live tickers and candles isolate routes and restore futures subscriptions on reconnect`() = runBlocking {
        val spotSocket = WebSocketProbe()
        val marketSocket = WebSocketProbe()
        val publicSocket = WebSocketProbe()
        reply = { request ->
            when (request.url.encodedPath) {
                "/stream" -> spotSocket.upgrade()
                "/market/stream" -> marketSocket.upgrade()
                "/public/stream" -> publicSocket.upgrade()
                else -> fail(404)
            }
        }
        adapter.watchTickers(listOf(spotMarket, futuresMarket)).test(timeout = 15.seconds) {
            val spot = spotSocket.nextSocket()
            val futures = marketSocket.nextSocket()
            val book = publicSocket.nextSocket()
            assertTrue(spotSocket.nextMessage().contains("btcusdt@miniTicker"))
            assertTrue(marketSocket.nextMessage().contains("btcusdt@miniTicker"))
            assertTrue(publicSocket.nextMessage().contains("btcusdt@bookTicker"))
            spot.send(miniTicker("701"))
            futures.send(miniTicker("702"))
            val mapped = listOf(awaitItem(), awaitItem()).associateBy { it.key }
            assertEquals(701.0, mapped.getValue(spotMarket.key).last, 0.0)
            assertEquals(702.0, mapped.getValue(futuresMarket.key).last, 0.0)
            book.send("""{"stream":"btcusdt@bookTicker","data":{"s":"BTCUSDT","b":"701.9","a":"702.1"}}""")
            val quote = awaitItem()
            assertEquals(futuresMarket.key, quote.key)
            assertEquals(701.9, quote.bid!!, 0.0)
            assertFalse(quote.confirmsPrice)

            adapter.watchKlines(futuresMarket, Timeframe.H1).test(timeout = 15.seconds) {
                assertTrue(marketSocket.nextMessage().contains("btcusdt@kline_1h"))
                futures.close(1012, "Test reconnect")
                val reconnected = marketSocket.nextSocket()
                val subscription = marketSocket.nextMessage()
                assertTrue(subscription, subscription.contains("btcusdt@miniTicker"))
                assertTrue(subscription, subscription.contains("btcusdt@kline_1h"))
                reconnected.send("""{"stream":"btcusdt@kline_1h","data":{"k":{"t":1000,"o":"700","h":"709","l":"698","c":"704","v":"11","x":false}}}""")
                assertEquals(704.0, awaitItem().close, 0.0)
                cancelAndIgnoreRemainingEvents()
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun nextRequest(): RecordedRequest = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))

    private class WebSocketProbe : WebSocketListener() {
        private val sockets = Channel<WebSocket>(Channel.UNLIMITED)
        private val messages = Channel<String>(Channel.UNLIMITED)

        override fun onOpen(webSocket: WebSocket, response: Response) { sockets.trySend(webSocket) }
        override fun onMessage(webSocket: WebSocket, text: String) { messages.trySend(text) }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }

        fun upgrade(): MockResponse = MockResponse.Builder().webSocketUpgrade(this).build()
        suspend fun nextSocket(): WebSocket = withTimeout(10_000) { sockets.receive() }
        suspend fun nextMessage(): String = withTimeout(10_000) { messages.receive() }
    }

    private companion object {
        val spotMarket = Market(MarketKey.of(ExchangeId.BINANCE, "BTC", "USDT"), "BTCUSDT", 2)
        val futuresMarket = Market(
            MarketKey.of(ExchangeId.BINANCE, "PERP_BTC", "USDT"), "BTCUSDT", 1, instrumentKind = InstrumentKind.PERPETUAL,
        )
        val spotCatalogue = """{"symbols":[{"symbol":"BTCUSDT","status":"TRADING","baseAsset":"BTC","quoteAsset":"USDT","isSpotTradingAllowed":true}]}"""
        val futuresCatalogue = """{"symbols":[
            {"symbol":"BTCUSDT","baseAsset":"BTC","quoteAsset":"USDT","status":"TRADING","contractType":"PERPETUAL","underlyingType":"COIN","pricePrecision":2,"filters":[{"filterType":"PRICE_FILTER","tickSize":"0.1000"}]},
            {"symbol":"BTCDOMUSDT","baseAsset":"BTCDOM","quoteAsset":"USDT","status":"TRADING","contractType":"PERPETUAL","underlyingType":"INDEX","pricePrecision":2},
            {"symbol":"XAUUSDT","baseAsset":"XAU","quoteAsset":"USDT","marginAsset":"USDT","status":"TRADING","contractType":"TRADIFI_PERPETUAL","underlyingType":"COMMODITY"},
            {"symbol":"ETHUSDC","baseAsset":"ETH","quoteAsset":"USDC","status":"TRADING","contractType":"PERPETUAL"},
            {"symbol":"BTCUSDT_261225","baseAsset":"BTC","quoteAsset":"USDT","status":"TRADING","contractType":"CURRENT_QUARTER"},
            {"symbol":"OLDUSDT","baseAsset":"OLD","quoteAsset":"USDT","status":"SETTLING","contractType":"PERPETUAL"}
        ]}"""

        fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()
        fun fail(code: Int) = MockResponse.Builder().code(code).body("fixture unavailable").build()
        fun ticker(last: String) = """{"symbol":"BTCUSDT","lastPrice":"$last","openPrice":"680","highPrice":"760","lowPrice":"610","volume":"14","quoteVolume":"9000","closeTime":2000}"""
        fun book(bid: String, ask: String) = """{"symbol":"BTCUSDT","bidPrice":"$bid","askPrice":"$ask"}"""
        fun bar(close: String, volume: String, openTime: Long = 1, closeTime: Long = 3_599_999) =
            """[$openTime,"700","760","600","$close","$volume",$closeTime]"""
        fun miniTicker(last: String) = """{"stream":"btcusdt@miniTicker","data":{"c":"$last","o":"680","h":"760","l":"610","v":"14","q":"9000","E":2000}}"""
    }
}
