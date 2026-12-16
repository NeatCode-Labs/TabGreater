package com.neatcode.tabgreater.ui.chart

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.neatcode.tabgreater.core.data.repo.ChartDrawingRepository
import com.neatcode.tabgreater.core.data.repo.MarketRepository
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.ExchangeRegistry
import com.neatcode.tabgreater.core.exchange.bingx.BingxAdapter
import com.neatcode.tabgreater.core.exchange.bingx.BingxCandleCache
import com.neatcode.tabgreater.core.exchange.ratelimit.TokenBucket
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.feature.chart.CandleType
import com.neatcode.tabgreater.feature.chart.ChartAvailability
import com.neatcode.tabgreater.feature.chart.ChartBridge
import com.neatcode.tabgreater.feature.chart.ChartTarget
import com.neatcode.tabgreater.feature.chart.ChartView
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TabGreaterTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class BingxPausedChartTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After fun stop() { scope.cancel() }

    @Test fun restartedAdapterOffersSavedIntervalAndRendersItDuringTheBreak() {
        val calls = AtomicInteger()
        val olderPages = AtomicInteger()
        val last = 1_797_370_200_000L
        var clock = last + 2_000_000L
        val resumed = last + 2 * Timeframe.M15.millis
        val rows = (31 downTo 0).joinToString(",") { n ->
            val t = last - n * Timeframe.M15.millis
            val v = 100 + (n % 5)
            """{"time":$t,"open":$v,"high":106,"low":99,"close":102,"volume":5}"""
        }
        // Exercise the real network decoder and WebView with a deterministic, offline session.
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val end = chain.request().url.queryParameter("endTime")
            val body = if (end != null) {
                // A short first page can trigger a viewport fill on wider WebViews.
                assertEquals((last - 31 * Timeframe.M15.millis - 1).toString(), end)
                assertEquals(5, calls.get())
                assertEquals(1, olderPages.incrementAndGet())
                """{"code":0,"data":[]}"""
            } else when (calls.incrementAndGet()) {
                1 -> """{"code":0,"data":[$rows]}"""
                2 -> """{"code":109415}"""
                3 -> """{"code":0,"data":[]}"""
                4 -> """{"code":0,"data":{"symbol":"NCSIDXY2USD-USDT","lastPrice":103,"closeTime":$clock}}"""
                5 -> """{"code":0,"data":[$rows,
                    {"time":$resumed,"open":102,"high":106,"low":99,"close":103,"volume":2}]}"""
                else -> throw java.io.IOException("No additional chart request expected")
            }
            Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(Protocol.HTTP_1_1).body(body.toResponseBody()).build()
        }.build()
        // Only the cache survives. BingxCacheRoomTest covers the production on-disk implementation.
        val cache = object : BingxCandleCache {
            val saved = mutableMapOf<Pair<MarketKey, Timeframe>, List<Candle>>()
            override suspend fun read(key: MarketKey, timeframe: Timeframe) = saved[key to timeframe].orEmpty()
            override suspend fun write(key: MarketKey, timeframe: Timeframe, bars: List<Candle>) {
                saved[key to timeframe] = bars
            }
        }
        fun newAdapter() = BingxAdapter(client, scope, wsUrl = null, now = { clock },
            candleGapMs = 0, requestBucket = TokenBucket(10.0, 10.0), candleCache = cache)
        val dxy = runBlocking {
            val first = newAdapter()
            first.listMarkets().first().also { first.fetchOHLCV(it, Timeframe.M15, null, 97) }
        }
        val adapter = newAdapter()
        runBlocking { adapter.fetchTickerBatch(listOf(dxy)) }
        val bridge = ChartBridge(scope, ExchangeRegistry(listOf(adapter)), OneMarket(dxy), NoDrawings)
        val pauses = adapter.observePause(dxy.key)
        var frame by mutableStateOf(Timeframe.D1)
        compose.setContent {
            TabGreaterTheme {
                val state by bridge.availability.collectAsState()
                val history by bridge.history.collectAsState()
                val target = ChartTarget(dxy.key, frame)
                val pause by pauses.collectAsState(initial = null)
                val ready = state == ChartAvailability.Ready(target)
                val refresh = rememberSessionRefresh(target, pause != null, ready, idle = true)
                Column(Modifier.fillMaxSize().background(TG.Background).systemBarsPadding()) {
                    if (ready && pause != null) HistorySourceLabel(history?.last, paused = true)
                    val failure = state as? ChartAvailability.Unavailable
                    if (failure?.target == target) {
                        ChartAvailabilityPanel(failure,
                            availableInterval = { adapter.availableInterval(dxy.key, frame) },
                            onInterval = { frame = it }, onRetry = { error("Unnecessary retry") })
                    }
                    ChartView(dxy, frame, emptyList(), CandleType.CANDLE_SOLID, false, 0,
                        bridge, Modifier.weight(1f).fillMaxSize(), sessionRefresh = refresh)
                }
            }
        }
        compose.waitUntil(15_000) {
            (bridge.availability.value as? ChartAvailability.Unavailable)?.failureKind == ExchangeFailureKind.MARKET_PAUSED
        }
        compose.onNodeWithText("No 1D candles", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.onNodeWithText("View 15m history").assertIsDisplayed().performClick()
        compose.waitUntil(15_000) {
            bridge.availability.value == ChartAvailability.Ready(ChartTarget(dxy.key, Timeframe.M15)) &&
                bridge.history.value?.count == 32
        }
        compose.onNodeWithText("Trading paused · Last candle", substring = true).assertIsDisplayed()
        assertEquals(last, bridge.history.value?.last)
        assertEquals(3, calls.get())
        clock += 300_000L
        runBlocking { adapter.fetchTickerBatch(listOf(dxy)) }
        compose.waitUntil(15_000) {
            bridge.availability.value == ChartAvailability.Ready(ChartTarget(dxy.key, Timeframe.M15)) &&
                bridge.history.value?.last == resumed && bridge.history.value?.count == 33
        }
        compose.onNodeWithText("Trading paused", substring = true).assertDoesNotExist()
        assertEquals(false, runBlocking { adapter.observeCachedChart(dxy.key, Timeframe.M15).first() })
        assertEquals(5, calls.get())
    }

    private class OneMarket(private val market: Market) : MarketRepository {
        override suspend fun getMarket(key: MarketKey) = market.takeIf { it.key == key }
        override suspend fun getMarkets(keys: Collection<MarketKey>) = mapOf(market.key to market)
        override suspend fun refreshMarkets(exchange: ExchangeId, force: Boolean) = Result.success(Unit)
        override suspend fun refreshAll(force: Boolean) = Unit
        override suspend fun searchPage(query: String, limit: Int, offset: Int,
            instrumentKind: InstrumentKind?, exchange: ExchangeId?) = listOf(market)
    }

    private object NoDrawings : ChartDrawingRepository {
        override suspend fun load(key: MarketKey): String? = null
        override suspend fun save(key: MarketKey, drawingsJson: String, now: Long) = Unit
        override suspend fun clear(key: MarketKey) = Unit
    }
}
