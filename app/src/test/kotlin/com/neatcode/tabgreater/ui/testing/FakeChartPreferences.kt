package com.neatcode.tabgreater.ui.testing

import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.feature.chart.CandleType
import com.neatcode.tabgreater.feature.chart.ChartPreferences
import com.neatcode.tabgreater.feature.chart.ChartSettings
import com.neatcode.tabgreater.feature.chart.IndicatorCatalogue
import com.neatcode.tabgreater.feature.chart.IndicatorSpec
import com.neatcode.tabgreater.feature.chart.MagnetMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory [ChartPreferences] so the chart view model can be exercised without DataStore. */
class FakeChartPreferences(initial: ChartSettings = ChartSettings.DEFAULT) : ChartPreferences {

    private val state = MutableStateFlow(initial)

    override val settings: Flow<ChartSettings> = state

    override suspend fun setPrecisionDrawing(enabled: Boolean) {
        state.value = state.value.copy(precisionDrawing = enabled)
    }

    override suspend fun toggleFavorite(name: String) {
        val tools = state.value.favoriteTools
        state.value = state.value.copy(favoriteTools = if (name in tools) tools - name else tools + name)
    }

    override suspend fun setLastTool(name: String) {
        state.value = state.value.copy(lastTool = name)
    }

    /** Current value, for assertions. */
    val value: ChartSettings get() = state.value

    override suspend fun setTimeframe(timeframe: Timeframe) {
        state.value = state.value.copy(timeframe = timeframe)
    }

    override suspend fun setCandleType(type: CandleType) {
        state.value = state.value.copy(candleType = type)
    }

    override suspend fun setLogScale(enabled: Boolean) {
        state.value = state.value.copy(logScale = enabled)
    }

    override suspend fun toggleIndicator(spec: IndicatorSpec) {
        val saved = state.value.indicators
        val next = if (spec in saved) saved - spec else saved + spec
        state.value = state.value.copy(indicators = IndicatorCatalogue.sanitize(next))
    }

    override suspend fun setMagnetMode(mode: MagnetMode) {
        state.value = state.value.copy(magnetMode = mode)
    }

    override suspend fun setDrawingsVisible(visible: Boolean) {
        state.value = state.value.copy(drawingsVisible = visible)
    }
}
