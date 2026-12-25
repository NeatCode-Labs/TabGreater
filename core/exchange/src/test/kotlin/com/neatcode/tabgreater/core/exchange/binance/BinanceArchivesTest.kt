package com.neatcode.tabgreater.core.exchange.binance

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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BinanceArchivesTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun `monthly and daily ZIP archives parse klines and indexPriceKlines and fall back gracefully on 404`() = runBlocking {
        val base = server.url("").toString().trimEnd('/')
        val archives = BinanceArchives(client, base)
        val market = Market(
            key = MarketKey.of(ExchangeId.BINANCE, "PERP_AAPL", "USDT"),
            nativeSymbol = "AAPLUSDT",
            pricePrecision = 2,
            instrumentKind = InstrumentKind.PERPETUAL,
        )

        val csv = """
            open_time,open,high,low,close,volume,close_time
            1735689600000,200.0,205.0,199.0,204.0,1234.5,1735693199999
            1735693200000,204.0,206.0,203.0,205.5,567.0,1735696799999
        """.trimIndent()

        // Monthly klines ZIP hit
        server.enqueue(MockResponse.Builder().body(Buffer().write(zip("AAPLUSDT-1h-2025-01.csv", csv))).build())
        val klines = archives.before(market, PriceBasis.LAST, Timeframe.H1, end = 1_735_696_800_000L, limit = 10)!!
        assertEquals("/monthly/klines/AAPLUSDT/1h/AAPLUSDT-1h-2025-01.zip", server.takeRequest().target)
        assertEquals(2, klines.candles.size)
        assertEquals(1234.5, klines.candles[0].volume, 1e-9)

        // Monthly 404 -> falls back to daily indexPriceKlines ZIP with volume forced to 0.0
        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(MockResponse.Builder().body(Buffer().write(zip("AAPLUSDT-1h-2025-01-01.csv", csv))).build())
        val indexPage = archives.before(market, PriceBasis.INDEX, Timeframe.H1, end = 1_735_696_800_000L, limit = 10)!!
        assertEquals("/monthly/indexPriceKlines/AAPLUSDT/1h/AAPLUSDT-1h-2025-01.zip", server.takeRequest().target)
        assertEquals("/daily/indexPriceKlines/AAPLUSDT/1h/AAPLUSDT-1h-2025-01-01.zip", server.takeRequest().target)
        assertEquals(2, indexPage.candles.size)
        assertEquals(0.0, indexPage.candles[0].volume, 0.0)

        // Both monthly and daily 404 -> returns null cleanly
        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(MockResponse.Builder().code(404).build())
        assertNull(archives.before(market, PriceBasis.LAST, Timeframe.H1, end = 1_738_368_000_000L, limit = 10))
    }

    @Test
    fun `BinanceRest accepts USDC TradFi perpetuals, classifies underlyingType, and skips malformed kline rows`() = runBlocking {
        val base = server.url("").toString().trimEnd('/')
        val rest = BinanceRest(client, base, futures = true, logger = {})
        server.enqueue(
            MockResponse.Builder().body(
                """
                {
                  "symbols": [
                    {"symbol":"AAPLUSDC","status":"TRADING","baseAsset":"AAPL","quoteAsset":"USDC","marginAsset":"USDC","contractType":"TRADIFI_PERPETUAL","underlyingType":"EQUITY","underlyingSubType":[],"pricePrecision":2,"filters":[{"filterType":"PRICE_FILTER","tickSize":"0.01"}]},
                    {"symbol":"SPYUSDT","status":"TRADING","baseAsset":"SPY","quoteAsset":"USDT","marginAsset":"USDT","contractType":"TRADIFI_PERPETUAL","underlyingType":"EQUITY","underlyingSubType":["ETF"],"pricePrecision":2,"filters":[{"filterType":"PRICE_FILTER","tickSize":"0.01"}]},
                    {"symbol":"XAUUSDT","status":"TRADING","baseAsset":"XAU","quoteAsset":"USDT","marginAsset":"USDT","contractType":"TRADIFI_PERPETUAL","underlyingType":"COMMODITY","pricePrecision":2,"filters":[{"filterType":"PRICE_FILTER","tickSize":"0.01"}]},
                    {"symbol":"EURUSDT","status":"TRADING","baseAsset":"EUR","quoteAsset":"USDT","marginAsset":"USDT","contractType":"TRADIFI_PERPETUAL","underlyingType":"FX","pricePrecision":4,"filters":[{"filterType":"PRICE_FILTER","tickSize":"0.0001"}]}
                  ]
                }
                """.trimIndent(),
            ).build(),
        )

        val markets = rest.listMarkets().associateBy { it.key }
        val aapl = markets.getValue(MarketKey("binance:PERP_AAPL/USDC"))
        assertEquals(AssetClass.STOCK, aapl.assetClass)
        assertEquals(MarketHours.TRADFI_SESSION, aapl.tradingSchedule)
        assertEquals(TradFiGroup.STOCKS, aapl.tradFiGroup)
        assertEquals(TradFiGroup.ETFS, markets.getValue(MarketKey("binance:PERP_SPY/USDT")).tradFiGroup)
        assertEquals(TradFiGroup.COMMODITIES, markets.getValue(MarketKey("binance:PERP_XAU/USDT")).tradFiGroup)
        assertEquals(TradFiGroup.FOREX, markets.getValue(MarketKey("binance:PERP_EUR/USDT")).tradFiGroup)

        // Malformed row mixed with valid row must not throw.
        server.enqueue(
            MockResponse.Builder().body(
                """[["bad"],[1735689600000,"200.0","205.0","199.0","204.0","10.0",1735693199999]]""",
            ).build(),
        )
        val bars = rest.candles(aapl, Timeframe.H1, endTime = null, limit = 5)
        assertEquals(1, bars.size)
        assertTrue(bars.single().close == 204.0)
    }

    private fun zip(entryName: String, content: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry(entryName))
            zos.write(content.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return out.toByteArray()
    }
}
