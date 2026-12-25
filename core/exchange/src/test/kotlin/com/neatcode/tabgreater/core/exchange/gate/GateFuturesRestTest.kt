package com.neatcode.tabgreater.core.exchange.gate

import com.neatcode.tabgreater.core.model.AssetClass
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.core.model.TradFiGroup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class GateFuturesRestTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var scope: CoroutineScope
    private lateinit var adapter: GateAdapter
    private val requests = CopyOnWriteArrayList<String>()
    private var handler: (RecordedRequest) -> MockResponse = { MockResponse.Builder().code(404).build() }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.target
                return handler(request)
            }
        }
        server.start()
        client = OkHttpClient()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val base = server.url("").toString().trimEnd('/')
        adapter = GateAdapter(
            client = client,
            scope = scope,
            restBase = base,
            futuresRestBase = base,
            archiveBase = null,
            clock = { 1_780_000_000_000L },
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
    fun `listMarketSnapshot filters delisting and non-ASCII contracts and classifies TradFi without crypto namesakes`() = runBlocking {
        handler = { req ->
            when {
                req.target.startsWith("/api/v4/spot/currency_pairs") ->
                    ok("""[{"id":"BTC_USDT","base":"BTC","quote":"USDT","precision":1,"trade_status":"tradable"}]""")
                req.target.startsWith("/api/v4/spot/currencies") -> ok("[]")
                req.target.startsWith("/api/v4/futures/usdt/contracts") -> ok(
                    """
                    [
                      {"name":"AAPL_USDT","in_delisting":false,"order_price_round":"0.01","quanto_multiplier":"0.1","contract_type":"stocks","is_pre_market":false},
                      {"name":"OPENAI_USDT","in_delisting":false,"order_price_round":"0.1","quanto_multiplier":"0.01","contract_type":"stocks","is_pre_market":true},
                      {"name":"US30_USDT","in_delisting":false,"order_price_round":"0.1","quanto_multiplier":"0.01","contract_type":"indices"},
                      {"name":"XAU_USDT","in_delisting":false,"order_price_round":"0.01","quanto_multiplier":"0.001","contract_type":"metals"},
                      {"name":"EURUSD_USDT","in_delisting":false,"order_price_round":"0.0001","quanto_multiplier":"1","contract_type":"forex"},
                      {"name":"USDC_USDT","in_delisting":false,"order_price_round":"0.0001","quanto_multiplier":"1","contract_type":"forex"},
                      {"name":"DIA_USDT","in_delisting":false,"order_price_round":"0.001","quanto_multiplier":"1","contract_type":"indices"},
                      {"name":"SPX_USDT","in_delisting":false,"order_price_round":"0.001","quanto_multiplier":"1","contract_type":"indices"},
                      {"name":"BTC3L_USDT","in_delisting":false,"order_price_round":"0.01","quanto_multiplier":"1","contract_type":"stocks"},
                      {"name":"OLD_USDT","in_delisting":true,"order_price_round":"0.01","quanto_multiplier":"1","contract_type":"stocks"},
                      {"name":"龙虾_USDT","in_delisting":false,"order_price_round":"0.01","quanto_multiplier":"1","contract_type":"direct"}
                    ]
                    """.trimIndent(),
                )
                else -> MockResponse.Builder().code(404).build()
            }
        }

        val snapshot = adapter.listMarketSnapshot()
        assertTrue(snapshot.isComplete)
        val byKey = snapshot.markets.associateBy { it.key }

        val aapl = byKey.getValue(MarketKey("gate:PERP_AAPL/USDT"))
        assertEquals(InstrumentKind.PERPETUAL, aapl.instrumentKind)
        assertEquals(AssetClass.STOCK, aapl.assetClass)
        assertEquals(MarketHours.TRADFI_SESSION, aapl.tradingSchedule)
        assertEquals(TradFiGroup.STOCKS, aapl.tradFiGroup)
        assertEquals("AAPL/USDT.P", aapl.displayName)
        assertEquals(2, aapl.pricePrecision)

        val openai = byKey.getValue(MarketKey("gate:PERP_OPENAI/USDT"))
        assertTrue(openai.description.orEmpty().contains("Pre-market"))
        assertEquals(TradFiGroup.STOCKS, openai.tradFiGroup)

        val us30 = byKey.getValue(MarketKey("gate:PERP_US30/USDT"))
        assertEquals(TradFiGroup.INDICES, us30.tradFiGroup)
        assertEquals(MarketHours.TRADFI_SESSION, us30.tradingSchedule)

        assertEquals(TradFiGroup.COMMODITIES, byKey.getValue(MarketKey("gate:PERP_XAU/USDT")).tradFiGroup)
        assertEquals(TradFiGroup.FOREX, byKey.getValue(MarketKey("gate:PERP_EURUSD/USDT")).tradFiGroup)

        assertNull(byKey.getValue(MarketKey("gate:PERP_USDC/USDT")).tradFiGroup)
        assertEquals(MarketHours.ALWAYS_24_7, byKey.getValue(MarketKey("gate:PERP_USDC/USDT")).tradingSchedule)
        assertNull(byKey.getValue(MarketKey("gate:PERP_DIA/USDT")).tradFiGroup)
        assertNull(byKey.getValue(MarketKey("gate:PERP_SPX/USDT")).tradFiGroup)
        assertNull(byKey.getValue(MarketKey("gate:PERP_BTC3L/USDT")).tradFiGroup)
        assertEquals(MarketHours.ALWAYS_24_7, byKey.getValue(MarketKey("gate:PERP_DIA/USDT")).tradingSchedule)

        assertFalse(byKey.containsKey(MarketKey("gate:PERP_OLD/USDT")))
        assertTrue(snapshot.markets.none { it.nativeSymbol.contains("龙虾") })
    }

    @Test
    fun `futures tickers populate indexPrice, markPrice, and quanto-scaled base volume`() = runBlocking {
        handler = { req ->
            when {
                req.target.startsWith("/api/v4/spot/currency_pairs") ->
                    ok("""[{"id":"BTC_USDT","base":"BTC","quote":"USDT","precision":1,"trade_status":"tradable"}]""")
                req.target.startsWith("/api/v4/spot/currencies") -> ok("[]")
                req.target.startsWith("/api/v4/futures/usdt/contracts") ->
                    ok("""[{"name":"AAPL_USDT","in_delisting":false,"order_price_round":"0.01","quanto_multiplier":"0.1","contract_type":"stocks"}]""")
                req.target.startsWith("/api/v4/futures/usdt/tickers") -> ok(
                    """
                    [{
                      "contract":"AAPL_USDT","last":"215.50","change_percentage":"2.50",
                      "high_24h":"218.00","low_24h":"210.00","volume_24h":"1000","volume_24h_settle":"21550",
                      "mark_price":"215.40","index_price":"215.30","highest_bid":"215.45","lowest_ask":"215.55"
                    }]
                    """.trimIndent(),
                )
                else -> MockResponse.Builder().code(404).build()
            }
        }
        val aapl = adapter.listMarkets().first { it.key == MarketKey("gate:PERP_AAPL/USDT") }
        val ticker = adapter.fetchTickers(listOf(aapl)).single()
        assertEquals(215.50, ticker.last, 1e-9)
        assertEquals(215.30, ticker.indexPrice!!, 1e-9)
        assertEquals(215.40, ticker.markPrice!!, 1e-9)
        assertEquals(100.0, ticker.volumeBase24h!!, 1e-9)
        assertEquals(21550.0, ticker.volumeQuote24h!!, 1e-9)
    }

    @Test
    fun `futures candlesticks support 1w natively, aggregate 1M from 1d without 30d, and zero index volume`() = runBlocking {
        handler = { req ->
            when {
                req.target.startsWith("/api/v4/spot/currency_pairs") ->
                    ok("""[{"id":"BTC_USDT","base":"BTC","quote":"USDT","precision":1,"trade_status":"tradable"}]""")
                req.target.startsWith("/api/v4/spot/currencies") -> ok("[]")
                req.target.startsWith("/api/v4/futures/usdt/contracts") ->
                    ok("""[{"name":"US30_USDT","in_delisting":false,"order_price_round":"0.1","quanto_multiplier":"0.01","contract_type":"indices"}]""")
                req.target.startsWith("/api/v4/futures/usdt/candlesticks") && req.target.contains("interval=1w") ->
                    ok("""[{"t":1736121600,"v":500,"o":"42000","h":"42500","l":"41900","c":"42400"}]""")
                req.target.startsWith("/api/v4/futures/usdt/candlesticks") && req.target.contains("interval=1d") -> ok(
                    """
                    [
                      {"t":1735689600,"v":1000,"o":"42000","h":"42600","l":"41800","c":"42200"},
                      {"t":1735776000,"v":2000,"o":"42200","h":"42900","l":"42100","c":"42800"}
                    ]
                    """.trimIndent(),
                )
                else -> MockResponse.Builder().code(404).build()
            }
        }
        val us30 = adapter.listMarkets().first { it.key == MarketKey("gate:PERP_US30/USDT") }

        val weekly = adapter.fetchPriceCandles(us30, PriceBasis.INDEX, Timeframe.W1, endTime = null, limit = 10)
        assertEquals(1, weekly.size)
        assertEquals(0.0, weekly.single().volume, 0.0)
        assertTrue(requests.any { it.contains("contract=index_US30_USDT") && it.contains("interval=1w") })

        val monthly = adapter.fetchOHLCV(us30, Timeframe.MN1, endTime = null, limit = 5)
        assertTrue(requests.any { it.contains("contract=US30_USDT") && it.contains("interval=1d") })
        assertTrue(requests.none { it.contains("30d") })
        assertEquals(1, monthly.size)
        assertEquals(42000.0, monthly.single().open, 1e-9)
        assertEquals(42900.0, monthly.single().high, 1e-9)
        assertEquals(41800.0, monthly.single().low, 1e-9)
        assertEquals(42800.0, monthly.single().close, 1e-9)
        assertEquals(30.0, monthly.single().volume, 1e-9)
    }

    @Test
    fun `cold-started adapter lazily loads quanto multipliers once via SingleFlight without prior listMarkets`() = runBlocking {
        handler = { req ->
            when {
                req.target.startsWith("/api/v4/futures/usdt/contracts") -> ok(
                    """
                    [
                      {"name":"AAPL_USDT","in_delisting":false,"order_price_round":"0.01","quanto_multiplier":"0.01","contract_type":"stocks"},
                      {"name":"XAU_USDT","in_delisting":false,"order_price_round":"0.01","quanto_multiplier":"0.0001","contract_type":"metals"}
                    ]
                    """.trimIndent(),
                )
                req.target.startsWith("/api/v4/futures/usdt/tickers") -> ok(
                    """
                    [{
                      "contract":"AAPL_USDT","last":"215.50","change_percentage":"1.00",
                      "volume_24h":"10000","volume_24h_settle":"21550","mark_price":"215.40","index_price":"215.30"
                    }]
                    """.trimIndent(),
                )
                req.target.startsWith("/api/v4/futures/usdt/candlesticks") -> ok(
                    """[{"t":1736121600,"v":50000,"o":"2900","h":"2910","l":"2890","c":"2905"}]""",
                )
                else -> MockResponse.Builder().code(404).build()
            }
        }
        val aapl = Market(
            key = MarketKey.of(ExchangeId.GATE, "PERP_AAPL", "USDT"),
            nativeSymbol = "AAPL_USDT",
            pricePrecision = 2,
            instrumentKind = InstrumentKind.PERPETUAL,
        )
        val xau = Market(
            key = MarketKey.of(ExchangeId.GATE, "PERP_XAU", "USDT"),
            nativeSymbol = "XAU_USDT",
            pricePrecision = 2,
            instrumentKind = InstrumentKind.PERPETUAL,
        )

        val (ticker, candles) = listOf(
            async { adapter.fetchTickers(listOf(aapl)).single() },
            async { adapter.fetchOHLCV(xau, Timeframe.H1, endTime = null, limit = 5) },
        ).awaitAll()

        val resolvedTicker = ticker as com.neatcode.tabgreater.core.model.Ticker
        @Suppress("UNCHECKED_CAST")
        val resolvedCandles = candles as List<com.neatcode.tabgreater.core.model.Candle>

        // 10,000 * 0.01 = 100.0 (not 10,000.0); 50,000 * 0.0001 = 5.0 (not 50,000.0)
        assertEquals(100.0, resolvedTicker.volumeBase24h!!, 1e-9)
        assertEquals(5.0, resolvedCandles.single().volume, 1e-9)
        assertEquals(1, requests.count { it.startsWith("/api/v4/futures/usdt/contracts") })
    }

    private fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()
}
