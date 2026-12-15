package com.neatcode.tabgreater.feature.chart

import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IndexChartSeriesTest {
    private val daily = IndexChartSeries(MarketIndex.TOTAL3, Timeframe.D1,
        listOf(IndexChartPoint(0L, 120.0), IndexChartPoint(86_400_000L, 110.0)), 86_400_000L, false)
    private val week = IndexChartPoint(0L, 110.0, open = 120.0, high = 121.0, low = 109.0, samples = "5/7")

    @Test fun noVolumeAndNoFictionalDailyOhlcCrossTheBridge() {
        val weekly = daily.copy(timeframe = Timeframe.W1, points = listOf(week, week.copy(timestamp = 604_800_000L)))
        fun keys(series: IndexChartSeries) = Json.parseToJsonElement(series.encode()).jsonArray.first().jsonObject.keys
        assertEquals(setOf("timestamp", "close"), keys(daily))
        assertEquals(setOf("timestamp", "open", "high", "low", "close", "samples"), keys(weekly))
    }

    @Test fun malformedIntervalsDuplicatesAndInvalidValuesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { daily.copy(timeframe = Timeframe.H1) }
        assertThrows(IllegalArgumentException::class.java) { daily.copy(timeframe = Timeframe.W1) }
        assertThrows(IllegalArgumentException::class.java) { daily.copy(points = daily.points.reversed()) }
        assertThrows(IllegalArgumentException::class.java) { daily.copy(points = List(2) { daily.points.first() }) }
        assertThrows(IllegalArgumentException::class.java) {
            daily.copy(points = daily.points + IndexChartPoint(172_800_000L, Double.NaN))
        }
        assertThrows(IllegalArgumentException::class.java) {
            daily.copy(timeframe = Timeframe.W1, points = listOf(week, week.copy(timestamp = 604_800_000L, low = 115.0)))
        }
    }

    @Test fun displayUnitsNeverReplaceCanonicalDrawingKeys() {
        for (index in MarketIndex.entries) {
            val original = ChartSymbol(index.key.exchange.id, index.key.pair, index.symbol, 0, 0)
            val symbol = daily.copy(index = index).symbol(original)
            assertEquals(index.key, ChartProtocol.marketKeyOf(symbol.exchange, symbol.ticker))
            assertEquals(if (index.dominance) 3 else 2, symbol.pricePrecision)
            assertEquals(index.symbol + if (index.dominance) " (%)" else " (USD bn)", symbol.displayLabel)
        }
    }
}
