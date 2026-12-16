package com.neatcode.tabgreater.core.exchange.bingx

import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.exchange.ratelimit.TokenBucket
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BingxHistoryDownloaderTest {
    private val server = MockWebServer()
    private val client = OkHttpClient()
    private var time = 1_797_370_200_000L
    private val symbol = "NCSIDXY2USD-USDT"
    private val key = MarketKey("bingx:PERP_DXY/USDT")
    private val done = mutableMapOf<Timeframe, Long>()
    private val saved = mutableMapOf<Timeframe, MutableSet<Long>>()
    private var waitUntil = 0L

    private val cache = object : BingxCandleCache {
        override suspend fun read(key: MarketKey, timeframe: Timeframe) = emptyList<Candle>()
        override suspend fun write(key: MarketKey, timeframe: Timeframe, bars: List<Candle>) {
            assertEquals(this@BingxHistoryDownloaderTest.key, key)
            saved.getOrPut(timeframe) { mutableSetOf() }.addAll(bars.map { it.openTime })
        }
        override suspend fun retryAt() = waitUntil
        override suspend fun deferUntil(timestamp: Long) { waitUntil = timestamp }
    }

    @Before fun start() { server.start() }
    @After fun close() {
        server.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    private fun CoroutineScope.adapter() = BingxAdapter(
        client, this, restBase = server.url("/").toString(), wsUrl = null, now = { time },
        candleGapMs = 0, requestBucket = TokenBucket(100.0, 100.0), candleCache = cache,
    )

    private suspend fun sync(source: BingxAdapter): Long? =
        BingxHistoryDownloader(source, { time }, TokenBucket(100.0, 100.0)).refresh(key, done) { frame, at ->
            done[frame] = at
        }

    private fun enqueue(body: String) = server.enqueue(MockResponse.Builder().code(200).body(body).build())

    private fun session(status: String = "open", start: Long = time + 86_400_000, end: Long = start + 60_000) {
        enqueue("""{"code":0,"data":[{"symbol":"$symbol","marketStatus":"$status",
            "sessions":[{"startTime":$start,"endTime":$end,"type":"NO_TRADING"}]}]}""")
    }

    private fun candles(count: Int = 2, before: Long = time, spacing: Long = 60_000L) {
        val bars = (1..count).joinToString(",") { n ->
            val t = before - n * spacing
            """{"time":$t,"open":100,"high":101,"low":99,"close":101,"volume":5}"""
        }
        enqueue("""{"code":0,"data":[$bars]}""")
    }

    @Test fun pausedMarketWaitsThenDownloadsEveryIntervalWithoutOpeningAChart() = runBlocking {
        val adapter = adapter()
        val open = time + 3_600_000L
        session("close", time, open)
        val blocked = runCatching { sync(adapter) }.exceptionOrNull() as ExchangeHttpException
        assertEquals(ExchangeFailureKind.MARKET_PAUSED, blocked.kind)
        assertEquals(open - time, blocked.retryAfterMs)
        assertTrue(done.isEmpty())
        assertTrue(saved.isEmpty())
        time = open - 1
        assertTrue(runCatching { sync(adapter) }.isFailure)
        assertEquals(1, server.requestCount)
        time = open
        session()
        repeat(Timeframe.entries.size) { candles() }
        assertEquals(time + 21_600_000L, sync(adapter))
        assertEquals(Timeframe.entries.toSet(), done.keys)
        assertEquals(done.keys, saved.keys)
        assertNull(adapter.observePause(key).first())
        assertEquals(2 + Timeframe.entries.size, server.requestCount)
        // No repeated candles when re-enabling or reconciling a just-finished pass.
        session()
        sync(adapter)
        assertEquals(3 + Timeframe.entries.size, server.requestCount)
    }

    @Test fun throttlingSurvivesProcessRestartAndCompletedIntervalsAreSkipped() = runBlocking {
        session()
        candles()
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "90").build())
        val first = runCatching { sync(adapter()) }.exceptionOrNull() as ExchangeHttpException
        assertEquals(ExchangeFailureKind.RATE_LIMITED, first.kind)
        assertEquals(time + 90_000L, waitUntil)
        assertEquals(setOf(Timeframe.MN1), done.keys)
        time += 60_000L
        val restored = adapter()
        val retry = runCatching { sync(restored) }.exceptionOrNull() as ExchangeHttpException
        assertEquals(ExchangeFailureKind.DEFERRED, retry.kind)
        assertEquals(30_000L, retry.retryAfterMs)
        assertEquals(3, server.requestCount)
        time += 30_000L
        session()
        repeat(Timeframe.entries.size - 1) { candles() }
        sync(restored)
        assertEquals(Timeframe.entries.size + 3, server.requestCount)
        assertEquals(Timeframe.entries.toSet(), done.keys)
    }

    @Test fun aLimitOnOlderHistoryDoesNotLeaveOtherIntervalsEmptyOrRepeatTheFirstPages() = runBlocking {
        session()
        repeat(Timeframe.entries.size) { i ->
            if (i == 3) candles(1_000) else candles()
        }
        enqueue("""{"code":100410}""")
        val error = runCatching { sync(adapter()) }.exceptionOrNull() as ExchangeHttpException
        assertEquals(ExchangeFailureKind.RATE_LIMITED, error.kind)
        assertEquals(Timeframe.entries.toSet(), done.keys)
        assertEquals(done.keys, saved.keys)
        server.takeRequest()
        repeat(Timeframe.entries.size) { assertNull(server.takeRequest().url.queryParameter("endTime")) }
        assertTrue(server.takeRequest().url.queryParameter("endTime") != null)
        time = waitUntil
        session()
        sync(adapter())
        assertEquals(Timeframe.entries.size + 3, server.requestCount)
    }

    @Test fun shorterThousandBarPageIsExtendedToTheCacheLimitWithoutOverlap() = runBlocking {
        done.putAll(Timeframe.entries.filterNot { it == Timeframe.H1 }.associateWith { time })
        session()
        candles(1_000)
        val before = time - 1_000L * 60_000
        candles(440, before)
        sync(adapter())
        assertEquals(1_440, saved.getValue(Timeframe.H1).size)
        assertEquals(3, server.requestCount)
        server.takeRequest()
        assertEquals("1440", server.takeRequest().url.queryParameter("limit"))
        val page = server.takeRequest().url
        assertEquals("661", page.queryParameter("limit"))
        assertEquals((before - 1).toString(), page.queryParameter("endTime"))
    }

    @Test fun aWeekendAtTheStartOfAnHourlyPageDoesNotTruncateHistory() = runBlocking {
        done.putAll(Timeframe.entries.filterNot { it == Timeframe.H1 }.associateWith { time })
        session()
        // 992 actual candles across 1,393 hourly slots with the first 47 slots closed.
        val hour = Timeframe.H1.millis
        candles(992, before = time - 401 * hour, spacing = hour)
        candles(530, before = time - 1393 * hour, spacing = hour)
        sync(adapter())
        assertEquals(3, server.requestCount)
        assertTrue(saved.getValue(Timeframe.H1).size >= 1_440)
    }

    @Test fun updatesOnlyRecentCandlesBeforeClosingAndSleepsUntilReopening() = runBlocking {
        done.putAll(Timeframe.entries.associateWith { time - 600_000L })
        val close = time + 120_000L
        val open = close + 3_600_000L
        session("open", close, open)
        repeat(Timeframe.entries.size) { candles() }
        assertEquals(open, sync(adapter()))
        server.takeRequest()
        val queries = List(Timeframe.entries.size) { server.takeRequest().url }
        assertEquals(Timeframe.entries.map { it.id }.toSet(), queries.map { it.queryParameter("interval") }.toSet())
        assertEquals("13", queries.first { it.queryParameter("interval") == "1m" }.queryParameter("limit"))
        assertEquals("3", queries.first { it.queryParameter("interval") == "1M" }.queryParameter("limit"))
    }

    @Test fun aMidBatchPauseStopsFurtherRequestsAndDoesNotCertifyADiskFallback() = runBlocking {
        val reopen = time + 7_200_000L
        session()
        candles()
        enqueue("""{"code":109415}""")
        session("close", time, reopen)
        val error = runCatching { sync(adapter()) }.exceptionOrNull() as ExchangeHttpException
        assertEquals(ExchangeFailureKind.MARKET_PAUSED, error.kind)
        assertEquals(reopen - time, error.retryAfterMs)
        assertEquals(setOf(Timeframe.MN1), done.keys)
        assertEquals(4, server.requestCount)
    }
}
