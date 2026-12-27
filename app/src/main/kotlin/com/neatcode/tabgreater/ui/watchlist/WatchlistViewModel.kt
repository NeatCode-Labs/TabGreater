package com.neatcode.tabgreater.ui.watchlist

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.neatcode.tabgreater.core.data.flow.observeEach
import com.neatcode.tabgreater.core.data.repo.MarketRepository
import com.neatcode.tabgreater.core.data.repo.SavedPair
import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.data.repo.SparklineRepository
import com.neatcode.tabgreater.core.data.repo.WatchlistRepository
import com.neatcode.tabgreater.core.data.settings.AppSettings
import com.neatcode.tabgreater.core.data.settings.WatchlistRefreshRates
import com.neatcode.tabgreater.core.live.MarketState
import com.neatcode.tabgreater.core.live.PriceFreshness
import com.neatcode.tabgreater.core.live.PriceRequestProblem
import com.neatcode.tabgreater.core.live.priceRequestProblem
import com.neatcode.tabgreater.core.data.repo.HistoryState
import kotlinx.coroutines.Job
import com.neatcode.tabgreater.core.live.LiveStatus
import com.neatcode.tabgreater.core.live.MarketDataRepository
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.exchangeFailureKind
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.SortMode
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.TileSize
import com.neatcode.tabgreater.core.model.Watchlist
import com.neatcode.tabgreater.core.model.WatchlistItem
import com.neatcode.tabgreater.ui.cardDisplayLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Drives the Watchlists screen.
 *
 * The tile pipeline is rebuilt only when it has to be: the item list restarts when the selected
 * watchlist changes, the ticker subscription restarts when the **set of market keys** changes and
 * sparkline subscriptions are started or cancelled per key (never wholesale) as tickers come and
 * go — changing only the sort order or the tile size re-sorts the existing tiles without touching
 * any socket.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchlistViewModel(
    private val watchlistRepository: WatchlistRepository,
    private val marketRepository: MarketRepository,
    private val sparklineRepository: SparklineRepository,
    private val marketDataRepository: MarketDataRepository,
    private val settingsStore: AppSettings,
    private val marketCatalogRefreshSignals: Flow<Unit> = periodicMarketCatalogRefreshSignals(),
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
    private val outcomeRolloverRetryMs: Long = OUTCOME_ROLLOVER_RETRY_MS,
) : ViewModel() {

    /**
     * How often the grid may redraw, as a hot value the throttle can read without restarting.
     *
     * Eagerly started so `.value` is a real setting rather than the default by the time the first
     * ticker arrives; a change takes effect on the next tick, not by rebuilding the pipeline.
     */
    private val refreshMs: StateFlow<Long> = settingsStore.watchlistRefreshMs
        .catch { e -> Log.w(TAG, "refresh rate unavailable", e); emit(WatchlistRefreshRates.DEFAULT) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, WatchlistRefreshRates.DEFAULT)

    /** The tab the user picked; `null` until restored, and ignored when it no longer exists. */
    private val requestedId = MutableStateFlow<Long?>(null)

    private var foreground = false
    private val foregroundState = MutableStateFlow(false)
    private var recoveryGeneration = 0L
    private var recoveryJob: Job? = null
    private val refreshUi = MutableStateFlow(RefreshUi())
    private var lastObservedPrices: Map<MarketKey, MarketState> = emptyMap()

    /** An ordinary foreground transition uses the existing price subscription. */
    fun onForeground() {
        if (foreground) return
        foreground = true
        foregroundState.value = true
        beginRecovery()
    }

    fun onBackground() {
        foreground = false
        foregroundState.value = false
        if (refreshUi.value.reconnecting) {
            // Do not retry in the background. Re-evaluate the visible list on return,
            // when the network may have changed again.
            cancelPriceRefresh()
            refreshUi.update { it.copy(connection = null, outage = it.outage?.copy(reconnectKeys = null)) }
        }
        endRecovery(recoveryGeneration)
    }

    /**
     * Keep an outage across Home and intermediate, unvalidated networks. Only a verified
     * return triggers a batch. Opening the sheet, rotating or switching tabs never does.
     */
    internal fun onPriceConnectionChanged(connection: PriceConnection?, elapsedMs: Long) {
        if (!foreground) return
        val before = refreshUi.value
        if (connection == before.connection) return
        val offline = connection?.preventsUpdates == true
        val reconnect = before.outage
            ?.takeIf { it.reconnectKeys == null && connection == PriceConnection.ONLINE }
            ?.copy(reconnectKeys = keysFlow.value)
        if (offline || reconnect != null) cancelPriceRefresh()
        val outage = when {
            offline && before.connection?.preventsUpdates != true -> PriceOutage(elapsedMs)
            reconnect != null -> reconnect
            else -> before.outage
        }
        refreshUi.update { it.copy(connection = connection, outage = outage) }
        if (reconnect != null) requestPrices(reconnect)
    }

    private fun beginRecovery(): Long {
        val generation = ++recoveryGeneration
        recoveryJob?.cancel()
        refreshUi.update { it.copy(recovering = foreground) }
        if (foreground) recoveryJob = viewModelScope.launch {
            delay(RECOVERY_GRACE_MS)
            if (generation == recoveryGeneration) refreshUi.update { it.copy(recovering = false) }
        }
        return generation
    }

    private fun endRecovery(generation: Long) {
        if (generation != recoveryGeneration) return
        recoveryJob?.cancel()
        refreshUi.update { it.copy(recovering = false) }
    }

    /** Item ids ticked in selection mode. Held here so it survives a configuration change. */
    private val selectedIds = MutableStateFlow<Set<Long>>(emptySet())

    /**
     * The order the user is dragging, applied on top of the database until Room reports exactly
     * that order after the finger lifts. While it is set the grid is also shown as
     * [SortMode.CUSTOM], so dragging inside a sorted watchlist does not fight the comparator
     * before the drop is persisted.
     */
    private val pendingOrder = MutableStateFlow<DragOrder?>(null)

    private val watchlistsFlow: StateFlow<List<Watchlist>> = watchlistRepository.observeWatchlists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    private val selectedWatchlist: Flow<Watchlist?> =
        combine(watchlistsFlow, requestedId) { lists, id ->
            lists.firstOrNull { it.id == id } ?: lists.firstOrNull()
        }.distinctUntilChanged()

    private val selectedItemsFlow: Flow<WatchlistItems> = selectedWatchlist
        .flatMapLatest { watchlist ->
            val id = watchlist?.id
            if (id == null) flowOf(WatchlistItems(null, emptyList()))
            else watchlistRepository.observeSavedPairs(id).map { WatchlistItems(id, it) }
        }
        .distinctUntilChanged()

    private val itemsFlow: Flow<List<SavedPair>> = selectedItemsFlow
        .map { it.items }
        .distinctUntilChanged()

    /** [itemsFlow] with the order the finger is currently dragging applied on top. */
    private val orderedItemsFlow: Flow<WatchlistItems> =
        combine(selectedItemsFlow, pendingOrder) { current, drag ->
            if (drag == null) current else current.copy(items = orderItems(current.items, drag.ids))
        }

    private val keysFlow: StateFlow<Set<MarketKey>> = itemsFlow
        .map { items -> items.mapNotNullTo(LinkedHashSet()) { it.key } }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    // Each data source degrades to "no data" on failure (full disk, corrupt DB, ...) instead of
    // cancelling the shared pipeline and freezing the screen.
    private val marketsFlow: Flow<Map<MarketKey, CardMarket>> = combine(keysFlow, foregroundState) { keys, isForeground ->
        keys to isForeground
    }.flatMapLatest { (keys, isForeground) ->
        if (keys.isEmpty()) return@flatMapLatest flowOf(emptyMap())
        if (!isForeground) return@flatMapLatest flow { emit(loadMarketMetadata(keys)) }
        // Each source emits its saved labels before touching the network. A slow catalogue
        // must not delay another exchange's precision, prices, or inactive-market status.
        val sources = keys.groupBy { it.exchange }.map { (exchange, group) ->
            observeSourceMarkets(exchange, group.toSet())
        }
        combine(sources) { groups -> buildMap { groups.forEach { putAll(it) } } }
    }.map { markets ->
        // Names and settlement conditions only change when exchange metadata changes.
        markets.mapValues { (_, market) -> CardMarket(market, market.cardDisplayLabel()) }
    }.onStart {
        // Room already knows which rows to show. The catalogue only enriches them.
        emit(emptyMap())
    }.catch { e -> Log.w(TAG, "market lookup failed", e); emit(emptyMap()) }

    private fun observeSourceMarkets(exchange: ExchangeId, keys: Set<MarketKey>): Flow<Map<MarketKey, Market>> = flow {
        var latest = loadMarketMetadata(keys)
        emit(latest)
        marketCatalogRefreshSignals.onStart { emit(Unit) }.collect {
            try {
                marketRepository.refreshMarkets(exchange)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "market catalogue refresh failed for ${exchange.id}", e)
            }
            latest = loadMarketMetadata(keys, latest)
            emit(latest)
        }
    }

    private suspend fun loadMarketMetadata(
        keys: Set<MarketKey>,
        fallback: Map<MarketKey, Market> = emptyMap(),
    ): Map<MarketKey, Market> = try {
        marketRepository.getMarkets(keys)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "market lookup failed", e)
        fallback
    }

    // The sockets keep running at full speed; the throttle only caps how often the grid is rebuilt
    // and recomposed, which is the "Watchlist refresh rate" setting. It sits inside flatMapLatest
    // so the very first quote is still painted the moment it lands, and `throttleTiles` does the
    // same for the quote that first replaces the persisted snapshot — the stale prices the grid
    // shows while the sockets come back after an unlock.
    private val tickersFlow: Flow<Map<MarketKey, MarketState>> = keysFlow
        .onEach { if (foreground) beginRecovery() }
        .flatMapLatest { keys ->
            if (keys.isEmpty()) {
                flowOf(emptyMap())
            } else {
                marketDataRepository.observeMarketState(keys)
                    .onEach { prices ->
                        lastObservedPrices = prices
                        // A confirmation can have the same price and must clear a failed retry
                        // without waiting for the tile's normal redraw interval.
                        refreshUi.update { refresh ->
                            if (refresh.failedAtConfirmation.isEmpty()) refresh else refresh.copy(
                                failedAtConfirmation = refresh.failedAtConfirmation.filter { (key, failedAt) ->
                                    val state = prices[key]
                                    state == null || !hasConfirmationAfterFailure(key, state, failedAt)
                                },
                            )
                        }
                    }
                    .throttleTiles(
                        changed = { a, b -> a.ticker?.let { x -> b.ticker?.let { redrawsTile(x, it) } } ?: (a.ticker != b.ticker) },
                        alwaysChanged = { a, b ->
                            a.freshness != b.freshness || a.failure != b.failure || a.loadingFirstPrice != b.loadingFirstPrice ||
                                refreshUi.value.outage?.sinceMs?.let { since ->
                                    !a.confirmedAfter(since) && b.confirmedAfter(since)
                                } == true
                        },
                    ) { refreshMs.value }
            }
        }
        .onStart { emit(emptyMap()) }
        .catch { e -> Log.w(TAG, "ticker stream failed", e); emit(emptyMap()) }

    private val periodFlow: Flow<SparkPeriod> = selectedWatchlist
        .map { it?.period ?: SparkPeriod.HOURS_24 }
        .distinctUntilChanged()

    /**
     * One candle subscription per market: `observeEach` keeps the flows of unchanged keys alive,
     * so adding or removing a single ticker never re-fetches the other sparklines — only a period
     * change restarts the whole set. A broken market drops out of the map instead of failing it.
     *
     * The throttle cannot sit inside a `flatMapLatest` over the keys the way [tickersFlow]'s does
     * (that is exactly what `observeEach` is here to avoid), so `throttleTiles` reads the map
     * itself: the key set opens the gate while the map is still being filled, and each market's
     * first candle that replaces the cached one opens it once more.
     */
    private val sparklinesFlow: Flow<SparklineInputs> = periodFlow
        .flatMapLatest { period ->
            keysFlow.observeEach { key ->
                sparklineRepository.observeSparkline(key, MarketIndex.chartPeriod(key, period))
                    .catch { e -> Log.w(TAG, "sparkline failed for ${key.value}", e) }
            }.throttleTiles(
                ::redrawsTile,
                alwaysChanged = { a, b -> a.history != b.history || a.priceBasis != b.priceBasis },
            ) { refreshMs.value }
                .map { values -> SparklineInputs(period, values) }
        }
        .onStart { emit(SparklineInputs(null, emptyMap())) }
        .catch { e -> Log.w(TAG, "sparkline stream failed", e); emit(SparklineInputs(null, emptyMap())) }

    private val itemCountsFlow: Flow<Map<Long, Int>> =
        flow { emitAll(watchlistRepository.observeItemCounts()) }
            .onStart { emit(emptyMap()) }
            .catch { e -> Log.w(TAG, "item counts unavailable", e); emit(emptyMap()) }

    private val shrinkZerosFlow: Flow<Boolean> = settingsStore.shrinkZeros
        .onStart { emit(true) }
        .catch { e -> Log.w(TAG, "settings unavailable", e); emit(true) }
        .distinctUntilChanged()

    private val extrasFlow: Flow<Extras> =
        combine(selectedIds, itemCountsFlow, shrinkZerosFlow) { selected, counts, shrinkZeros ->
            Extras(selected, counts, shrinkZeros)
        }

    private val tileInputs: Flow<TileInputs> =
        combine(orderedItemsFlow, marketsFlow, tickersFlow, sparklinesFlow) { items, markets, tickers, sparks ->
            TileInputs(items.watchlistId, items.items, markets, tickers, sparks.values, sparks.period)
        }

    val uiState: StateFlow<WatchlistUiState> = combine(
        watchlistsFlow,
        selectedWatchlist,
        tileInputs,
        extrasFlow,
        refreshUi,
    ) { lists, watchlist, inputs, extras, refresh ->
        val period = watchlist?.period ?: SparkPeriod.HOURS_24
        // pendingOrder is read directly instead of being combined in: every change to it also
        // re-emits orderedItemsFlow, so this block always sees the value the tiles were built
        // from — combining it separately would let the sort flip one frame before the order does.
        val sort = if (pendingOrder.value != null) SortMode.CUSTOM else watchlist?.sort ?: SortMode.CUSTOM
        val now = nowEpochMs()
        val tiles = buildTiles(inputs, period, sort, now)
        val issues = priceIssues(inputs, refresh, now)
        val requestedKeys = inputs.items.mapNotNullTo(HashSet()) { it.key }
        val refreshing = refresh.activeKeys.any { it in requestedKeys }
        val reconnecting = refreshing && refresh.reconnecting
        val connection = refresh.connection?.takeIf { requestedKeys.any { key -> inputs.checksPrice(key, now) } }
        // Some networks (including VPNs) carry quotes while Android cannot validate them.
        // Old cached confirmations cannot clear an outage, but fresh exchange replies can.
        val waitingForNetwork = refresh.outage?.takeIf { it.reconnectKeys == null }?.let { outage ->
            requestedKeys.any { key ->
                inputs.checksPrice(key, now) && inputs.tickers[key]?.confirmedAfter(outage.sinceMs) != true
            }
        } == true
        val hasError = issues.any { issue ->
            issue.kind == PriceIssueKind.ERROR &&
                (!reconnecting || issue.key !in refresh.activeKeys ||
                    (issue.failure != null && issue.failure != ExchangeFailureKind.TRANSIENT))
        }
        // Only a genuinely outstanding first load can outlast the short foreground grace.
        // One old price, a failed call or a missing result still needs attention.
        val firstLoad = !refreshing && issues.isNotEmpty() && issues.all {
            it.kind == PriceIssueKind.UNCONFIRMED && inputs.tickers[it.key]?.loadingFirstPrice == true
        }
        val tilesReady = watchlist?.id == inputs.watchlistId &&
            (requestedKeys.isEmpty() ||
                (inputs.tickers.keys.containsAll(requestedKeys) && inputs.sparkPeriod == period))
        WatchlistUiState(
            watchlists = lists,
            selectedId = watchlist?.id,
            period = period,
            tileSize = watchlist?.tileSize ?: TileSize.SMALL,
            sort = sort,
            tiles = tiles,
            liveStatus = if (inputs.tickers.values.any {
                    it.freshness == PriceFreshness.CURRENT || it.freshness == PriceFreshness.MARKET_CLOSED
                }
            ) LiveStatus.LIVE else LiveStatus.CONNECTING,
            priceRefreshStatus = when {
                inputs.items.isEmpty() -> PriceRefreshStatus.EMPTY
                requestedKeys.isEmpty() -> PriceRefreshStatus.UNAVAILABLE
                connection?.preventsUpdates == true || hasError -> PriceRefreshStatus.ERROR
                waitingForNetwork -> PriceRefreshStatus.STALE
                // The live feed may confirm the entire list before the snapshot returns.
                reconnecting && issues.isEmpty() -> PriceRefreshStatus.CURRENT
                reconnecting || (refreshing && refresh.recovering) -> PriceRefreshStatus.REFRESHING
                issues.isEmpty() -> PriceRefreshStatus.CURRENT
                refresh.recovering || firstLoad -> PriceRefreshStatus.REFRESHING
                else -> PriceRefreshStatus.STALE
            },
            priceIssues = issues,
            priceConnection = connection,
            refreshInProgress = refreshing || firstLoad,
            shrinkZeros = extras.shrinkZeros,
            selectedIds = pruneSelection(extras.selected, tiles),
            itemCounts = extras.counts,
            tilesWatchlistId = inputs.watchlistId,
            tilesReady = tilesReady,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), WatchlistUiState())

    /**
     * Cached, per-id content for pages that the HorizontalPager composes around the selected page.
     * This path reads Room/process caches only; it never collects observeMarketState or
     * observeSparkline, so a preview cannot acquire ticker or candle subscriptions.
     */
    fun previewPageState(watchlistId: Long): Flow<WatchlistPageUiState?> = combine(
        watchlistRepository.observeWatchlist(watchlistId),
        watchlistRepository.observeSavedPairs(watchlistId),
    ) { watchlist, items ->
        if (watchlist == null) null else watchlist to items
    }
        .distinctUntilChanged()
        .flatMapLatest { source ->
            if (source == null) flowOf<WatchlistPageUiState?>(null)
            else flow<WatchlistPageUiState?> {
                val (watchlist, items) = source
                val inputs = buildCachedPageInputs(watchlist, items)
                emit(pageState(watchlist, inputs))

                if (items.isNotEmpty()) {
                    val sparks = loadCachedSparklines(items, watchlist.period)
                    if (sparks.isNotEmpty()) emit(pageState(watchlist, inputs.copy(sparks = sparks)))
                }
            }
        }
        .catch { e ->
            Log.w(TAG, "watchlist preview failed for $watchlistId", e)
            emit(null)
        }

    private suspend fun buildCachedPageInputs(
        watchlist: Watchlist,
        items: List<SavedPair>,
    ): TileInputs {
        val keys = items.mapNotNullTo(LinkedHashSet()) { it.key }
        if (keys.isEmpty()) return TileInputs(watchlist.id, items, emptyMap(), emptyMap(), emptyMap(), watchlist.period)
        val markets = loadMarketMetadata(keys).mapValues { (_, market) ->
            CardMarket(market, market.cardDisplayLabel())
        }
        val tickers = try {
            marketDataRepository.cachedMarketStates(keys)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "cached ticker preview failed for ${watchlist.id}", e)
            emptyMap()
        }
        return TileInputs(watchlist.id, items, markets, tickers, emptyMap(), watchlist.period)
    }

    private suspend fun loadCachedSparklines(
        items: List<SavedPair>,
        period: SparkPeriod,
    ): Map<MarketKey, Sparkline> = coroutineScope {
        items.asSequence().mapNotNull { it.key }.distinct().map { key ->
            async {
                key to try {
                    sparklineRepository.cached(key, MarketIndex.chartPeriod(key, period))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "cached sparkline preview failed for ${key.value}", e)
                    Sparkline.EMPTY
                }
            }
        }.toList().awaitAll().toMap()
    }

    private fun pageState(watchlist: Watchlist, inputs: TileInputs): WatchlistPageUiState =
        WatchlistPageUiState(
            watchlistId = watchlist.id,
            period = watchlist.period,
            tileSize = watchlist.tileSize,
            sort = watchlist.sort,
            tiles = buildTiles(
                inputs,
                watchlist.period,
                watchlist.sort,
                nowEpochMs(),
            ),
        )

    init {
        viewModelScope.launch {
            val fallback = watchlistRepository.ensureDefault()
            requestedId.value = settingsStore.selectedWatchlistId.first() ?: fallback
        }
        // Prune selected item ids out-of-band whenever items change so `combine` stays pure.
        viewModelScope.launch {
            itemsFlow.collect { items ->
                val alive = items.mapTo(HashSet(items.size)) { it.id }
                selectedIds.update { selected ->
                    if (selected.isEmpty() || selected.all { it in alive }) selected else selected.intersect(alive)
                }
            }
        }
        // Clear the optimistic drag order only after the finger lifts and Room catches up.
        viewModelScope.launch {
            combine(selectedWatchlist, selectedItemsFlow, pendingOrder) { list, current, drag ->
                drag != null && !drag.dragging &&
                    list?.sort == SortMode.CUSTOM &&
                    current.items.sortedBy { it.position }.map { it.id } == drag.ids
            }.collect { caughtUp ->
                if (caughtUp) pendingOrder.value = null
            }
        }
        viewModelScope.launch {
            combine(
                watchlistRepository.observeWatchlists(),
                watchlistRepository.observeAllKeys(),
                foregroundState,
            ) { lists, keys, isForeground -> Triple(lists, keys, isForeground) }
                .distinctUntilChanged()
                .collectLatest { (lists, keys, isForeground) ->
                    if (isForeground) monitorDailyOutcomeRollovers(lists, keys)
                }
        }
    }

    /**
     * Watches every saved list while the Watchlists screen is active. An expired daily
     * priceBinary keeps its existing contract identity until a complete refreshed catalogue has
     * confirmed one unique next contract with the same Yes/No side.
     */
    private suspend fun monitorDailyOutcomeRollovers(lists: List<Watchlist>, keys: Set<MarketKey>) {
        if (keys.none { it.exchange == ExchangeId.HYPERLIQUID && it.base.startsWith("OUTCOME_") }) return
        var refreshCache = true
        while (true) {
            try {
                if (refreshCache) {
                    marketRepository.refreshMarkets(ExchangeId.HYPERLIQUID).onFailure {
                        Log.w(TAG, "daily outcome catalogue refresh failed", it)
                    }
                    refreshCache = false
                }

                val itemsByList = lists.associate { list ->
                    list.id to watchlistRepository.observeItems(list.id).first()
                }
                val savedKeys = itemsByList.values.flatten().mapTo(LinkedHashSet()) { it.key }
                val metadata = marketRepository.getMarkets(savedKeys)
                val now = nowEpochMs()
                val grouped = itemsByList.flatMap { (listId, items) ->
                    items.mapNotNull { item ->
                        val market = metadata[item.key] ?: return@mapNotNull null
                        val seriesId = market.rolloverSeriesId ?: return@mapNotNull null
                        val side = market.outcomeSide?.trim()?.lowercase(Locale.ROOT)
                            ?.takeIf { it == "yes" || it == "no" } ?: return@mapNotNull null
                        if (market.instrumentKind != InstrumentKind.OUTCOME || market.expiresAt == null) return@mapNotNull null
                        DailyOutcomeItem(listId, item, market, seriesId, side)
                    }
                }

                val due = grouped.groupBy { it.listId to it.groupKey() }.values.mapNotNull { group ->
                    val alreadyHasCurrent = group.any {
                        it.market.active && it.market.expiresAt?.let { expiry -> expiry > now } == true
                    }
                    if (alreadyHasCurrent) null
                    else group.filter { it.market.expiresAt?.let { expiry -> expiry <= now } == true }
                        .maxByOrNull { it.market.expiresAt ?: Long.MIN_VALUE }
                }

                if (due.isNotEmpty()) {
                    // Repaint at expiry even if the venue is offline and no price tick arrives.
                    val expiredAt = due.maxOf { checkNotNull(it.market.expiresAt) }
                    refreshUi.update { it.copy(lastDailyExpiry = expiredAt) }
                    val catalogRefresh = marketRepository.refreshMarkets(ExchangeId.HYPERLIQUID, force = true)
                    catalogRefresh.onFailure {
                        Log.w(TAG, "daily outcome rollover refresh failed", it)
                    }
                    if (catalogRefresh.isFailure) {
                        delay(outcomeRolloverRetryMs.coerceAtLeast(1L))
                        continue
                    }
                    val refreshed = marketRepository.getMarkets(savedKeys)
                    val refreshedAt = nowEpochMs()
                    var rolled = false
                    var eligibilityWaitMs: Long? = null
                    for (entry in due) {
                        val current = refreshed[entry.item.key] ?: entry.market
                        val next = marketRepository.nextDailyOutcomeMarket(current, refreshedAt) ?: continue
                        val untilNextExpiry = (next.expiresAt ?: continue) - refreshedAt
                        if (untilNextExpiry > DAILY_ROLLOVER_LEAD_WINDOW_MS) {
                            val untilEligible = untilNextExpiry - DAILY_ROLLOVER_LEAD_WINDOW_MS
                            eligibilityWaitMs = minOf(eligibilityWaitMs ?: Long.MAX_VALUE, untilEligible)
                            continue
                        }
                        if (untilNextExpiry <= 0L) continue
                        rolled = watchlistRepository.rolloverItem(entry.item.id, entry.item.key, next.key) || rolled
                    }
                    if (rolled) continue
                    delay((eligibilityWaitMs ?: outcomeRolloverRetryMs).coerceAtLeast(1L))
                    continue
                }

                val nextDeadline = grouped.asSequence()
                    .filter { it.market.active }
                    .mapNotNull { it.market.expiresAt }
                    .filter { it > now }
                    .minOrNull()
                if (nextDeadline == null) return
                delay((nextDeadline - now).coerceAtLeast(1L))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(TAG, "daily outcome rollover monitor failed", failure)
                delay(outcomeRolloverRetryMs.coerceAtLeast(1L))
            }
        }
    }

    private fun DailyOutcomeItem.groupKey(): String = "$seriesId|$side|${market.quote}"

    /** Switches tab and remembers the choice across app restarts. */
    fun selectWatchlist(id: Long) {
        val previous = uiState.value.selectedId
        if (previous != id) {
            cancelPriceRefresh()
            refreshHistoryJob?.cancel()
            if (foreground) beginRecovery()
        }
        requestedId.value = id
        if (previous != id) {
            selectedIds.value = emptySet()
            pendingOrder.value = null
        }
        viewModelScope.launch { settingsStore.setSelectedWatchlistId(id) }
    }

    fun setPeriod(period: SparkPeriod) {
        cancelPriceRefresh()
        refreshHistoryJob?.cancel()
        withSelected { watchlistRepository.setPeriod(it, period) }
    }

    fun setTileSize(size: TileSize) = withSelected { watchlistRepository.setTileSize(it, size) }

    fun setSort(sort: SortMode) = withSelected { watchlistRepository.setSort(it, sort) }

    /** One REST round for the visible markets (app foreground, pull-to-refresh). */
    private var refreshJob: Job? = null
    private var refreshHistoryJob: Job? = null
    private var refreshRequestGeneration = 0L
    private var activeRefreshRecoveryGeneration: Long? = null

    /** Invalidates a cancelled request before a replacement request can start. */
    private fun cancelPriceRefresh() {
        val job = refreshJob ?: return
        if (!job.isActive) return

        refreshRequestGeneration++
        refreshJob = null
        job.cancel()
        refreshUi.update { it.copy(activeKeys = emptySet(), reconnecting = false) }
        activeRefreshRecoveryGeneration?.let(::endRecovery)
        activeRefreshRecoveryGeneration = null
    }

    fun refresh() = requestPrices(reconnect = null)

    private fun requestPrices(reconnect: PriceOutage?) {
        if (refreshJob?.isActive == true) return
        val requestId = ++refreshRequestGeneration
        refreshJob = viewModelScope.launch {
            val state = uiState.value
            val keys = reconnect?.reconnectKeys ?: state.tiles.mapNotNullTo(LinkedHashSet()) { it.key }
            if (keys.isEmpty()) return@launch
            val disconnectedAtMs = reconnect?.sinceMs
            val automatic = disconnectedAtMs != null
            if (!automatic) refreshHistoryJob?.cancel()
            val generation = beginRecovery()
            activeRefreshRecoveryGeneration = generation
            refreshUi.update {
                it.copy(
                    activeKeys = keys,
                    reconnecting = automatic,
                    failedAtConfirmation = if (automatic) it.failedAtConfirmation else it.failedAtConfirmation - keys,
                )
            }
            try {
                val result = if (disconnectedAtMs != null) {
                    marketDataRepository.refreshAfterReconnect(keys, disconnectedAtMs)
                } else {
                    keys.map { it.exchange }.distinct().forEach { com.neatcode.tabgreater.core.exchange.ExchangeRequests.retry(it) }
                    marketDataRepository.refreshResult(keys)
                }
                if (requestId == refreshRequestGeneration) {
                    recordRefreshFailures(result.missing.associateWith { null } + result.failures, disconnectedAtMs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestId == refreshRequestGeneration) {
                    Log.w(TAG, "price refresh failed", e)
                    recordRefreshFailures(keys.associateWith { e }, disconnectedAtMs)
                }
            } finally {
                if (requestId == refreshRequestGeneration) {
                    refreshUi.update { it.copy(activeKeys = emptySet(), reconnecting = false) }
                    if (activeRefreshRecoveryGeneration == generation) activeRefreshRecoveryGeneration = null
                    endRecovery(generation)
                }
            }
            if (automatic || requestId != refreshRequestGeneration) return@launch
            // Candle work must not hold the price action busy after its request has completed.
            refreshHistoryJob = viewModelScope.launch {
                try { sparklineRepository.refresh(keys, state.period) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.w(TAG, "history refresh failed", e) }
            }
        }
    }

    private fun recordRefreshFailures(failures: Map<MarketKey, Throwable?>, disconnectedAtMs: Long?) {
        val confirmations = failures.mapNotNull { (key, failure) ->
            val state = marketDataRepository.currentState(key) ?: lastObservedPrices[key]
            // A live confirmation can beat a slow reconnect snapshot, including at the same price.
            if (disconnectedAtMs != null && state?.confirmedAfter(disconnectedAtMs) == true) return@mapNotNull null
            key to FailedRefreshMarker(
                confirmedAtElapsedMs = state?.confirmedAtElapsedMs,
                tradeTimestamp = state?.ticker?.timestamp,
                tradePrice = state?.ticker?.last,
                failure = failure?.exchangeFailureKind(),
                requestProblem = failure?.priceRequestProblem(),
            )
        }
        if (confirmations.isNotEmpty()) {
            refreshUi.update { it.copy(failedAtConfirmation = it.failedAtConfirmation + confirmations) }
        }
    }

    // ---- Selection mode --------------------------------------------------------------------

    /** Ticks or unticks one tile; the first tick enters selection mode. */
    fun toggleSelection(itemId: Long) {
        selectedIds.update { if (itemId in it) it - itemId else it + itemId }
    }

    fun clearSelection() {
        selectedIds.value = emptySet()
    }

    /** Removal happens straight away, without a confirmation dialog. */
    fun deleteSelected() = withSelection { watchlistRepository.removeItems(it) }

    fun moveSelectedToTop() = withSelection { watchlistRepository.moveItemsToTop(it) }

    /** @param argb `null` removes the stripe. */
    fun colourSelected(argb: Long?) = withSelection { watchlistRepository.setAccentColor(it, argb) }

    fun moveSelectedTo(watchlistId: Long) =
        withSelection { watchlistRepository.moveItemsToWatchlist(it, watchlistId) }

    // ---- Drag reorder ----------------------------------------------------------------------

    /**
     * One step of a drag: shows the tile at [fromIndex] in position [toIndex] immediately.
     * Nothing is written to the database until [commitOrder].
     */
    fun moveTile(fromIndex: Int, toIndex: Int) {
        val current = pendingOrder.value?.ids ?: uiState.value.tiles.map { it.itemId }
        pendingOrder.value = DragOrder(moveItem(current, fromIndex, toIndex), dragging = true)
    }

    /**
     * Persists the dragged order. A watchlist that was sorted by price, change or name becomes
     * Custom, because the manual order *is* the Custom sort.
     */
    fun commitOrder() {
        val order = pendingOrder.value?.ids ?: return
        val id = uiState.value.selectedId ?: return
        pendingOrder.value = DragOrder(order, dragging = false)
        val wasSorted = watchlistsFlow.value.firstOrNull { it.id == id }?.sort != SortMode.CUSTOM
        viewModelScope.launch {
            try {
                if (wasSorted) watchlistRepository.setSort(id, SortMode.CUSTOM)
                watchlistRepository.reorderItems(id, order)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "reorder failed", e)
                pendingOrder.value = null
            }
        }
    }

    private fun withSelected(block: suspend (Long) -> Unit) {
        val id = uiState.value.selectedId ?: return
        viewModelScope.launch { block(id) }
    }

    /** Runs a bulk action on the ticked items and leaves selection mode when it is done. */
    private fun withSelection(block: suspend (Set<Long>) -> Unit) {
        val ids = selectedIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            try {
                block(ids)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed write must not strand the user in selection mode.
                Log.w(TAG, "selection action failed", e)
            }
            selectedIds.value = emptySet()
        }
    }

    /** Pure intersection for the current emission; state pruning runs in the `itemsFlow` collector. */
    private fun pruneSelection(selected: Set<Long>, tiles: List<TileUiState>): Set<Long> {
        if (selected.isEmpty()) return selected
        val alive = tiles.mapTo(HashSet(tiles.size)) { it.itemId }
        return if (selected.all { it in alive }) selected else selected.intersect(alive)
    }

    private fun buildTiles(inputs: TileInputs, period: SparkPeriod, sort: SortMode, now: Long): List<TileUiState> {
        val rows = inputs.items.map { item ->
            val key = item.key ?: return@map unavailableRow(item)
            val marketState = inputs.tickers[key]
            val ticker = marketState?.ticker
            val cardMarket = inputs.markets[key]
            val market = cardMarket?.market
            val usesIndicative = market?.tradingSchedule == MarketHours.TRADFI_SESSION && ticker?.indexPrice != null
            val displayedPrice = if (usesIndicative) ticker.indexPrice else ticker?.last
            // The newest bar is still forming and its close only moves when the exchange pushes a
            // kline, so the line follows the live quote of the same price basis — never graft an
            // indicative index price onto LAST candles.
            val rawSpark = inputs.sparks[key]
            val spark = when {
                rawSpark == null -> null
                usesIndicative && rawSpark.priceBasis != PriceBasis.INDEX -> rawSpark.withLast(ticker.last)
                else -> rawSpark.withLast(displayedPrice)
            }
            val ended = market?.dailyContractEnded(now) == true
            val index = MarketIndex.from(key)
            val pair = cardMarket?.label ?: key.fallbackLabel
            val isEventOutcome = market?.instrumentKind == InstrumentKind.OUTCOME
            val marketContext = PriceFormat.cardUnit(market?.unit, pair)
            val chartPeriod = MarketIndex.chartPeriod(key, period)
            val usesIndexStats = usesIndexSparkline(usesIndicative, period, chartPeriod, spark)
            val numbers = tileNumbers(
                period = period,
                ticker = ticker,
                spark = spark,
                chartPeriod = chartPeriod,
                priceOverride = displayedPrice,
                indicativeIndex = usesIndicative,
            )
            val precision = market?.pricePrecision ?: PriceFormat.fallbackPrecision(numbers.price)
            val chartDays = if (index != null) MarketIndex.chartDays(spark?.points?.size ?: 0) else null
            val closed = marketState?.freshness == PriceFreshness.MARKET_CLOSED
            val baseStatus = when {
                closed -> "Closed"
                marketState?.failure == ExchangeFailureKind.MARKET_PAUSED || ticker?.tradingPaused == true -> "Paused"
                ended -> "Ended"
                market?.active == false -> "Inactive"
                marketState?.loadingFirstPrice == true -> "Loading"
                numbers.price == null -> "No data"
                marketState?.freshness == PriceFreshness.OLD -> "Old"
                marketState?.freshness != PriceFreshness.CURRENT -> "Cached"
                index != null -> "Daily"
                !usesIndicative && spark != null && spark.history != HistoryState.VERIFIED -> "History"
                else -> null
            }
            val showIndicativeBadge = usesIndicative &&
                (baseStatus == null || baseStatus == "Closed" || baseStatus == "Paused" || baseStatus == "Old" || baseStatus == "Cached")
            val statusLabel = listOfNotNull(
                baseStatus,
                "Idx".takeIf { showIndicativeBadge },
                chartDays?.let { "${it}D chart" },
            ).joinToString(" · ").ifEmpty { null }
            val indicativePeriodLabel = if (period == SparkPeriod.HOURS_24) "24h" else period.label
            val indicativeStatsNote = if (usesIndicative && !usesIndexStats) {
                "$indicativePeriodLabel stats from Last"
            } else {
                null
            }
            TileRow(
                item = item,
                price = numbers.price,
                changePct = numbers.changePct,
                tile = TileUiState(
                    itemId = item.id,
                    key = key,
                    exchangeLabel = key.exchange.displayName.uppercase(java.util.Locale.ROOT),
                    pair = pair,
                    marketContext = marketContext,
                    isEventOutcome = isEventOutcome,
                    twoLineLabel = isEventOutcome || '\n' in pair || pair.length > MAX_SINGLE_LINE_LABEL_CHARS,
                    priceText = numbers.price?.let { index?.format(it) ?: PriceFormat.formatPriceCompact(it, precision) },
                    changeText = numbers.changePct?.let { PriceFormat.formatChangePct(it) },
                    absChangeText = if (index != null) null else absChangeText(numbers.absChange, numbers.changePct, precision),
                    highText = numbers.high?.let { PriceFormat.formatPriceCompact(it, precision) },
                    lowText = numbers.low?.let { PriceFormat.formatPriceCompact(it, precision) },
                    volumeText = numbers.volume?.let { PriceFormat.formatVolume(it) },
                    isUp = numbers.changePct != null && numbers.changePct >= 0.0,
                    sparkMatchesPeriod = chartPeriod == period,
                    spark = spark?.points?.takeIf { if (index != null) chartDays != null else it.size >= 2 },
                    accent = item.accentColor,
                    statusLabel = statusLabel,
                    statusDescription = if (index != null) {
                        listOfNotNull(
                            "Daily market cap snapshot",
                            chartDays?.let { "$it-day chart" },
                            "Change over ${period.label} " + (numbers.changePct?.let(PriceFormat::formatChangePct) ?: "unavailable"),
                            "Powered by CoinGecko",
                        ).joinToString(" · ")
                    } else if (ended) {
                        "This daily contract has ended. Any displayed price belongs to that contract."
                    } else if (closed) {
                        if (usesIndicative) {
                            listOfNotNull(
                                "Market closed",
                                "showing indicative index price",
                                indicativeStatsNote,
                            ).joinToString(" · ")
                        } else {
                            "Market closed · showing latest session price"
                        }
                    } else listOfNotNull(
                        if (market?.active == false) "Market is inactive" else null,
                        if (usesIndicative) {
                            listOfNotNull(
                                "Showing indicative index price",
                                indicativeStatsNote,
                            ).joinToString(" · ")
                        } else {
                            null
                        },
                        when (marketState?.freshness) {
                            PriceFreshness.OLD -> if (key.exchange == ExchangeId.HYPERLIQUID)
                                "Showing an earlier trade price" else "Showing an earlier price update"
                            PriceFreshness.CURRENT -> null
                            else -> "Showing saved data until a price is confirmed"
                        },
                        if (spark != null && spark.history != HistoryState.VERIFIED) "History is not yet verified" else null,
                    ).joinToString(". "),
                ),
            )
        }
        return rows.sortedWith(comparator(sort)).map { it.tile }
    }

    private companion object {
        /** Keeps the sockets alive across a configuration change instead of tearing them down. */
        const val STOP_TIMEOUT_MS = 5_000L
        const val RECOVERY_GRACE_MS = 5_000L
        private const val TAG = "WatchlistVM"

        private const val MAX_SINGLE_LINE_LABEL_CHARS = 12
    }
}

