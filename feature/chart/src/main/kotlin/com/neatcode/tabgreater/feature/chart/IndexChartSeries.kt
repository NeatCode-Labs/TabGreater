package com.neatcode.tabgreater.feature.chart

import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The local index feed never goes through the exchange OHLCV or subscription paths. */
data class IndexChartSeries(
    val index: MarketIndex?,
    val timeframe: Timeframe,
    val points: List<IndexChartPoint>,
    val lastSampleMs: Long,
    val afterGap: Boolean,
    val referenceKey: MarketKey? = null,
    val weeklyInput: Boolean = false,
    // Bucket dates may precede the first contributing observation. A single-sample
    // bucket may also be skipped, so identify a continuous run independently.
    val firstSampleMs: Long = points.first().timestamp,
    val rangeStartMs: Long = firstSampleMs,
    val monthlyInput: Boolean = false,
) {
    val key get() = index?.key ?: requireNotNull(referenceKey)
    val snapshots get() = monthlyInput || timeframe == if (weeklyInput) Timeframe.W1 else Timeframe.D1

    init {
        require((index == null) == (referenceKey != null))
        require(referenceKey == null || referenceKey.exchange == ExchangeId.INDICES && referenceKey.base.startsWith("REF_"))
        require(!weeklyInput || referenceKey != null && timeframe != Timeframe.D1)
        require(!monthlyInput || referenceKey != null && !weeklyInput && timeframe == Timeframe.MN1)
        require(timeframe in setOf(Timeframe.D1, Timeframe.W1, Timeframe.MN1))
        require(points.size >= 2 && points.zipWithNext().all { (a, b) -> a.timestamp < b.timestamp })
        require(points.all { point ->
            point.close.isFinite() && point.close > 0 && if (snapshots) {
                point.open == null && point.high == null && point.low == null && point.samples == null
            } else {
                point.open != null && point.high != null && point.low != null && point.samples != null &&
                    point.high.isFinite() && point.low > 0 && point.open in point.low..point.high &&
                    point.close in point.low..point.high
            }
        })
    }

    /** Fixed units across periods: saved drawing coordinates must never change with magnitude. */
    internal fun symbol(base: ChartSymbol): ChartSymbol = if (index == null) base else base.copy(
        displayLabel = index.symbol + if (index.dominance) " (%)" else " (USD bn)",
        pricePrecision = if (index.dominance) 3 else 2,
    )

    // The default codec omits absent fields. A daily observation has only a date and a value.
    internal fun encode(): String = Json.encodeToString(points)
}

@Serializable
data class IndexChartPoint(
    val timestamp: Long,
    val close: Double,
    val open: Double? = null,
    val high: Double? = null,
    val low: Double? = null,
    val samples: String? = null,
)
