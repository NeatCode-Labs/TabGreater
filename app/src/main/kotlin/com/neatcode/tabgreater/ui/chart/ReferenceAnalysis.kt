package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.exchange.reference.Reading
import com.neatcode.tabgreater.core.exchange.reference.Reference
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.feature.chart.IndexChartPoint
import com.neatcode.tabgreater.feature.chart.IndexChartSeries
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

private fun LocalDate.midnight() = toEpochDay() * MarketIndex.DAY_MS

/** Weekends and holidays are normal. A publication hiatus (e.g. Treasury 30Y) is a hard
 * boundary for the renderer and indicator warmup, even in a coarser period. */
internal fun referenceRanges(
    reference: Reference,
    readings: List<Reading>,
    monthlyPrefix: List<Reading> = emptyList(),
): Map<Timeframe, List<IndexChartSeries>> {
    val weekly = reference is Reference.Weekly
    val maxGap = if (weekly) 14L else 7L
    val groups = mutableListOf<MutableList<Reading>>()
    for (reading in readings) {
        val prior = groups.lastOrNull()?.lastOrNull()
        require(prior == null || reading.day > prior.day)
        if (prior == null || reading.day > prior.day.plusDays(maxGap)) groups.add(mutableListOf())
        groups.last().add(reading)
    }
    val raw = if (weekly) Timeframe.W1 else Timeframe.D1
    val monday = TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)
    return buildMap {
        for (frame in listOf(Timeframe.D1, Timeframe.W1, Timeframe.MN1)) {
            if (weekly && frame == Timeframe.D1) continue
            val ranges = groups.asReversed().mapNotNull { samples ->
                var firstDay: LocalDate? = null
                var lastDay = samples.last().day
                val points = if (frame == raw) {
                    samples.map { IndexChartPoint(it.day.midnight(), it.value) }
                } else {
                    samples.groupBy { reading ->
                        if (frame == Timeframe.W1) reading.day.with(monday) else reading.day.withDayOfMonth(1)
                    }.mapNotNull bars@{ (start, period) ->
                        if (period.size < 2) return@bars null
                        if (firstDay == null) firstDay = period.first().day
                        lastDay = period.last().day
                        IndexChartPoint(
                            timestamp = start.midnight(), close = period.last().value, open = period.first().value,
                            high = period.maxOf { it.high ?: it.value }, low = period.minOf { it.low ?: it.value },
                            samples = period.size.toString() + if (weekly) "w" else "",
                        )
                    }
                }
                if (points.size < 2) return@mapNotNull null
                IndexChartSeries(null, frame, points, lastDay.midnight(), afterGap = samples !== groups.first(),
                    referenceKey = reference.key, weeklyInput = weekly,
                    firstSampleMs = (firstDay ?: samples.first().day).midnight(), rangeStartMs = samples.first().day.midnight())
            }
            if (ranges.isNotEmpty()) put(frame, ranges)
        }
    }
}
