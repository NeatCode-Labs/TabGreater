package com.neatcode.tabgreater.core.live

import android.util.Log
import com.neatcode.tabgreater.core.data.repo.HistoryState
import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.data.repo.SparklineRepository
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.SparkPeriod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.net.SocketTimeoutException

enum class WidgetChartIssue { TIMEOUT, FAILED }

/** A restored cache or an incomplete stream can still contain the old graph. */
internal fun MutableStateFlow<LiveDiagnosticsState>.acceptWidgetChart(key: MarketKey, chart: Sparkline): Boolean {
    if (chart.history != HistoryState.VERIFIED || chart.isEmpty) return false
    if (key in value.chartIssues) update { it.withChartResult(key, null) }
    return true
}

internal fun LiveDiagnosticsState.withChartResult(key: MarketKey, issue: WidgetChartIssue?): LiveDiagnosticsState =
    when {
        chartIssues[key] == issue -> this
        issue == null -> copy(chartIssues = chartIssues - key)
        else -> copy(chartIssues = chartIssues + (key to issue))
    }

/**
 * Keep the repository's sequential request order and record the result for each pair.
 * A failure on one market still allows the other charts to be drawn in this round.
 */
internal suspend fun MutableStateFlow<LiveDiagnosticsState>.refreshWidgetCharts(
    keys: Set<MarketKey>,
    repository: SparklineRepository,
): Boolean {
    var refreshed = false
    for (key in keys) {
        if (key.exchange == ExchangeId.INDICES) continue
        try {
            repository.refresh(listOf(key), SparkPeriod.HOURS_24)
            // A skipped market or an empty reply can return normally. Check only a recovering
            // pair, from the session cache, without a second network request.
            if (key in value.chartIssues) {
                val chart = repository.cached(key, SparkPeriod.HOURS_24)
                if (!acceptWidgetChart(key, chart)) continue
            }
            refreshed = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("WidgetCharts", "Chart refresh failed", e)
            val issue = if (e is SocketTimeoutException) WidgetChartIssue.TIMEOUT else WidgetChartIssue.FAILED
            update { it.withChartResult(key, issue) }
        }
    }
    return refreshed
}

/**
 * Show the latest price with the existing graph before waiting for candle requests. A slow or
 * failed candle top-up must not hold an already fetched price off the home screen. Only rebuild
 * the graph when the rate-limited top-up ran; cancellation still belongs to the calling session.
 */
internal suspend fun refreshPricesBeforeSparklines(
    refreshPrices: suspend () -> Unit,
    render: suspend (includeSparklines: Boolean) -> Unit,
    refreshSparklines: suspend () -> Boolean,
) {
    refreshPrices()
    render(false)
    if (refreshSparklines()) render(true)
}