private const val MARKET_CATALOG_REFRESH_MS = 10L * 60 * 1_000
private const val OUTCOME_ROLLOVER_RETRY_MS = 5L * 60 * 1_000
private const val DAILY_ROLLOVER_LEAD_WINDOW_MS = 24L * 60 * 60 * 1_000

/** The parts of the state that do not come out of the tile pipeline. */
private class Extras(
    val selected: Set<Long>,
    val counts: Map<Long, Int>,
    val shrinkZeros: Boolean,
)

internal fun unavailableRow(item: SavedPair) = TileRow(
    item = item,
    price = null,
    changePct = null,
    tile = TileUiState(
        itemId = item.id,
        key = null,
        exchangeLabel = "Unavailable",
        pair = item.unavailablePair ?: "Saved pair",
        priceText = null,
        changeText = null,
        absChangeText = null,
        highText = null,
        lowText = null,
        volumeText = null,
        isUp = false,
        spark = null,
        accent = item.accentColor,
        statusDescription = "This saved pair is unavailable. Tap to select it.",
    ),
)

private data class CardMarket(val market: Market, val label: String)

private data class DailyOutcomeItem(
    val listId: Long,
    val item: WatchlistItem,
    val market: Market,
    val seriesId: String,
    val side: String,
)

/** The four independent streams a tile is assembled from. */
private data class TileInputs(
    val watchlistId: Long?,
    val items: List<SavedPair>,
    val markets: Map<MarketKey, CardMarket>,
    val tickers: Map<MarketKey, MarketState>,
    val sparks: Map<MarketKey, Sparkline>,
    val sparkPeriod: SparkPeriod?,
)

