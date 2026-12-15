package com.neatcode.tabgreater.feature.chart

import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The local index feed never goes through the exchange OHLCV or subscription paths. */
data class IndexChartSeries(
    val index: MarketIndex,
    val timeframe: Timeframe,
    val points: List<IndexChartPoint>,
    val lastSampleMs: Long,
    val afterGap: Boolean,
) {
    val daily get() = timeframe == Timeframe.D1

    init {
        require(timeframe in setOf(Timeframe.D1, Timeframe.W1, Timeframe.MN1))
        require(points.size >= 2 && points.zipWithNext().all { (a, b) -> a.timestamp < b.timestamp })
        require(points.all { point ->
            point.close.isFinite() && point.close > 0 && if (daily) {
                point.open == null && point.high == null && point.low == null && point.samples == null
            } else {
                point.open != null && point.high != null && point.low != null && point.samples != null &&
                    point.high.isFinite() && point.low > 0 && point.open in point.low..point.high &&
                    point.close in point.low..point.high
            }
        })
    }

    /** Fixed units across periods: saved drawing coordinates must never change with magnitude. */
    internal fun symbol(base: ChartSymbol): ChartSymbol = base.copy(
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
