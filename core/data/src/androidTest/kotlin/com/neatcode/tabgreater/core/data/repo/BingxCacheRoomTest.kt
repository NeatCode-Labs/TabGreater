package com.neatcode.tabgreater.core.data.repo

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.neatcode.tabgreater.core.data.db.BingxCacheDatabase
import com.neatcode.tabgreater.core.data.db.BingxHistorySync
import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.exchange.bingx.BingxAdapter
import com.neatcode.tabgreater.core.exchange.bingx.BingxCandleCache
import com.neatcode.tabgreater.core.exchange.bingx.BingxHistoryDownloader
import com.neatcode.tabgreater.core.exchange.ratelimit.TokenBucket
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BingxCacheRoomTest {
    @Test fun upgradePreservesExistingDxyBarsWithoutClaimingACompletedDownload() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val helper = MigrationTestHelper(
            instrumentation, BingxCacheDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory(),
        )
        val name = "bingx-upgrade-" + System.nanoTime() + ".db"
        try {
            helper.createDatabase(name, 1).use { db ->
                db.execSQL(
                    """INSERT INTO candles (market_key, timeframe, open_time, open, high, low, close, volume)
                       VALUES ('bingx:PERP_DXY/USDT', '1M', 1796083200000, 100, 102, 98, 101, 5)""",
                )
            }
            helper.runMigrationsAndValidate(name, 3, true).use { db ->
                db.query("SELECT close FROM candles WHERE market_key='bingx:PERP_DXY/USDT' AND timeframe='1M'").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(101.0, it.getDouble(0), 0.0)
                }
                db.query("SELECT * FROM history_sync").use { assertEquals(0, it.count) }
                db.query("SELECT * FROM reopenings").use { assertEquals(0, it.count) }
                db.query("SELECT * FROM cooldown").use { assertEquals(0, it.count) }
            }
        } finally {
            instrumentation.targetContext.deleteDatabase(name)
        }
    }

    @Test fun restartedAdapterRendersDxyDuringPauseAndEnforcesPerIntervalLimit() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "candles-test-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getCacheDir() = directory
        }
        val file = directory.resolve(BingxCacheDatabase.NAME)
        val calls = AtomicInteger()
        val time = 1_797_370_200_000L
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val json = when (calls.incrementAndGet()) {
                1 -> """{"code":0,"data":[
                    {"open":99,"close":100,"high":101,"low":98,"volume":5,"time":FIRST},
                    {"open":100,"close":101,"high":102,"low":99,"volume":4,"time":$time}
                ]}""".replace("FIRST", (time - Timeframe.H1.millis).toString())
                2 -> """{"code":109415}"""
                3 -> """{"code":0,"data":[]}"""
                else -> throw java.io.IOException("No history requests expected during a pause")
            }
            Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(Protocol.HTTP_1_1).body(json.toResponseBody()).build()
        }.build()
        fun adapter(cache: BingxCandleCache) = BingxAdapter(
            client, this, wsUrl = null, candleCache = cache, now = { time + 60_000L },
            candleGapMs = 0, requestBucket = TokenBucket(10.0, 10.0),
        )
        try {
            val first = BingxCacheDatabase.build(context)
            val original = try {
                val source = adapter(RoomBingxCandleCache(first.candles()))
                val dxy = source.listMarkets().first()
                source.fetchChartPage(dxy, Timeframe.H1, null, 500).candles
            } finally { first.close() }
            assertTrue(file.isFile)
            assertEquals(2, original.size)

            val reopened = BingxCacheDatabase.build(context)
            try {
                val cache = RoomBingxCandleCache(reopened.candles())
                val source = adapter(cache)
                val (dxy, dow) = source.listMarkets()
                val missing = runCatching { source.fetchChartPage(dxy, Timeframe.D1, null, 500) }
                assertTrue(missing.isFailure)
                assertEquals(Timeframe.H1, source.availableInterval(dxy.key, Timeframe.D1))
                assertNull(source.availableInterval(dow.key, Timeframe.D1))
                val page = source.fetchChartPage(dxy, Timeframe.H1, null, 500)
                assertEquals(original.map { it.openTime }, page.candles.map { it.openTime })
                assertEquals(original.map { it.close }, page.candles.map { it.close })
                assertFalse(page.canLoadOlder)
                assertTrue(source.observeCachedChart(dxy.key, Timeframe.H1).first())
                assertEquals(3, calls.get())
                val bars = (0..BingxCandleCache.MAX_BARS).map { n ->
                    Candle(time - n * 60_000L, 100.0, 102.0, 98.0, 101.0, 5.0)
                }.asReversed()
                cache.write(dxy.key, Timeframe.M1, bars.take(1_000))
                cache.write(dxy.key, Timeframe.M1, bars.drop(1_000))
                cache.write(dxy.key, Timeframe.M1, listOf(bars.last().copy(close = 100.5)))
                val result = reopened.candles().latest(dxy.key.value, "1m", 2_000)
                assertEquals(BingxCandleCache.MAX_BARS, result.size)
                assertEquals(bars[1].openTime, result.last().openTime)
                assertEquals(100.5, result.first().close, 0.0)
                assertEquals(2, cache.read(dxy.key, Timeframe.H1).size)
                assertTrue(cache.read(dow.key, Timeframe.M1).isEmpty())
                val checkpoint = BingxHistorySync(dxy.key.value, "1h", time)
                reopened.candles().markSynced(checkpoint)
                assertEquals(listOf(checkpoint), reopened.candles().historySync(dxy.key.value))
                cache.deferUntil(time + 900_000L)
                cache.saveReopening(dxy.key, time + 1_000_000L)
                reopened.candles().deleteByKeys(listOf(dxy.key.value))
                assertTrue(cache.reopenings(time).isEmpty())
                assertTrue(reopened.candles().historySync(dxy.key.value).isEmpty())
                assertTrue(cache.read(dxy.key, Timeframe.H1).isEmpty())
                cache.write(dxy.key, Timeframe.H1, original)
                assertTrue(reopened.candles().historySync(dxy.key.value).isEmpty())
                assertEquals(time + 900_000L, cache.retryAt())
            } finally { reopened.close() }
        } finally {
            SQLiteDatabase.deleteDatabase(file)
            directory.delete()
        }
    }

    @Test fun scheduledReopeningFillsEveryDxyIntervalAndSurvivesProcessRestart() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "opening-test-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getCacheDir() = directory
        }
        val open = 1_797_383_100_000L
        val nextBreak = open + 72_000_000L
        var now = open - 120_000L
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            requests.incrementAndGet()
            val json = if (url.encodedPath.endsWith("/tradingSchedule")) {
                val status = if (now < open || now >= nextBreak) "close" else "open"
                """{"code":0,"data":[{"symbol":"NCSIDXY2USD-USDT","marketStatus":"$status",
                    "sessions":[{"startTime":1797371699000,"endTime":$open,"type":"NO_TRADING"}]}]}"""
            } else if (url.encodedPath.endsWith("/ticker")) {
                """{"code":109415}"""
            } else {
                check(now >= open && now < nextBreak)
                val frame = Timeframe.fromId(checkNotNull(url.queryParameter("interval")))
                val last = open - 60_000L
                val first = last - frame.millis
                """{"code":0,"data":[
                    {"open":99,"close":100,"high":101,"low":98,"volume":5,"time":$first},
                    {"open":100,"close":101,"high":102,"low":99,"volume":4,"time":$last}
                ]}"""
            }
            Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(Protocol.HTTP_1_1).body(json.toResponseBody()).build()
        }.build()
        fun source(db: BingxCacheDatabase) = BingxAdapter(
            client, this, wsUrl = null, candleCache = RoomBingxCandleCache(db.candles()),
            now = { now }, candleGapMs = 0, requestBucket = TokenBucket(100.0, 100.0),
        )
        val dxy = MarketKey("bingx:PERP_DXY/USDT")
        try {
            val db = BingxCacheDatabase.build(context)
            try {
                val adapter = source(db)
                val downloader = BingxHistoryDownloader(adapter, { now }, TokenBucket(100.0, 100.0))
                val paused = runCatching { downloader.refresh(dxy, emptyMap()) { _, _ -> error("Paused") } }
                assertEquals(120_000L, (paused.exceptionOrNull() as ExchangeHttpException).retryAfterMs)
                assertEquals(1, requests.get())
                assertTrue(db.candles().latest(dxy.value, "1M", 1).isEmpty())
                assertEquals(listOf(dxy.value), db.candles().distinctKeys())
            } finally { db.close() }

            val atOpen = BingxCacheDatabase.build(context)
            try {
                val adapter = source(atOpen)
                val market = adapter.listMarkets().first { it.key == dxy }
                val downloader = BingxHistoryDownloader(adapter, { now }, TokenBucket(100.0, 100.0))
                val chart = runCatching { adapter.fetchChartPage(market, Timeframe.MN1, null, 500) }
                assertEquals(120_000L, (chart.exceptionOrNull() as ExchangeHttpException).retryAfterMs)
                assertEquals(open, adapter.observePause(dxy).first()?.retryAt)
                assertTrue(runCatching { downloader.refresh(dxy, emptyMap()) { _, _ -> error("Paused") } }.isFailure)
                assertEquals(1, requests.get())
                now = open
                downloader.refresh(dxy, emptyMap()) { frame, at ->
                    atOpen.candles().markSynced(BingxHistorySync(dxy.value, frame.id, at))
                }
                assertEquals(2 + Timeframe.entries.size, requests.get())
                assertNull(adapter.observePause(dxy).first())
                assertTrue(atOpen.candles().reopenings(now).isEmpty())
            } finally { atOpen.close() }

            val restored = BingxCacheDatabase.build(context)
            try {
                val adapter = source(restored)
                val market = adapter.listMarkets().first { it.key == dxy }
                assertEquals(Timeframe.entries.size, restored.candles().historySync(dxy.value).size)
                now = nextBreak
                adapter.fetchTickerBatch(listOf(market))
                for (frame in Timeframe.entries) {
                    assertEquals(2, adapter.fetchChartPage(market, frame, null, 500).candles.size)
                    assertTrue(adapter.observeCachedChart(dxy, frame).first())
                }
                assertEquals(4 + Timeframe.entries.size, requests.get())
            } finally { restored.close() }
        } finally {
            SQLiteDatabase.deleteDatabase(directory.resolve(BingxCacheDatabase.NAME))
            directory.delete()
        }
    }
}
