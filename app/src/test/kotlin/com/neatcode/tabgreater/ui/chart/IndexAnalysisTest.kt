package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.model.IndexCaps
import com.neatcode.tabgreater.core.model.IndexSample
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.feature.chart.CandleType
import com.neatcode.tabgreater.feature.chart.ChartSettings
import com.neatcode.tabgreater.feature.chart.IndicatorCatalogue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class IndexAnalysisTest {
    private val firstMonday = LocalDate.of(2026, 4, 20).toEpochDay()
    private fun sample(day: Int) = IndexSample(
        (firstMonday + day) * MarketIndex.DAY_MS + (day % 23) * 3_600_000L,
        IndexCaps(1.7e12 + day % 8 * 2e9, 8e11 + day % 4 * 3e9, 2.4e11 + day % 7 * 1e9, 1.8e11, 1.5e12),
    )
    private val samples = List(237, ::sample)
    private val saved = ChartSettings(timeframe = Timeframe.H1, candleType = CandleType.OHLC,
        indicators = IndicatorCatalogue.entries, logScale = true, lastTool = "arrow")

    @Test fun currentWeekWithOneReadingKeepsTheTilePriceAndThePreviousWeeklyCloseSeparate() {
        val history = samples.take(15)
        val weekly = analysisSeries(MarketIndex.TOTAL3, history).getValue(Timeframe.W1)
        assertEquals(2, weekly.points.size)
        assertEquals(history[13].fetchedAtMs, weekly.lastSampleMs)
        assertEquals(history[14], headerSample(history, weekly, olderRange = false))
        val next = analysisSeries(MarketIndex.TOTAL3, samples.take(16)).getValue(Timeframe.W1)
        assertEquals("2/7", next.points.last().samples)
        assertEquals(samples[15].fetchedAtMs, next.lastSampleMs)
    }

    @Test fun anArchivedRangeCannotBorrowTheLatestValueOrComposition() {
        val history = samples.take(6) + samples.drop(10)
        val ranges = analysisRanges(MarketIndex.BTC_D, history).getValue(Timeframe.D1)
        assertEquals(2, ranges.size)
        assertEquals(history[5], headerSample(history, ranges.last(), olderRange = true))
        assertEquals(history.last(), headerSample(history, ranges.first(), olderRange = false))
        assertNull(headerSample(emptyList(), ranges.last(), olderRange = true))
    }

    @Test fun isolatedDaysCannotBeInventedToOpenTheChart() {
        for (history in listOf(emptyList(), samples.take(1), listOf(sample(0), sample(32), sample(65)))) {
            assertTrue(analysisRanges(MarketIndex.ETH_D, history).isEmpty())
            assertEquals(history.lastOrNull(), headerSample(history, null, olderRange = false))
        }
    }

    @Test fun allEightKeepCalendarAnchorsUnitsAndSampledRangesAcrossIntervals() {
        for (index in MarketIndex.entries) {
            val series = analysisSeries(index, samples)
            assertEquals(listOf(Timeframe.D1, Timeframe.W1, Timeframe.MN1), series.keys.toList())
            val scale = if (index.dominance) 1.0 else 1e9
            val daily = series.getValue(Timeframe.D1)
            assertEquals(samples.size, daily.points.size)
            daily.points.zip(samples).forEach { (point, sample) ->
                assertEquals(sample.utcDay * MarketIndex.DAY_MS, point.timestamp)
                assertEquals(index.value(sample.caps) / scale, point.close, 0.0)
                assertNull(point.open)
                assertNull(point.high)
                assertNull(point.low)
                assertNull(point.samples)
            }
            val week = series.getValue(Timeframe.W1).points.first()
            val values = daily.points.take(7).map { it.close }
            assertEquals(daily.points.first().timestamp, week.timestamp)
            assertEquals("7/7", week.samples)
            assertEquals(values.first(), week.open)
            assertEquals(values.last(), week.close, 0.0)
            assertEquals(values.min(), week.low)
            assertEquals(values.max(), week.high)
            val month = series.getValue(Timeframe.MN1).points.first()
            assertEquals(LocalDate.of(2026, 4, 1).toEpochDay() * MarketIndex.DAY_MS, month.timestamp)
            assertEquals("11/30", month.samples)
            assertEquals(daily.points[10].close, month.close, 0.0)
            assertTrue(series.values.all { it.lastSampleMs == samples.last().fetchedAtMs })
        }
    }

    @Test fun onlyCompatibleIndicatorsRunAndChoicesSurviveMovingBetweenIntervals() {
        val series = analysisSeries(MarketIndex.BTC_D, samples)
        val day = series.getValue(Timeframe.D1).settings(saved)
        val week = series.getValue(Timeframe.W1).settings(saved)
        val month = series.getValue(Timeframe.MN1).settings(saved)
        assertEquals(listOf("MA", "EMA", "BOLL", "MACD", "RSI"), day.indicators.map { it.name })
        assertEquals(listOf("MA", "EMA", "BOLL", "SAR", "MACD", "RSI", "KDJ", "CCI", "DMI"),
            week.indicators.map { it.name })
        assertEquals(listOf("MA", "EMA", "SAR", "RSI", "KDJ"), month.indicators.map { it.name })
        assertEquals(listOf(5, 10, 30, 60), day.indicators.first().calcParams)
        assertEquals(listOf(5, 10, 30), week.indicators.first().calcParams)
        assertEquals(listOf(5), month.indicators.first().calcParams)
        assertEquals(listOf(6), month.indicators.single { it.name == "RSI" }.calcParams)
        assertEquals(CandleType.AREA, day.candleType)
        assertEquals(CandleType.OHLC, week.candleType)
        assertTrue(listOf(day, week, month).all { it.logScale && it.lastTool == "arrow" })
        assertEquals(IndicatorCatalogue.entries, saved.indicators)
        assertEquals(Timeframe.H1, saved.timeframe)
    }

    @Test fun excludedDaysNeverTurnIntoBarsOrCountTowardAnIndicator() {
        val gapped = listOf(0, 1, 2, 4, 5, 6, 8).map(::sample)
        val series = analysisSeries(MarketIndex.TOTAL3, gapped)
        val day = series.getValue(Timeframe.D1)
        assertTrue(day.afterGap)
        assertEquals(3, day.points.size)
        assertEquals(sample(6).fetchedAtMs, day.lastSampleMs)
        assertTrue(day.settings(saved).indicators.isEmpty())
        assertFalse(Timeframe.W1 in series)
        assertTrue(analysisSeries(MarketIndex.BTC_D, listOf(sample(1), sample(3))).isEmpty())
        assertTrue(analysisSeries(MarketIndex.BTC_D, listOf(sample(1))).isEmpty())
        val weekly = analysisSeries(MarketIndex.TOTAL, listOf(0, 1, 4, 7, 8, 14).map(::sample)).getValue(Timeframe.W1)
        assertEquals(listOf("3/7", "2/7"), weekly.points.map { it.samples })
        assertEquals(sample(8).fetchedAtMs, weekly.lastSampleMs)
    }

    @Test fun anOlderRangeSurvivesAHoleWithoutChangingTheNewerIndicators() {
        val gapped = ((0..3_652) + (3_654..3_659) + 3_661).map(::sample)
        for (index in MarketIndex.entries) {
            val periods = analysisRanges(index, gapped)
            val runs = periods.getValue(Timeframe.D1)
            assertEquals(listOf(6, 3_653), runs.map { it.points.size })
            assertTrue(runs[0].afterGap)
            assertFalse(runs[1].afterGap)
            assertEquals(sample(3_659).fetchedAtMs, runs[0].lastSampleMs)
            assertEquals(sample(3_652).fetchedAtMs, runs[1].lastSampleMs)
            assertEquals(listOf(5), runs.first().settings(saved).indicators.first().calcParams)
            assertEquals(listOf(5, 10, 30, 60), runs.last().settings(saved).indicators.first().calcParams)
            assertEquals(1, periods.getValue(Timeframe.W1).size)
            assertEquals(1, periods.getValue(Timeframe.MN1).size)
        }
    }

    @Test fun eachIndicatorUnlocksOnItsFirstComputableResult() {
        val daily = analysisSeries(MarketIndex.TOTAL, samples).getValue(Timeframe.D1)
        val weekly = analysisSeries(MarketIndex.TOTAL, samples).getValue(Timeframe.W1)
        IndicatorCatalogue.entries.forEach { spec ->
            if (spec.requiresTrades) {
                assertEquals(IndexRestriction.VOLUME, daily.restriction(spec))
                assertEquals(IndexRestriction.VOLUME, weekly.restriction(spec))
            } else {
                if (spec.name in setOf("SAR", "KDJ", "CCI", "DMI")) {
                    assertEquals(IndexRestriction.RANGE, daily.restriction(spec))
                } else assertNull(daily.restriction(spec))
                val min = spec.firstResultAt
                assertNull(weekly.copy(points = weekly.points.take(min.coerceAtLeast(2))).restriction(spec))
                if (min > 2) {
                    assertEquals(IndexRestriction.HISTORY,
                        weekly.copy(points = weekly.points.take(min - 1)).restriction(spec))
                }
            }
        }
    }
}