private data class WatchlistItems(
    val watchlistId: Long?,
    val items: List<SavedPair>,
)

private data class DragOrder(
    val ids: List<Long>,
    val dragging: Boolean,
)

private data class SparklineInputs(
    val period: SparkPeriod?,
    val values: Map<MarketKey, Sparkline>,
)


// Retain the time even after validation. The first new quote for each market must
// bypass the grid timer, and only the active list was asked to confirm its prices.
private data class PriceOutage(
    val sinceMs: Long,
    val reconnectKeys: Set<MarketKey>? = null, // null until the network is validated
)

private data class RefreshUi(
    val connection: PriceConnection? = null,
    val outage: PriceOutage? = null,
    val reconnecting: Boolean = false,
    val recovering: Boolean = false,
    val lastDailyExpiry: Long? = null,
    val activeKeys: Set<MarketKey> = emptySet(),
    // Keep an explicit failed retry visible until that price is confirmed again or retried.
    val failedAtConfirmation: Map<MarketKey, FailedRefreshMarker> = emptyMap(),
)

private data class FailedRefreshMarker(
    val confirmedAtElapsedMs: Long?,
    val tradeTimestamp: Long?,
    val tradePrice: Double?,
    val failure: ExchangeFailureKind?,
    val requestProblem: PriceRequestProblem?,
)

