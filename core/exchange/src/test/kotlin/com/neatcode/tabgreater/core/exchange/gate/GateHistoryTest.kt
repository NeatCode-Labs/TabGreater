package com.neatcode.tabgreater.core.exchange.gate

import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Timeframe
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
import java.util.zip.GZIPOutputStream

class GateHistoryTest {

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
    fun `futures_usdt archive scales volume by quantoMultiplier and disables spot minute snapshot fallback`() = runBlocking {
        val base = server.url("").toString().trimEnd('/')
        val history = GateHistory(client, base)
        val future = Market(
            key = MarketKey.of(ExchangeId.GATE, "PERP_AAPL", "USDT"),
            nativeSymbol = "AAPL_USDT",
            pricePrecision = 2,
            instrumentKind = InstrumentKind.PERPETUAL,
        )

        // 2025-01-01T00:00:00Z = 1735689600
        val csv = "1735689600,1000,215.5,216.0,215.0,215.2\n1735693200,2000,216.0,216.5,215.5,215.5\n"
        server.enqueue(MockResponse.Builder().body(Buffer().write(gzip(csv))).build())

        val page = history.before(future, Timeframe.H1, end = 1_735_696_800_000L, limit = 10, quantoMultiplier = 0.1)
        val req = server.takeRequest()
        assertEquals("/futures_usdt/candlesticks_1h/202501/AAPL_USDT-202501.csv.gz", req.target)
        assertEquals(2, page.candles.size)
        assertEquals(100.0, page.candles[0].volume, 1e-9)
        assertEquals(200.0, page.candles[1].volume, 1e-9)

        // Missing minute archive on futures MUST NOT fall back to Spot MINUTE_SNAPSHOTS (only 1 request).
        server.enqueue(MockResponse.Builder().code(404).build())
        val missing = history.before(future, Timeframe.M1, end = 1_735_696_800_000L, limit = 10, quantoMultiplier = 0.1)
        assertTrue(missing.candles.isEmpty())
        assertNull(missing.earlierEnd)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `GateAdapter skips GateHistory for PriceBasis INDEX`() = runBlocking {
        val base = server.url("").toString().trimEnd('/')
        val adapter = GateAdapter(
            client = client,
            scope = scope,
            restBase = base,
            futuresRestBase = base,
            archiveBase = base,
            clock = { 1_780_000_000_000L },
        )
        val future = Market(
            key = MarketKey.of(ExchangeId.GATE, "PERP_AAPL", "USDT"),
            nativeSymbol = "AAPL_USDT",
            pricePrecision = 2,
            instrumentKind = InstrumentKind.PERPETUAL,
        )
        // Requesting an endTime older than the 10,000-bar floor for INDEX must return empty without hitting archive.
        val bars = adapter.fetchPriceCandles(future, PriceBasis.INDEX, Timeframe.M1, endTime = 1_700_000_000_000L, limit = 10)
        assertTrue(bars.isEmpty())
        assertEquals(0, server.requestCount)
    }

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.US_ASCII)) }
        return out.toByteArray()
    }
}
