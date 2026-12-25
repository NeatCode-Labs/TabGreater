package com.neatcode.tabgreater.core.exchange.gate

import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.DerivativesMetrics
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class GateFuturesSocketTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var scope: CoroutineScope
    private lateinit var adapter: GateAdapter

    private val requests = CopyOnWriteArrayList<String>()
    private val serverSockets = Channel<WebSocket>(Channel.UNLIMITED)
    private val serverMessages = Channel<String>(Channel.UNLIMITED)

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            serverSockets.trySend(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            serverMessages.trySend(text)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.target
                return when {
                    request.target.startsWith("/v4/ws/usdt") -> MockResponse.Builder().webSocketUpgrade(listener).build()
                    request.target.startsWith("/api/v4/spot/currency_pairs") ->
                        MockResponse.Builder().body("""[{"id":"BTC_USDT","base":"BTC","quote":"USDT","precision":1,"trade_status":"tradable"}]""").build()
                    request.target.startsWith("/api/v4/spot/currencies") -> MockResponse.Builder().body("[]").build()
                    request.target.startsWith("/api/v4/futures/usdt/contracts") ->
                        MockResponse.Builder().body("""[{"name":"AAPL_USDT","in_delisting":false,"order_price_round":"0.01","quanto_multiplier":"0.1","contract_type":"stocks"}]""").build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
        client = OkHttpClient()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val restBase = server.url("").toString().trimEnd('/')
        val wsUrl = "ws://${server.hostName}:${server.port}/v4/ws/usdt"
        adapter = GateAdapter(
            client = client,
            scope = scope,
            restBase = restBase,
            wsBase = "ws://${server.hostName}:${server.port}/ws/v4/",
            futuresRestBase = restBase,
            futuresWsBase = wsUrl,
            pingIntervalMs = 60_000L,
            archiveBase = null,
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
    fun `futures tickers and candlesticks decode JsonArray results with swapped v and a and live index stream`() = runBlocking {
        val aapl = adapter.listMarkets().first { it.key == MarketKey("gate:PERP_AAPL/USDT") }

        val tickers = Channel<Ticker>(Channel.UNLIMITED)
        val lastCandles = Channel<Candle>(Channel.UNLIMITED)
        val indexCandles = Channel<Candle>(Channel.UNLIMITED)

        val tickerJob = scope.launch { adapter.watchTickers(listOf(aapl)).collect { tickers.send(it) } }
        val lastJob = scope.launch { adapter.watchKlines(aapl, Timeframe.M1).collect { lastCandles.send(it) } }
        val indexJob = scope.launch {
            adapter.watchPriceCandles(aapl, PriceBasis.INDEX, Timeframe.M1).collect { indexCandles.send(it) }
        }

        val socket = withTimeout(TIMEOUT_MS) { serverSockets.receive() }
        val subs = listOf(
            withTimeout(TIMEOUT_MS) { serverMessages.receive() },
            withTimeout(TIMEOUT_MS) { serverMessages.receive() },
            withTimeout(TIMEOUT_MS) { serverMessages.receive() },
        )
        assertTrue(subs.any { it.contains("futures.tickers") && it.contains("AAPL_USDT") })
        assertTrue(subs.any { it.contains("futures.candlesticks") && it.contains("[\"1m\",\"AAPL_USDT\"]") })
        assertTrue(subs.any { it.contains("futures.candlesticks") && it.contains("[\"1m\",\"index_AAPL_USDT\"]") })

        socket.send(
            """{"time_ms":1780000001000,"channel":"futures.tickers","event":"update","result":[{"contract":"AAPL_USDT","last":"215.50","change_percentage":"1.5","mark_price":"215.40","index_price":"215.30","volume_24h":"500"}]}""",
        )
        val tick = withTimeout(TIMEOUT_MS) { tickers.receive() }
        assertEquals(215.50, tick.last, 1e-9)
        assertEquals(215.30, tick.indexPrice!!, 1e-9)
        assertEquals(215.40, tick.markPrice!!, 1e-9)
        assertEquals(50.0, tick.volumeBase24h!!, 1e-9)

        socket.send(
            """{"time_ms":1780000002000,"channel":"futures.candlesticks","event":"update","result":[{"t":1780000000,"v":200,"c":"215.5","h":"216.0","l":"215.0","o":"215.1","a":"4310.0","n":"1m_AAPL_USDT","w":true}]}""",
        )
        val lastBar = withTimeout(TIMEOUT_MS) { lastCandles.receive() }
        assertEquals(20.0, lastBar.volume, 1e-9)
        assertTrue(lastBar.closed)

        socket.send(
            """{"time_ms":1780000003000,"channel":"futures.candlesticks","event":"update","result":[{"t":1780000000,"v":999,"c":"215.3","h":"215.4","l":"215.2","o":"215.25","a":"0","n":"1m_index_AAPL_USDT","w":false}]}""",
        )
        val idxBar = withTimeout(TIMEOUT_MS) { indexCandles.receive() }
        assertEquals(215.3, idxBar.close, 1e-9)
        assertEquals(0.0, idxBar.volume, 0.0)

        tickerJob.cancelAndJoin()
        lastJob.cancelAndJoin()
        indexJob.cancelAndJoin()
    }

    @Test
    fun `cold-started websocket streams lazily load quanto multipliers before scaling ticker volume and OI`() = runBlocking {
        // Deliberately do NOT call adapter.listMarkets() before opening WS streams (simulating Room-cached restart).
        val aapl = Market(
            key = MarketKey.of(ExchangeId.GATE, "PERP_AAPL", "USDT"),
            nativeSymbol = "AAPL_USDT",
            pricePrecision = 2,
            instrumentKind = InstrumentKind.PERPETUAL,
        )

        val tickers = Channel<Ticker>(Channel.UNLIMITED)
        val metrics = Channel<DerivativesMetrics>(Channel.UNLIMITED)

        val tickerJob = scope.launch { adapter.watchTickers(listOf(aapl)).collect { tickers.send(it) } }
        val metricsJob = scope.launch { adapter.watchMetrics(aapl).collect { metrics.send(it) } }

        val socket = withTimeout(TIMEOUT_MS) { serverSockets.receive() }
        val sub = withTimeout(TIMEOUT_MS) { serverMessages.receive() }
        assertTrue(sub.contains("futures.tickers") && sub.contains("AAPL_USDT"))

        socket.send(
            """{"time_ms":1780000001000,"channel":"futures.tickers","event":"update","result":[{"contract":"AAPL_USDT","last":"215.50","change_percentage":"1.5","mark_price":"215.40","index_price":"215.30","volume_24h":"500","total_size":"1000"}]}""",
        )
        val tick = withTimeout(TIMEOUT_MS) { tickers.receive() }
        val metric = withTimeout(TIMEOUT_MS) { metrics.receive() }

        // quanto_multiplier = 0.1 -> volume = 50.0 (not 500.0), OI = 100.0 (not 1000.0)
        assertEquals(50.0, tick.volumeBase24h!!, 1e-9)
        assertEquals(100.0, metric.openInterest!!.quantity, 1e-9)
        assertEquals(21_540.0, metric.openInterest!!.notional!!, 1e-6)
        assertEquals(1, requests.count { it.startsWith("/api/v4/futures/usdt/contracts") })

        tickerJob.cancelAndJoin()
        metricsJob.cancelAndJoin()
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
