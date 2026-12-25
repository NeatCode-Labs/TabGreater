package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.exchange.reference.Reading
import com.neatcode.tabgreater.core.exchange.reference.Reference
import com.neatcode.tabgreater.core.exchange.reference.ReferenceHistory
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.core.model.TradFiGroup
import com.neatcode.tabgreater.feature.chart.CandleType
import com.neatcode.tabgreater.feature.chart.ChartSettings
import com.neatcode.tabgreater.ui.search.TickerSearchUiState
import com.neatcode.tabgreater.ui.search.TradFi
import com.neatcode.tabgreater.ui.search.showBisDollar
import com.neatcode.tabgreater.ui.search.showBroadDollar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ReferenceAnalysisTest {
    private val first = LocalDate.of(2026, 1, 5)
    private fun sample(day: Int, price: Double) = Reading(first.plusDays(day.toLong()), price)

    @Test fun preExchangeWindowsHaveSeparateSourcesAndNeverMixTransitionWeeks() {
        val history = ReferenceHistory(
            listOf(sample(9, 6.0), sample(10, 5.0), sample(15, 7.0), sample(16, 8.0)), false,
            earlier = listOf(sample(0, 1.0), sample(4, 2.0), sample(7, 100.0)), earlierSource = "Federal Reserve")
        val page = archivePage(Reference.Fx("USD", "JPY"), history, Timeframe.W1, null)
        assertEquals(listOf(2.0, 5.0, 8.0), page.points.map { it.close })
        assertEquals("Federal Reserve", page.earlierSource)
        assertEquals(page.points.first().timestamp, page.earlierThrough)
        assertEquals(listOf(page.points[1].timestamp), page.breaks)
        assertEquals(6.0, page.points[1].high!!, 0.0)
    }

    @Test fun dailyWtiRetainsNegativeSpotAndBreaksLongGaps() {
        val history = ReferenceHistory(
            listOf(sample(0, 18.0), sample(1, -36.98), sample(12, 20.0)), false)
        val page = archivePage(Reference.Weekly(Reference.Energy.WTI), history, Timeframe.D1, null)
        assertEquals(-36.98, page.points[1].close, 0.0)
        assertEquals(listOf(page.points.last().timestamp), page.breaks)
    }

    @Test fun mappingsAreExplicitAndSeparateFromTradingAndCryptoIndices() {
        val all = TradFi.keys(TradFiGroup.ALL, null)
        val enabled = all.mapNotNull { TradFi.entry(it)?.reference }
        assertTrue(all.isNotEmpty())
        assertTrue(enabled.all { it is Reference.Fx || it is Reference.Weekly || it is Reference.Yield })
        assertTrue(enabled.none { it.key in all || MarketIndex.from(it.key) != null })
        assertTrue(Reference.BroadDollar !in enabled)
        assertTrue(Reference.BroadDollar.key !in all)
        assertTrue(Reference.BisDollar !in enabled)
        assertTrue(Reference.BisDollar.key !in all)
        fun ref(key: String) = TradFi.entry(MarketKey(key))?.reference
        assertEquals(Reference.Fx("USD", "JPY"), ref("hyperliquid:HIP3_XYZ_JPY/USD"))
        assertEquals(Reference.Fx("USD", "BRL"), ref("binance:PERP_USDBRL/USDT"))
        assertEquals(Reference.Weekly(Reference.Energy.WTI), ref("hyperliquid:HIP3_XYZ_CL/USD"))
        assertEquals(Reference.Weekly(Reference.Energy.BRENT), ref("hyperliquid:HIP3_XYZ_BRENTOIL/USD"))
    }

    @Test fun broadDollarIsAnIndependentIndexAndNeverMatchesExchangePerps() {
        val all = TickerSearchUiState()
        assertFalse(all.showBroadDollar())
        assertTrue(all.copy(tradFi = TradFiGroup.INDICES).showBroadDollar())
        assertTrue(all.copy(instrumentKind = InstrumentKind.INDEX).showBroadDollar())
        for (term in listOf("Broad USD", "federal reserve", "DTWEXBGS", "fed", "dollar index")) {
            assertTrue(all.copy(query = term).showBroadDollar())
            assertFalse(all.copy(query = term, source = ExchangeId.BINANCE).showBroadDollar())
            assertFalse(all.copy(query = term, instrumentKind = InstrumentKind.PERPETUAL).showBroadDollar())
            assertFalse(all.copy(query = term, tradFi = TradFiGroup.FOREX).showBroadDollar())
        }
        for (term in listOf("DXY", "USDX", "DXY/USDT.P", "US Dollar Index", "----")) {
            assertFalse(all.copy(query = term, tradFi = TradFiGroup.INDICES).showBroadDollar())
        }
    }

    @Test fun bisDollarIsAnIndependentEffectiveExchangeRateSeries() {
        val all = TickerSearchUiState()
        assertFalse(all.showBisDollar())
        assertTrue(all.copy(tradFi = TradFiGroup.INDICES).showBisDollar())
        assertTrue(all.copy(instrumentKind = InstrumentKind.INDEX).showBisDollar())
        for (term in listOf("BIS", "BIS USD EER", "WS_EER", "Effective Exchange Rate", "USD", "DXY")) {
            assertTrue("expected BIS EER match for '$term'", all.copy(query = term).showBisDollar())
            assertFalse(all.copy(query = term, source = ExchangeId.BINANCE).showBisDollar())
            assertFalse(all.copy(query = term, instrumentKind = InstrumentKind.PERPETUAL).showBisDollar())
            assertFalse(all.copy(query = term, tradFi = TradFiGroup.FOREX).showBisDollar())
        }
    }

    @Test fun weekendsAreExpectedAndPublicationHiatusSeparatesIndicators() {
        val days = listOf(0, 4, 7, 9, 365, 366, 372, 373).map { sample(it, 1.0 + it) }
        val ranges = referenceRanges(Reference.Yield(30), days)
        val daily = ranges.getValue(Timeframe.D1)
        assertEquals(2, daily.size)
        assertTrue(daily.first().afterGap)
        assertEquals(4, daily.first().points.size)
        assertNull(daily.first().points.first().high)
        assertEquals(CandleType.AREA, daily.first().settings(ChartSettings.DEFAULT).candleType)
        assertEquals(2, ranges.getValue(Timeframe.W1).size)
        assertFalse(ranges.containsKey(Timeframe.MN1))
    }

    @Test fun skippedInitialBarDoesNotChangeTheSelectedRun() {
        val data = listOf(4, 7, 8, 14, 15, 400, 401).map { sample(it, 2.0) }
        val frames = referenceRanges(Reference.Yield(30), data)
        val old = frames.getValue(Timeframe.D1).last()
        val week = frames.getValue(Timeframe.W1).single()
        assertEquals(old.rangeStartMs, week.rangeStartMs)
        assertEquals(data[1].day.toEpochDay() * MarketIndex.DAY_MS, week.firstSampleMs)
    }

    @Test fun dailySamplesBecomeUtcBarsWithoutAddingPricesOrVolume() {
        val days = listOf(sample(0, 5.0), sample(1, 7.0), sample(4, 6.0), sample(7, 9.0),
            sample(9, 4.0), sample(14, 3.0))
        val week = referenceRanges(Reference.BroadDollar, days).getValue(Timeframe.W1).single()
        assertEquals(2, week.points.size)
        val bar = week.points.first()
        assertEquals(first.toEpochDay() * MarketIndex.DAY_MS, bar.timestamp)
        assertEquals(listOf(5.0, 7.0, 5.0, 6.0), listOf(bar.open, bar.high, bar.low, bar.close))
        assertEquals("3", bar.samples)
        assertEquals(days[4].day.toEpochDay() * MarketIndex.DAY_MS, week.lastSampleMs)
        assertThrows(IllegalArgumentException::class.java) { referenceRanges(Reference.BroadDollar, days.reversed()) }
    }

    @Test fun listingWinsTheEntirePeriodAndKeepsTheActualFirstAndLastDates() {
        val days = (0..100).map { sample(it, 10.0 + it) }
        val ref = Reference.Fx("EUR", "USD")
        val data = ReferenceHistory(days, false)
        val before = first.plusDays(66).toEpochDay() * MarketIndex.DAY_MS + 12_345L
        val month = archivePage(ref, data, Timeframe.MN1, before)
        assertEquals(2, month.points.size)
        assertEquals(10.0, month.points.first().open!!, 0.0)
        assertEquals(first.toEpochDay() * MarketIndex.DAY_MS, month.start)
        assertEquals(LocalDate.parse("2026-02-28").toEpochDay() * MarketIndex.DAY_MS, month.through)
        val week = archivePage(ref, data, Timeframe.W1, before)
        assertEquals(first.plusDays(62).toEpochDay() * MarketIndex.DAY_MS, week.through)
        val day = archivePage(ref, data, Timeframe.D1, before)
        assertEquals(66, day.points.size)
        assertTrue(day.points.all { it.open == null && it.timestamp < before })
        assertTrue(archivePage(ref, data, Timeframe.D1, first.toEpochDay() * MarketIndex.DAY_MS).points.isEmpty())
        assertEquals(101, archivePage(ref, data, Timeframe.D1, null).points.size)
        assertFalse(ref.supports(Timeframe.H4))
        assertTrue(Reference.Weekly(Reference.Energy.WTI).supports(Timeframe.D1))
    }

    @Test fun publicationGapsRemainVisibleAndResetStudies() {
        val days = listOf(sample(0, 5.0), sample(1, 6.0), sample(1500, 7.0), sample(1501, 8.0))
        val data = ReferenceHistory(days, true)
        val result = archivePage(Reference.Yield(30), data, Timeframe.D1, null)
        assertEquals(days.map { it.value }, result.points.map { it.close })
        assertTrue(result.stale)
        assertEquals(listOf(result.points[2].timestamp), result.breaks)
    }

    @Test fun energyHasOnlyWeeklyReadingsAndMonthlyCandles() {
        val data = List(8) { sample(it * 7 + 4, 8.0 - it) }
        val frames = referenceRanges(Reference.Weekly(Reference.Energy.WTI), data)
        assertEquals(setOf(Timeframe.W1, Timeframe.MN1), frames.keys)
        val week = frames.getValue(Timeframe.W1).single()
        assertTrue(week.snapshots)
        assertTrue(week.points.all { it.open == null })
        val month = frames.getValue(Timeframe.MN1).single()
        assertEquals(week.firstSampleMs, month.firstSampleMs)
        assertEquals(week.rangeStartMs, month.rangeStartMs)
        assertTrue(month.firstSampleMs > month.points.first().timestamp)
        assertEquals("4w", month.points.first().samples)
        assertEquals(5.0, month.points.first().close, 0.0)
    }
}
