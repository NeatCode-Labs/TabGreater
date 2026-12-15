package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.model.IndexCaps
import com.neatcode.tabgreater.core.model.IndexSample
import com.neatcode.tabgreater.core.model.MarketIndex
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexCandlesTest {
    private fun sample(date: String, total: Double = 1000.0, btc: Double = 400.0, eth: Double = 130.0, hour: Int = 6) =
        IndexSample(LocalDate.parse(date).atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli(),
            IndexCaps(total, btc, eth, 90.0, 850.0))

    @Test fun `TOTAL3 uses synchronous observations before determining the wicks`() {
        val days = listOf(
            sample("2026-10-01", total = 1000.0, btc = 400.0, eth = 120.0),
            sample("2026-10-02", total = 980.0, btc = 460.0, eth = 130.0),
            sample("2026-10-03", total = 1200.0, btc = 390.0, eth = 110.0),
            sample("2026-10-04", total = 1090.0, btc = 380.0, eth = 200.0),
        )
        val candle = indexBars(MarketIndex.TOTAL3, days, IndexInterval.MONTH).single()
        assertEquals(480.0, candle.open, 0.0)
        assertEquals(700.0, candle.high, 0.0)
        assertEquals(390.0, candle.low, 0.0)
        assertEquals(510.0, candle.close, 0.0)
        assertEquals(LocalDate.parse("2026-10-01"), candle.start)
        assertEquals(4, candle.observed)
        assertTrue(candle.partial)
        assertEquals(days.last().fetchedAtMs, candle.lastAt)
    }

    @Test fun `a UTC week spans new year and resets at Monday even one hour after Sunday`() {
        val days = (0L..6L).map { day ->
            sample(LocalDate.parse("2025-12-29").plusDays(day).toString(), btc = 400.0 + day, hour = 23)
        } + sample("2026-01-05", btc = 375.0, hour = 0)
        val bars = indexBars(MarketIndex.BTC_D, days, IndexInterval.WEEK)
        assertEquals(2, bars.size)
        assertEquals(LocalDate.parse("2025-12-29"), bars[0].start)
        assertEquals(LocalDate.parse("2026-01-05"), bars[1].start)
        assertEquals(7, bars[0].observed)
        assertFalse(bars[0].partial)
        assertEquals(1, bars[1].observed)
        assertTrue(bars[1].partial)
        assertEquals(37.5, bars[1].open, 0.0)
        assertEquals(37.5, bars[1].close, 0.0)
        assertEquals(40.0, bars.first().open, 0.0)
        assertEquals(40.6, bars.first().close, 1e-8)
    }

    @Test fun `leap February is a calendar month and the next observation starts a new candle`() {
        val days = (1..29).map { sample("2024-02-" + it.toString().padStart(2, '0'), hour = 23) } +
            sample("2024-03-01", total = 950.0, hour = 0)
        val bars = indexBars(MarketIndex.TOTAL, days, IndexInterval.MONTH)
        assertEquals(listOf(29, 31), bars.map { it.expected })
        assertFalse(bars.first().partial)
        assertTrue(bars.last().partial)
        assertEquals(950.0, bars.last().open, 0.0)
        assertEquals(days.last().fetchedAtMs, bars.last().lastAt)
    }

    @Test fun `missing whole months break the series and missing days count only once`() {
        val days = listOf(sample("2026-01-02"), sample("2026-01-31"), sample("2026-03-01"), sample("2026-03-31"))
        val bars = indexBars(MarketIndex.OTHERS_D, days, IndexInterval.MONTH)
        assertEquals(2, bars.size)
        assertEquals(listOf(2, 2), bars.map { it.observed })
        assertTrue(bars.all { it.partial })
        assertEquals(listOf(1, 3), bars.map { it.start.monthValue })
        assertTrue(analysisRanges(MarketIndex.OTHERS_D, days).isEmpty())
    }

    @Test fun `every index preserves the actual extrema and the last reading across UTC periods`() {
        val days = (0L..89L).map { i ->
            sample(LocalDate.parse("2026-09-14").plusDays(i).toString(), btc = 375.0 + i % 23, total = 997.0 + i % 15)
        }
        for (index in MarketIndex.entries) {
            val values = days.map { index.value(it.caps) }
            for (period in IndexInterval.entries) {
                val bars = indexBars(index, days, period)
                assertEquals(values.size, bars.sumOf { it.observed })
                assertEquals(values.min(), bars.minOf { it.low }, 0.0)
                assertEquals(values.max(), bars.maxOf { it.high }, 0.0)
                assertEquals(values.last(), bars.last().close, 0.0)
                assertEquals(values.first(), bars.first().open, 0.0)
                assertEquals(days.last().fetchedAtMs, bars.last().lastAt)
            }
        }
    }
}
