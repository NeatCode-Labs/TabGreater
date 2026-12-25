package com.neatcode.tabgreater.feature.chart

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexPreferencesTest {
    private val preferences = object : DataStore<Preferences> {
        private val mutex = Mutex()
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            mutex.withLock {
                yield()
                transform(data.value).also { data.value = it }
            }
    }
    private val trades = ChartSettingsStore(preferences, indices = false)
    private val indices = ChartSettingsStore(preferences, indices = true)

    @Test fun referencesHaveIndependentTimeframesAndIndicators() = runTest {
        val reference = ChartSettingsStore(preferences, indices = true, reference = true)
        assertEquals(Timeframe.MN1, reference.settings.first().timeframe)
        reference.setTimeframe(Timeframe.W1)
        reference.setLogScale(true)
        reference.toggleIndicator(requireNotNull(IndicatorCatalogue.find("VOL")))
        assertTrue(reference.settings.first().indicators.isEmpty())
        assertEquals(ChartSettings.DEFAULT, trades.settings.first())
        assertFalse(indices.settings.first().logScale)
        assertEquals(Timeframe.D1, indices.settings.first().timeframe)
    }

    @Test fun indexSetupSurvivesReopeningWithoutChangingPairs() = runTest {
        assertEquals(ChartSettings.DEFAULT, trades.settings.first())
        assertEquals(Timeframe.D1, indices.settings.first().timeframe)
        assertTrue(indices.settings.first().indicators.isEmpty())
        trades.setTimeframe(Timeframe.M15)
        trades.setCandleType(CandleType.CANDLE_STROKE)
        trades.toggleIndicator(requireNotNull(IndicatorCatalogue.find("OBV")))
        val original = trades.settings.first()
        indices.setTimeframe(Timeframe.W1)
        indices.setCandleType(CandleType.OHLC)
        indices.setLogScale(true)
        IndicatorCatalogue.entries.forEach { indices.toggleIndicator(it) }
        val reopened = ChartSettingsStore(preferences, indices = true).settings.first()
        assertEquals(Timeframe.W1, reopened.timeframe)
        assertEquals(CandleType.OHLC, reopened.candleType)
        assertTrue(reopened.logScale)
        assertEquals(IndicatorCatalogue.entries.filterNot { it.requiresTrades }, reopened.indicators)
        assertEquals(original, trades.settings.first())
        assertEquals(listOf("VOL", "OBV"), original.indicators.map { it.name })
    }

    @Test fun drawingOptionsAreSharedAndFastTogglesAreAtomic() = runTest {
        indices.setPrecisionDrawing(false)
        trades.toggleFavorite("segment")
        indices.setLastTool("arrow")
        assertFalse(trades.settings.first().precisionDrawing)
        assertEquals("arrow", trades.settings.first().lastTool)
        assertEquals(setOf("segment"), indices.settings.first().favoriteTools)
        val secondScreen = ChartSettingsStore(preferences, indices = true)
        val picks = listOf("MA", "RSI", "BOLL", "MACD", "RSI", "SAR", "CCI")
        picks.mapIndexed { i, name ->
            launch {
                val screen = if (i % 2 == 0) indices else secondScreen
                screen.toggleIndicator(requireNotNull(IndicatorCatalogue.find(name)))
            }
        }.forEach { it.join() }
        assertEquals(listOf("MA", "BOLL", "SAR", "MACD", "CCI"), indices.settings.first().indicators.map { it.name })
    }
}
