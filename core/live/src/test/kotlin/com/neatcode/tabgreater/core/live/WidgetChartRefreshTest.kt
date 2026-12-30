package com.neatcode.tabgreater.core.live

import com.neatcode.tabgreater.core.data.repo.HistoryState
import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.data.repo.SparklineRepository
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.SparkPeriod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class WidgetChartRefreshTest {
    private val btc = MarketKey("binance:BTC/EUR")
    private val eth = MarketKey("binance:ETH/EUR")
    private val state = MutableStateFlow(LiveDiagnosticsState(widgetCount = 3))
    private val verified = Sparkline.EMPTY.copy(points = floatArrayOf(1f, 2f), updatedAt = 42L)
    private val requests = mutableListOf<MarketKey>()
    private val failures = mutableMapOf<MarketKey, Exception>()
    private var chart = verified
    private val repository = object : SparklineRepository {
        override fun observeSparkline(key: MarketKey, period: SparkPeriod) = error("No stream needed")
        override suspend fun refresh(keys: Collection<MarketKey>, period: SparkPeriod) {
            assertEquals(SparkPeriod.HOURS_24, period)
            for (key in keys) {
                requests += key
                failures[key]?.let { throw it }
            }
        }
        override suspend fun cached(key: MarketKey, period: SparkPeriod) = chart
    }

    @Test
    fun `a timeout survives a price update and a cached render until the next chart succeeds`() = runTest {
        failures[btc] = SocketTimeoutException("timeout")
        assertFalse(state.refreshWidgetCharts(setOf(btc), repository))
        assertEquals(WidgetChartIssue.TIMEOUT, state.value.chartIssues[btc])
        state.value = state.value.withRestRound(100).withWidgetRefresh(101, 3)
        assertEquals(WidgetChartIssue.TIMEOUT, state.value.chartIssues[btc])
        failures.clear()
        assertTrue(state.refreshWidgetCharts(setOf(btc), repository))
        assertTrue(state.value.chartIssues.isEmpty())
        assertEquals(101L, state.value.lastWidgetRefreshAt)
        assertEquals(listOf(btc, btc), requests)
    }

    @Test
    fun `a problem with one chart does not block the others or hide an unrelated failure`() = runTest {
        for (operation in listOf(WHAT_REST_ROUND, WHAT_WIDGET_REFRESH)) {
            val failed = LiveDiagnosticsState().withError(operation, IOException("Price or render failed"))
            state.value = failed
            failures[btc] = IOException("Chart failed")
            assertTrue(state.refreshWidgetCharts(setOf(btc, eth), repository))
            assertEquals(mapOf(btc to WidgetChartIssue.FAILED), state.value.chartIssues)
            assertEquals(failed.lastError, state.value.lastError)
            failures.clear()
            state.refreshWidgetCharts(setOf(btc), repository)
            assertEquals(failed, state.value)
        }
    }

    @Test
    fun `a live chart only resolves its own warning after history is verified`() {
        state.value = state.value.withChartResult(btc, WidgetChartIssue.TIMEOUT)
            .withChartResult(eth, WidgetChartIssue.FAILED)
        assertFalse(state.acceptWidgetChart(btc, verified.copy(history = HistoryState.CACHED)))
        assertEquals(2, state.value.chartIssues.size)
        assertTrue(state.acceptWidgetChart(btc, verified))
        assertEquals(mapOf(eth to WidgetChartIssue.FAILED), state.value.chartIssues)
    }

    @Test
    fun `daily indices and skipped rounds do not fetch candles or clear a timeout`() = runTest {
        val failed = state.value.withChartResult(btc, WidgetChartIssue.TIMEOUT)
        state.value = failed
        assertFalse(state.refreshWidgetCharts(emptySet(), repository))
        assertFalse(state.refreshWidgetCharts(setOf(MarketIndex.BTC_D.key), repository))
        assertTrue(requests.isEmpty())
        assertEquals(failed, state.value)
    }

    @Test
    fun `an empty or unverified history does not count as recovery`() = runTest {
        val failed = state.value.withChartResult(btc, WidgetChartIssue.TIMEOUT)
        state.value = failed
        val unverified = listOf(
            Sparkline.EMPTY,
            verified.copy(history = HistoryState.CACHED),
            verified.copy(history = HistoryState.INCOMPLETE),
            verified.copy(history = HistoryState.UNAVAILABLE),
        )
        for (result in unverified) {
            chart = result
            assertFalse(state.refreshWidgetCharts(setOf(btc), repository))
            assertEquals(failed, state.value)
        }
    }

    @Test
    fun `cancelling a request neither clears a warning nor records an error`() = runTest {
        val failed = state.value.withChartResult(btc, WidgetChartIssue.TIMEOUT)
        state.value = failed
        failures[btc] = CancellationException("Session changed")
        try {
            state.refreshWidgetCharts(setOf(btc, eth), repository)
            fail("Cancellation was swallowed")
        } catch (_: CancellationException) {
            assertEquals(failed, state.value)
            assertEquals(listOf(btc), requests)
        }
    }
}
