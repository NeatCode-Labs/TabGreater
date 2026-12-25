package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.exchange.reference.Reference
import com.neatcode.tabgreater.core.exchange.reference.ReferenceHistory
import com.neatcode.tabgreater.core.exchange.reference.ReferenceRepository
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.feature.chart.ArchivePage
import com.neatcode.tabgreater.feature.chart.ChartArchives
import com.neatcode.tabgreater.feature.chart.ChartTarget
import com.neatcode.tabgreater.feature.chart.IndexChartPoint
import com.neatcode.tabgreater.ui.search.TradFi
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters

internal fun Reference.supports(frame: Timeframe) =
    frame == Timeframe.MN1 || frame == Timeframe.W1 || frame == Timeframe.D1

/** Market data always wins the whole overlapping UTC period, including a partial listing bar. */
internal class TradFiArchives(private val repository: ReferenceRepository) : ChartArchives {
    override fun supports(target: ChartTarget): Boolean {
        val reference = TradFi.entry(target.market)?.reference ?: return false
        return (target.source == null || target.source == PriceBasis.INDEX) &&
            target.before == null && reference.supports(target.timeframe)
    }

    override suspend fun earlier(target: ChartTarget, before: Long?): ArchivePage {
        require(supports(target))
        val reference = requireNotNull(TradFi.entry(target.market)?.reference)
        val history = repository.chartHistory(reference)
        return archivePage(reference, history, target.timeframe, before)
    }
}

private fun LocalDate.periodStart(frame: Timeframe): LocalDate = when (frame) {
    Timeframe.MN1 -> withDayOfMonth(1)
    Timeframe.W1 -> with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    else -> this
}

internal fun archivePage(
    reference: Reference, history: ReferenceHistory, frame: Timeframe, before: Long?,
): ArchivePage {
    require(reference.supports(frame))
    val cut = before?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().periodStart(frame) }
    if (history.earlier.isNotEmpty()) {
        // Let the newer daily source own the entire transition week or month. Keep older
        // monthly averages only where there are no daily readings from either publisher.
        val firstPeriod = history.earlier.first().day.periodStart(frame)
        val earlier = priceArchive(reference, ReferenceHistory(history.earlier, false,
            monthlyPrefix = history.monthlyPrefix.takeWhile { it.day < firstPeriod }), frame,
            minOf(history.readings.firstOrNull()?.day?.periodStart(frame) ?: LocalDate.MAX, cut ?: LocalDate.MAX))
        if (history.readings.isEmpty()) return earlier.copy(source = history.earlierSource ?: reference.source,
            earlierSource = history.earlierSource, earlierThrough = earlier.points.lastOrNull()?.timestamp, partial = true)
        val current = archivePage(reference, history.copy(earlier = emptyList(), monthlyPrefix = emptyList()), frame, before)
        if (earlier.points.isEmpty()) return current
        return current.copy(
            points = earlier.points + current.points,
            start = earlier.start, through = current.through ?: earlier.through,
            earlierSource = history.earlierSource, earlierThrough = earlier.points.last().timestamp,
            monthlySource = earlier.monthlySource, monthlyThrough = earlier.monthlyThrough,
            breaks = earlier.breaks + listOfNotNull(current.points.firstOrNull()?.timestamp) + current.breaks,
        )
    }
    // A real WTI spot price can be negative. Keep signed daily observations out of the
    // positive-only market-index candle path. Longer EIA periods still use weekly averages.
    if (reference is Reference.Weekly && frame == Timeframe.D1) return priceArchive(reference, history, frame, cut)
    val limit = cut?.toEpochDay()?.times(MarketIndex.DAY_MS) ?: Long.MAX_VALUE
    // A monthly Dow reading, for example, has an end-of-month stamp. Compare
    // against the start of the exchange period, not the exchange's first tick.
    val series = referenceRanges(reference, history.readings, history.monthlyPrefix)[frame].orEmpty()
    val runs = series.asReversed().map { segment -> segment.points.takeWhile { it.timestamp < limit } }
        .filter { it.isNotEmpty() }
    val points = runs.flatten()
    val last = points.lastOrNull()?.let { point ->
        val date = LocalDate.ofEpochDay(point.timestamp / MarketIndex.DAY_MS)
        if (point.open == null) date else history.readings.last {
            it.day.periodStart(frame) == date
        }.day
    }
    return ArchivePage(
        source = reference.source, points = points,
        start = if (points.isEmpty()) null else series.last().firstSampleMs,
        through = last?.toEpochDay()?.times(MarketIndex.DAY_MS), stale = history.stale,
        release = history.released?.toEpochDay()?.times(MarketIndex.DAY_MS),
        breaks = runs.drop(1).map { it.first().timestamp },
    )
}

/** The line of monthly averages, daily observations and venue candles own disjoint periods.
 * A missing close stays missing. A day with full OHLC may stand alone in a short week. */
private fun priceArchive(
    reference: Reference, history: ReferenceHistory, frame: Timeframe, cut: LocalDate?,
): ArchivePage {
    fun LocalDate.midnight() = toEpochDay() * MarketIndex.DAY_MS
    val monthly = if (frame == Timeframe.MN1) history.monthlyPrefix.takeWhile { cut == null || it.day < cut }
        else emptyList()
    val boundary = monthly.lastOrNull()?.day?.plusMonths(1)
    val daily = history.readings.filter { (cut == null || it.day < cut) && (boundary == null || it.day >= boundary) }
    val points = ArrayList<IndexChartPoint>(daily.size + monthly.size)
    val breaks = mutableListOf<Long>()
    for (m in monthly) points += IndexChartPoint(m.day.midnight(), m.value)
    var first: LocalDate? = monthly.firstOrNull()?.day
    var last: LocalDate? = monthly.lastOrNull()?.day
    var previous: LocalDate? = null
    var start = 0
    while (start < daily.size) {
        val opening = daily[start]
        val date = opening.day.periodStart(frame)
        var end = start + 1
        while (end < daily.size && daily[end].day.periodStart(frame) == date) end++
        val size = end - start
        val close = daily[end - 1]
        val timestamp = date.midnight()
        val sample = daily.subList(start, end)
        val bar = if (frame == Timeframe.D1 || size == 1 && opening.open == null) {
            IndexChartPoint(timestamp, close.value, opening.open, opening.high, opening.low)
        } else {
            IndexChartPoint(timestamp, close.value, opening.open ?: opening.value,
                sample.maxOf { it.high ?: it.value }, sample.minOf { it.low ?: it.value }, size.toString())
        }
        if (previous != null && opening.day > previous.plusDays(if (reference is Reference.Weekly) 7 else 14)) breaks += timestamp
        points += bar
        if (first == null) first = opening.day
        last = close.day
        previous = close.day
        start = end
    }
    return ArchivePage(
        source = reference.source, points = points, start = first?.midnight(), through = last?.midnight(),
        breaks = breaks, stale = history.stale, partial = history.partial,
        monthlySource = null,
        monthlyThrough = monthly.lastOrNull()?.day?.midnight(),
    )
}