private fun periodicMarketCatalogRefreshSignals(): Flow<Unit> = flow {
    while (true) {
        delay(MARKET_CATALOG_REFRESH_MS)
        emit(Unit)
    }
}

/** A successful price response resolves the request error even when it reports an earlier trade. */
private fun hasConfirmationAfterFailure(
    key: MarketKey,
    state: MarketState,
    marker: FailedRefreshMarker,
): Boolean {
    if (state.confirmedAtElapsedMs != null && state.confirmedAtElapsedMs != marker.confirmedAtElapsedMs) return true
    return if (key.exchange == ExchangeId.HYPERLIQUID) {
        val latest = state.ticker ?: return false
        if (latest.timestamp <= 0L) return false
        marker.tradeTimestamp == null || latest.timestamp > marker.tradeTimestamp ||
            (marker.tradePrice != null && latest.last != marker.tradePrice)
    } else {
        false
    }
}

private fun Market.dailyContractEnded(now: Long): Boolean = rolloverSeriesId != null && expiresAt?.let { it <= now } == true

/** Closed, paused and ended markets can retain a final quote without an active price warning. */
private fun TileInputs.checksPrice(key: MarketKey, now: Long): Boolean {
    if (markets[key]?.market?.let { !it.active || it.dailyContractEnded(now) } == true) return false
    val state = tickers[key]
    return state?.freshness != PriceFreshness.MARKET_CLOSED &&
        state?.failure != ExchangeFailureKind.MARKET_PAUSED && state?.ticker?.tradingPaused != true
}

