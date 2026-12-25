package com.neatcode.tabgreater.ui.chart

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.neatcode.tabgreater.core.data.repo.HistoryState
import com.neatcode.tabgreater.core.data.repo.MarketRepository
import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.data.repo.SparklineRepository
import com.neatcode.tabgreater.core.data.repo.WatchlistRepository
import com.neatcode.tabgreater.core.data.flow.throttleLatest
import com.neatcode.tabgreater.core.data.settings.AppSettings
import com.neatcode.tabgreater.core.data.settings.WatchlistRefreshRates
import com.neatcode.tabgreater.core.live.MarketDataRepository
import com.neatcode.tabgreater.core.exchange.DerivativesData
import com.neatcode.tabgreater.core.model.Limits
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.ui.displayLabel
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.core.model.WatchlistItem
import com.neatcode.tabgreater.feature.chart.CandleType
import com.neatcode.tabgreater.feature.chart.ChartSettings
import com.neatcode.tabgreater.feature.chart.ChartPreferences
import com.neatcode.tabgreater.feature.chart.DrawingAction
import com.neatcode.tabgreater.feature.chart.DrawingCommand
import com.neatcode.tabgreater.feature.chart.DrawingState
import com.neatcode.tabgreater.feature.chart.IndicatorCatalogue
import com.neatcode.tabgreater.feature.chart.MagnetMode
import com.neatcode.tabgreater.ui.watchlist.withLast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Drives the chart screen for exactly one market.
 *
 * The header is fed by [MarketDataRepository.observeTickers] — which also keeps the exchange
 * socket alive while the chart is open, so the price pill and the header move together — and the
 * chart's own preferences (timeframe, candle type, log scale, indicators) come from
 * [ChartPreferences], with separate chart setups for indices and traded markets.
 *
 * The 24 h change follows the same three-step rule as a tile: the exchange's own percentage,
 * else one derived from its 24 h open, else the 24 h sparkline window — or, for TradFi-session
 * markets displaying an indicative index price with a verified 24 h Index sparkline, the Index
 * window itself so price, change, high and low stay on one basis.
 *
 * Drawing tools: the drawings themselves live in the chart page and are persisted by the bridge;
 * this model only carries the options (magnet, visibility — part of [ChartPreferences]), the
 * page's [drawingState] and the one-shot [drawingCommand]s the screen hands to the canvas.
 *
 * @param drawingState the chart bridge's `drawingState` (process-wide, one cached WebView).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChartViewModel(
    private val key: MarketKey,
    private val marketRepository: MarketRepository,
    private val watchlistRepository: WatchlistRepository,
    private val marketDataRepository: MarketDataRepository,
    private val sparklineRepository: SparklineRepository,
    private val chartSettings: ChartPreferences,
    private val appSettings: AppSettings,
    val drawingState: StateFlow<DrawingState>,
    private val derivatives: DerivativesData? = null,
) : ViewModel() {

    // The standalone macro reference series have no exchange ticker or catalogue.
    internal val referenceSettings get() = chartSettings.settings

    internal fun futuresMetrics(market: Market) = observeFuturesMetrics(derivatives, market)
    internal fun openInterestHistory(market: Market, timeframe: Timeframe, oldest: Flow<Long?>, before: Long?) =
        observeInterestHistory(derivatives, market, timeframe, oldest, before)

    private val drawingCommandFlow = MutableStateFlow<DrawingCommand?>(null)
    private var drawingSeq = 0

    /** The newest drawing instruction the canvas has not carried out yet; see [issue]. */
    val drawingCommand: StateFlow<DrawingCommand?> = drawingCommandFlow.asStateFlow()

    /**
     * The instrument, looked up once. A market the app has never seen (a widget deep link into a
     * pair that was never searched) triggers one instrument-list refresh before giving up;
     * [MarketLookup.resolved] is what tells "still loading" from "this exchange has no such pair".
     */
    private val marketFlow: Flow<MarketLookup> = flow {
        emit(MarketLookup.PENDING)
        val cached = marketRepository.getMarket(key)
        if (cached != null) {
            emit(MarketLookup(cached, resolved = true))
        } else {
            marketRepository.refreshMarkets(key.exchange)
            emit(MarketLookup(marketRepository.getMarket(key), resolved = true))
        }
    }.catch { e ->
        Log.w(TAG, "market lookup failed for $key", e)
        emit(MarketLookup(null, resolved = true))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), MarketLookup.PENDING)

    /** The watchlist's redraw cadence, which the header dashboard shares (Settings → DISPLAY). */
    private val refreshMs: StateFlow<Long> = appSettings.watchlistRefreshMs
        .catch { e -> Log.w(TAG, "refresh rate unavailable", e); emit(WatchlistRefreshRates.DEFAULT) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, WatchlistRefreshRates.DEFAULT)

    // Throttled like the watchlist tiles: the header numbers are read, not watched. The chart's
    // own live candles come from the WebView bridge and are deliberately left untouched.
    private val tickerFlow: Flow<Ticker?> = marketDataRepository.observeTickers(setOf(key))
        .throttleLatest { refreshMs.value }
        .map { it[key] }
        .onStart { emit(null) }
        .catch { e ->
            Log.w(TAG, "ticker stream failed for $key", e)
            emit(null)
        }

    /**
     * The 24 h candle window behind the header's change when the ticker has none. Shares the
     * watchlist's cache (fresh for any market on a list; one REST seed otherwise) and the same
     * throttle as [tickerFlow], so the two never redraw the header at different cadences.
     */
    private val sparkFlow: Flow<Sparkline> = sparklineRepository.observeSparkline(key, SparkPeriod.HOURS_24)
        .throttleLatest { refreshMs.value }
        .onStart { emit(Sparkline.EMPTY) }
        .catch { e ->
            Log.w(TAG, "sparkline stream failed for $key", e)
            emit(Sparkline.EMPTY)
        }

    /** Market, ticker and window together — `combine` takes at most five flows, so the header gets its own. */
    private val headerFlow: Flow<Triple<MarketLookup, Ticker?, Sparkline>> =
        combine(marketFlow, tickerFlow, sparkFlow) { lookup, ticker, spark -> Triple(lookup, ticker, spark) }

    /** Items of the watchlist the tab row currently shows — the list the ★ adds to / removes from. */
    private val currentListFlow: Flow<List<WatchlistItem>?> =
        combine(watchlistRepository.observeWatchlists(), appSettings.selectedWatchlistId) { lists, selected ->
            (lists.firstOrNull { it.id == selected } ?: lists.firstOrNull())?.id
        }
            .distinctUntilChanged()
            .flatMapLatest { id ->
                // A first chart link can precede Main. Only a star tap needs to create it.
                if (id == null) flowOf<List<WatchlistItem>?>(emptyList()) else watchlistRepository.observeItems(id)
            }
            .catch { e ->
                Log.w(TAG, "watchlist membership unavailable", e)
                emit(null)
            }

    private val eventChannel = Channel<ChartEvent>(Channel.BUFFERED)

    /** One-shot messages for the screen's snackbar; nothing here changes [state]. */
    val events: Flow<ChartEvent> = eventChannel.receiveAsFlow()

    val state: StateFlow<ChartUiState> = combine(
        headerFlow,
        currentListFlow,
        chartSettings.settings,
        appSettings.shrinkZeros,
    ) { (lookup, ticker, spark), list, settings, shrinkZeros ->
        val state = buildState(lookup, ticker, spark, list, settings, shrinkZeros)
        if (ticker?.tradingPaused != true) state else state.copy(
            hasTrend = false,
            changeText = PriceFormat.NO_VALUE,
            askText = PriceFormat.NO_VALUE,
            bidText = PriceFormat.NO_VALUE,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        ChartUiState(key = key),
    )

    // ------------------------------------------------------------------ actions

    fun setTimeframe(timeframe: Timeframe) {
        viewModelScope.launch { chartSettings.setTimeframe(timeframe) }
    }

    fun setCandleType(type: CandleType) {
        viewModelScope.launch { chartSettings.setCandleType(type) }
    }

    fun setLogScale(enabled: Boolean) {
        viewModelScope.launch { chartSettings.setLogScale(enabled) }
    }

    /** Adds the indicator when it is off, removes it when it is on; the pane comes from the catalogue. */
    fun toggleIndicator(name: String) {
        val spec = IndicatorCatalogue.find(name) ?: return
        viewModelScope.launch { chartSettings.toggleIndicator(spec) }
    }

    fun setMagnetMode(mode: MagnetMode) {
        viewModelScope.launch { chartSettings.setMagnetMode(mode) }
    }

    fun setDrawingsVisible(visible: Boolean) {
        viewModelScope.launch { chartSettings.setDrawingsVisible(visible) }
    }

    fun setPrecisionDrawing(enabled: Boolean) {
        viewModelScope.launch { chartSettings.setPrecisionDrawing(enabled) }
    }

    fun toggleFavorite(name: String) {
        viewModelScope.launch { chartSettings.toggleFavorite(name) }
    }

    /**
     * Hands [action] to the canvas as a new [DrawingCommand]. The sequence number only grows, so
     * the same action twice in a row is still two commands. Main thread only (UI callbacks).
     *
     * Picking a tool while drawings are hidden shows them again: the page does that on its own
     * (nobody draws blind), and the "Show drawings" setting follows here, so it stays the single
     * source of truth. Otherwise the next canvas boot would re-apply "hidden" and the drawing just
     * made would seem lost, and the sheet's check mark and the toolbar badge would be wrong.
     */
    fun issue(action: DrawingAction) {
        drawingCommandFlow.value = DrawingCommand(++drawingSeq, action)
        if (action is DrawingAction.StartTool) {
            viewModelScope.launch {
                if (!chartSettings.settings.first().drawingsVisible) chartSettings.setDrawingsVisible(true)
                chartSettings.setLastTool(action.name)
            }
        }
    }

    /** The canvas carried out [command]; it is dropped unless a newer one has replaced it already. */
    fun onDrawingCommandHandled(command: DrawingCommand) {
        drawingCommandFlow.compareAndSet(command, null)
    }

    /** A cold chart link can receive a tap before the UI has observed any lists. */
    fun toggleStar() {
        viewModelScope.launch {
            try {
                if (!watchlistRepository.toggleItem(appSettings.selectedWatchlistId.first(), key)) {
                    eventChannel.send(ChartEvent.WatchlistFull(Limits.MAX_ITEMS_PER_WATCHLIST))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Watchlist update failed", e)
                eventChannel.send(ChartEvent.WatchlistUpdateFailed)
            }
        }
    }

    // ------------------------------------------------------------------ formatting

    private fun buildState(
        lookup: MarketLookup,
        ticker: Ticker?,
        spark: Sparkline,
        items: List<WatchlistItem>?,
        settings: ChartSettings,
        shrinkZeros: Boolean,
    ): ChartUiState {
        val market = lookup.market
        val usesIndicative = market?.tradingSchedule == MarketHours.TRADFI_SESSION && ticker?.indexPrice != null
        val displayedPrice = if (usesIndicative) ticker.indexPrice else ticker?.last
        fun price(value: Double?): String =
            if (value == null) PriceFormat.NO_VALUE
            else PriceFormat.formatPrice(value, market?.pricePrecision ?: PriceFormat.fallbackPrecision(value))

        val indexSpark = if (
            usesIndicative &&
            displayedPrice != null &&
            spark.priceBasis == PriceBasis.INDEX &&
            spark.history == HistoryState.VERIFIED &&
            !spark.isEmpty &&
            spark.firstClose != null
        ) {
            spark.withLast(displayedPrice)
        } else {
            null
        }
        // No ticker, no change: the window alone would describe a price the header is not showing.
        val change = when {
            ticker == null -> null
            indexSpark != null -> indexChangePct(displayedPrice!!, indexSpark)
            else -> lastChangePct(ticker, spark)
        }
        val high = if (indexSpark != null) {
            (indexSpark.high ?: displayedPrice)?.coerceAtLeast(displayedPrice!!)
        } else {
            ticker?.high24h
        }
        val low = if (indexSpark != null) {
            (indexSpark.low ?: displayedPrice)?.coerceAtMost(displayedPrice!!)
        } else {
            ticker?.low24h
        }
        return ChartUiState(
            key = key,
            market = market,
            pair = market?.displayLabel() ?: key.fallbackLabel,
            unavailable = lookup.resolved && market?.active != true,
            priceText = price(displayedPrice),
            lastPriceText = price(ticker?.last),
            changeText = PriceFormat.formatChangePct(change),
            isUp = (change ?: 0.0) >= 0.0,
            hasTrend = change != null,
            indicativePrice = usesIndicative,
            statsFromLast = usesIndicative && indexSpark == null,
            askText = price(ticker?.ask),
            bidText = price(ticker?.bid),
            highText = price(high),
            lowText = price(low),
            volumeText = ticker?.volumeBase24h?.let(::formatBaseVolume) ?: PriceFormat.NO_VALUE,
            starred = items?.any { it.key == key } == true,
            // Removing a market is possible even at the limit.
            canStar = items != null &&
                (items.any { it.key == key } || items.size < Limits.MAX_ITEMS_PER_WATCHLIST),
            shrinkZeros = shrinkZeros,
            settings = settings,
        )
    }

    private fun indexChangePct(price: Double, spark: Sparkline): Double? {
        val first = spark.firstClose ?: return null
        if (first <= 0.0 || !first.isFinite() || !price.isFinite()) return null
        return (price - first) / first * 100.0
    }

    /** Strictly Last-basis 24 h change; never mixes an indicative index price with a Last open or anchor. */
    private fun lastChangePct(ticker: Ticker, spark: Sparkline): Double? {
        ticker.changePct24h?.let { return it }
        val open = ticker.open24h
        if (open != null && open > 0.0 && open.isFinite()) {
            return (ticker.last - open) / open * 100.0
        }
        if (spark.priceBasis != PriceBasis.LAST || spark.history != HistoryState.VERIFIED || spark.isEmpty) {
            return null
        }
        val updated = spark.withLast(ticker.last)
        val first = updated.firstClose ?: return null
        val last = updated.lastClose ?: return null
        if (first <= 0.0 || !first.isFinite() || !last.isFinite()) return null
        return (last - first) / first * 100.0
    }

    /**
     * The 24 h base volume is printed in full (`32,085.64`); only genuinely large numbers
     * are compacted, so a 225.40 BTC volume no longer reads the same as 225.40 M.
     */
    private fun formatBaseVolume(volume: Double): String =
        if (volume.isFinite() && kotlin.math.abs(volume) < COMPACT_VOLUME_FROM) {
            PriceFormat.formatPrice(volume, 2)
        } else {
            PriceFormat.formatVolume(volume)
        }

    /** Result of the one-shot instrument lookup. [resolved] is `false` only while it is running. */
    private data class MarketLookup(val market: Market?, val resolved: Boolean) {
        companion object {
            val PENDING = MarketLookup(null, resolved = false)
        }
    }

    private companion object {
        const val TAG = "ChartViewModel"
        const val STOP_TIMEOUT_MS = 5_000L

        /** Below this the 24 h volume is printed in full, above it in compact `1.2M` notation. */
        const val COMPACT_VOLUME_FROM = 1_000_000.0
    }
}
