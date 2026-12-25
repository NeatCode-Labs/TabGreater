package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.model.IndexSample
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.feature.chart.CandleType
import com.neatcode.tabgreater.feature.chart.ChartSettings
import com.neatcode.tabgreater.feature.chart.IndexChartPoint
import com.neatcode.tabgreater.feature.chart.IndexChartSeries
import com.neatcode.tabgreater.feature.chart.IndicatorSpec
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** Daily points are never promoted to daily OHLC. Weeks start on Monday in UTC. */
internal enum class IndexInterval { DAY, WEEK, MONTH }

internal data class IndexBar(
    val start: LocalDate,
    val lastAt: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val observed: Int,
    val expected: Int,
) {
    val partial get() = observed < expected
}

/** Aggregate the index itself at each observation. Component highs can occur at different times. */
internal fun indexBars(index: MarketIndex, samples: List<IndexSample>, interval: IndexInterval): List<IndexBar> {
    if (interval == IndexInterval.DAY) return samples.map { sample ->
        val value = index.value(sample.caps)
        IndexBar(LocalDate.ofEpochDay(sample.utcDay), sample.fetchedAtMs, value, value, value, value, 1, 1)
    }
    val monday = TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)
    return samples.groupBy { sample ->
        val date = LocalDate.ofEpochDay(sample.utcDay)
        if (interval == IndexInterval.WEEK) date.with(monday) else date.withDayOfMonth(1)
    }.map { (start, group) ->
        val values = group.map { index.value(it.caps) }
        IndexBar(start, group.last().fetchedAtMs, values.first(), values.max(), values.min(), values.last(),
            group.size, if (interval == IndexInterval.WEEK) 7 else start.lengthOfMonth())
    }
}

/** An unfinished first day of a week must not roll the current price back to last week. */
internal fun headerSample(
    samples: List<IndexSample>,
    series: IndexChartSeries?,
    olderRange: Boolean,
): IndexSample? =
    if (olderRange && series != null) samples.lastOrNull { it.fetchedAtMs == series.lastSampleMs }
    else samples.lastOrNull()

/** Calendar gaps must not create flat bars or carry indicator state across missing observations. */
internal fun analysisRanges(index: MarketIndex, samples: List<IndexSample>): Map<Timeframe, List<IndexChartSeries>> {
    if (samples.size < 2) return emptyMap()
    val divisor = if (index.dominance) 1.0 else 1e9
    return buildMap {
        for (interval in IndexInterval.entries) {
            val (timeframe, unit) = when (interval) {
                IndexInterval.DAY -> Timeframe.D1 to ChronoUnit.DAYS
                IndexInterval.WEEK -> Timeframe.W1 to ChronoUnit.WEEKS
                IndexInterval.MONTH -> Timeframe.MN1 to ChronoUnit.MONTHS
            }
            val bars = indexBars(index, samples, interval).filter { interval == IndexInterval.DAY || it.observed >= 2 }
            val ranges = mutableListOf<IndexChartSeries>()
            var end = bars.size
            while (end >= 2) {
                var start = end - 1
                while (start > 0 && bars[start - 1].start.plus(1, unit) == bars[start].start) start--
                if (end - start >= 2) {
                    val points = bars.subList(start, end).map { bar ->
                        val timestamp = bar.start.toEpochDay() * MarketIndex.DAY_MS
                        if (interval == IndexInterval.DAY) IndexChartPoint(timestamp, bar.close / divisor)
                        else IndexChartPoint(
                            timestamp = timestamp,
                            close = bar.close / divisor,
                            open = bar.open / divisor,
                            high = bar.high / divisor,
                            low = bar.low / divisor,
                            samples = "${bar.observed}/${bar.expected}",
                        )
                    }
                    ranges += IndexChartSeries(index, timeframe, points, bars[end - 1].lastAt, afterGap = start > 0)
                }
                end = start
            }
            if (ranges.isNotEmpty()) put(timeframe, ranges)
        }
    }
}

/** Default to the newest range with at least two consecutive observations. */
internal fun analysisSeries(index: MarketIndex, samples: List<IndexSample>): Map<Timeframe, IndexChartSeries> =
    analysisRanges(index, samples).mapValues { it.value.first() }

/** First actual output for each built-in calculation, including the preceding close for RSI. */
internal val IndicatorSpec.firstResultAt: Int
    get() = when (name) {
        "MA", "EMA", "BOLL", "KDJ", "CCI", "DMI" -> calcParams.first()
        "MACD" -> calcParams[1]
        "RSI" -> calcParams.first() + 1
        "SAR" -> 1
        else -> Int.MAX_VALUE
    }

internal enum class IndexRestriction { VOLUME, RANGE, HISTORY }

internal fun archiveRestriction(spec: IndicatorSpec, snapshots: Boolean): IndexRestriction? = when {
    spec.requiresTrades -> IndexRestriction.VOLUME
    snapshots && spec.name in setOf("SAR", "KDJ", "CCI", "DMI") -> IndexRestriction.RANGE
    else -> null
}

internal fun IndexChartSeries.restriction(spec: IndicatorSpec) = archiveRestriction(spec, snapshots)
    ?: IndexRestriction.HISTORY.takeIf { points.size < spec.firstResultAt }

/** Each MA, EMA and RSI window is independent. A missing slow line need not hide a fast one. */
internal fun IndexChartSeries.effectiveSpec(spec: IndicatorSpec): IndicatorSpec = when (spec.name) {
    "MA", "EMA", "RSI" -> spec.copy(calcParams = spec.calcParams.filter { it + (if (spec.name == "RSI") 1 else 0) <= points.size })
    else -> spec
}

/** Temporary restrictions must not erase the user's choices when a different interval is opened. */
internal fun IndexChartSeries.settings(saved: ChartSettings) = saved.copy(
    timeframe = timeframe,
    candleType = if (snapshots) CandleType.AREA else saved.candleType,
    indicators = saved.indicators.filter { restriction(it) == null }.map(::effectiveSpec),
)
