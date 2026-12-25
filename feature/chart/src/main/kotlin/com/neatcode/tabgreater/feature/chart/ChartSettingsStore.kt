package com.neatcode.tabgreater.feature.chart

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.chartSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "chart_settings")

/**
 * The chart's user preferences, as the screen sees them. [ChartSettingsStore] is the DataStore
 * implementation; view models depend on this interface so they can be unit-tested in-memory.
 */
interface ChartPreferences {
    /** The current settings, re-emitted on every change. */
    val settings: Flow<ChartSettings>

    suspend fun setTimeframe(timeframe: Timeframe)
    suspend fun setCandleType(type: CandleType)
    suspend fun setLogScale(enabled: Boolean)

    /** Toggle in a single transaction so rapid taps cannot overwrite previous selections. */
    suspend fun toggleIndicator(spec: IndicatorSpec)

    suspend fun setMagnetMode(mode: MagnetMode)
    suspend fun setDrawingsVisible(visible: Boolean)
    suspend fun setPrecisionDrawing(enabled: Boolean)
    suspend fun toggleFavorite(name: String)
    suspend fun setLastTool(name: String)
}

/**
 * The chart's own Preferences DataStore file (`chart_settings`), separate from the app settings so
 * the chart can be opened straight from a widget deep link without touching the watchlist store.
 *
 * Every setter persists immediately; the screen applies the change through the `tg.*` API in the
 * same frame, so the WebView never waits for the write.
 */
class ChartSettingsStore internal constructor(
    private val store: DataStore<Preferences>,
    private val indices: Boolean,
    private val reference: Boolean = false,
) : ChartPreferences {
    constructor(context: Context, indices: Boolean = false, reference: Boolean = false) :
        this(context.chartSettingsDataStore, indices || reference, reference)

    // Share drawing preferences, but never let a sampled series change a trading pair's setup.
    private val prefix = if (reference) "reference_" else if (indices) "indices_" else ""
    private val timeframeKey = stringPreferencesKey(prefix + "timeframe")
    private val candleKey = stringPreferencesKey(prefix + "candle_type")
    private val scaleKey = booleanPreferencesKey(prefix + "log_scale")
    private val indicatorsKey = stringPreferencesKey(prefix + "indicators")

    private fun indicators(prefs: Preferences) =
        ChartSettingsCodec.decodeIndicators(prefs[indicatorsKey]).filterNot { indices && it.requiresTrades }

    /** A corrupt/unreadable preferences file degrades to defaults instead of failing every open. */
    private val data: Flow<Preferences> = store.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    override val settings: Flow<ChartSettings> = data.map { prefs ->
        ChartSettings(
            timeframe = prefs[timeframeKey]?.let { id -> Timeframe.entries.firstOrNull { it.id == id } }
                ?: if (reference) Timeframe.MN1 else if (indices) Timeframe.D1 else ChartSettings.DEFAULT.timeframe,
            candleType = CandleType.fromNameOrDefault(prefs[candleKey]),
            logScale = prefs[scaleKey] ?: ChartSettings.DEFAULT.logScale,
            indicators = indicators(prefs),
            magnetMode = MagnetMode.fromNameOrDefault(prefs[Keys.MAGNET_MODE]),
            drawingsVisible = prefs[Keys.DRAWINGS_VISIBLE] ?: ChartSettings.DEFAULT.drawingsVisible,
            precisionDrawing = prefs[Keys.PRECISION] ?: true,
            favoriteTools = prefs[Keys.FAVORITES].orEmpty().filterTo(mutableSetOf()) { DrawingCatalogue.find(it)?.offered == true },
            lastTool = prefs[Keys.LAST_TOOL]?.takeIf { DrawingCatalogue.find(it)?.offered == true } ?: "segment",
        )
    }.distinctUntilChanged()

    override suspend fun setTimeframe(timeframe: Timeframe) {
        store.edit { it[timeframeKey] = timeframe.id }
    }

    override suspend fun setCandleType(type: CandleType) {
        store.edit { it[candleKey] = type.name }
    }

    override suspend fun setLogScale(enabled: Boolean) {
        store.edit { it[scaleKey] = enabled }
    }

    override suspend fun toggleIndicator(spec: IndicatorSpec) {
        if (indices && spec.requiresTrades) return
        store.edit { prefs ->
            val saved = indicators(prefs)
            val next = if (spec in saved) saved - spec else saved + spec
            prefs[indicatorsKey] = ChartSettingsCodec.encodeIndicators(IndicatorCatalogue.sanitize(next))
        }
    }

    override suspend fun setMagnetMode(mode: MagnetMode) {
        store.edit { it[Keys.MAGNET_MODE] = mode.name }
    }

    override suspend fun setDrawingsVisible(visible: Boolean) {
        store.edit { it[Keys.DRAWINGS_VISIBLE] = visible }
    }

    override suspend fun setPrecisionDrawing(enabled: Boolean) {
        store.edit { it[Keys.PRECISION] = enabled }
    }

    override suspend fun toggleFavorite(name: String) {
        if (DrawingCatalogue.find(name)?.offered != true) return
        store.edit {
            val saved = it[Keys.FAVORITES].orEmpty()
            it[Keys.FAVORITES] = if (name in saved) saved - name else saved + name
        }
    }

    override suspend fun setLastTool(name: String) {
        if (DrawingCatalogue.find(name)?.offered == true) store.edit { it[Keys.LAST_TOOL] = name }
    }

    private object Keys {
        val PRECISION = booleanPreferencesKey("precision_drawing")
        val FAVORITES = stringSetPreferencesKey("favorite_tools")
        val LAST_TOOL = stringPreferencesKey("last_drawing_tool")
        val MAGNET_MODE = stringPreferencesKey("magnet_mode")
        val DRAWINGS_VISIBLE = booleanPreferencesKey("drawings_visible")
    }
}