private fun priceIssues(inputs: TileInputs, refresh: RefreshUi, now: Long): List<PriceRefreshIssue> =
    inputs.items.distinctBy { it.key }.mapNotNull { item ->
        val key = item.key ?: return@mapNotNull null
        if (!inputs.checksPrice(key, now)) return@mapNotNull null
        val cardMarket = inputs.markets[key]
        val state = inputs.tickers[key]
        val marker = refresh.failedAtConfirmation[key]?.takeUnless {
            state != null && hasConfirmationAfterFailure(key, state, it)
        }
        val kind = when {
            state?.failure != null || marker != null -> PriceIssueKind.ERROR
            state?.freshness == PriceFreshness.OLD -> PriceIssueKind.OLD
            state?.freshness != PriceFreshness.CURRENT -> PriceIssueKind.UNCONFIRMED
            // The refresh job can finish before its new price reaches the grid. Judge the
            // actual tile input, so a green check never accompanies the pre-outage quote.
            refresh.outage != null && key in refresh.outage.reconnectKeys.orEmpty() &&
                !state.confirmedAfter(refresh.outage.sinceMs) -> PriceIssueKind.UNCONFIRMED
            else -> return@mapNotNull null
        }
        val market = cardMarket?.market
        val trade = state?.ticker?.takeIf { key.exchange == ExchangeId.HYPERLIQUID && it.timestamp > 0L }
        PriceRefreshIssue(
            key = key,
            kind = kind,
            marketLabel = cardMarket?.label?.replace('\n', ' ') ?: key.fallbackLabel,
            lastTradeAtEpochMs = trade?.timestamp,
            lastTradePrice = trade?.let {
                val price = PriceFormat.formatPriceCompact(it.last, market?.pricePrecision ?: PriceFormat.fallbackPrecision(it.last))
                val unit = PriceFormat.compactUnit(market?.unit) ?: key.quote
                "$price $unit"
            },
            lastPriceReceivedAtEpochMs = state?.confirmedAtEpochMs?.takeIf { it > 0 },
            failure = state?.failure ?: marker?.failure,
            requestProblem = if (state?.failure != null) state.requestProblem else marker?.requestProblem,
            hasDisplayedPrice = state?.ticker != null || inputs.sparks[key]?.lastClose != null,
        )
    }
