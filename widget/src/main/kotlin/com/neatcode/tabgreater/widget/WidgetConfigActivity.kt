package com.neatcode.tabgreater.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neatcode.tabgreater.core.data.APP_SCOPE
import com.neatcode.tabgreater.core.data.popular.DEFAULT_POPULAR_PAIRS
import com.neatcode.tabgreater.core.data.popular.PopularPairsRepository
import com.neatcode.tabgreater.core.data.repo.HistoryState
import com.neatcode.tabgreater.core.data.repo.MarketRepository
import com.neatcode.tabgreater.core.data.repo.SparklineRepository
import com.neatcode.tabgreater.core.data.settings.AppSettings
import com.neatcode.tabgreater.core.data.settings.ThemeMode
import com.neatcode.tabgreater.core.live.LiveTickerLauncher
import com.neatcode.tabgreater.core.live.MarketDataRepository
import com.neatcode.tabgreater.core.live.PriceFreshness
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.TGColors
import com.neatcode.tabgreater.core.model.TGDimens
import com.neatcode.tabgreater.core.model.TGLightColors
import com.neatcode.tabgreater.core.model.TradFiGroup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import java.util.Locale

/**
 * The configuration screen the launcher opens when a ticker widget is placed, and again on
 * "Reconfigure" (the provider declares `widgetFeatures="reconfigurable"`).
 *
 * The flow is: pick the instrument and its exchange, choose the background colour and its
 * transparency, switch the sparkline on or off, confirm — all against a live preview of the
 * widget being configured.
 */
class WidgetConfigActivity : ComponentActivity() {

    private val markets: MarketRepository by inject()
    private val popular: PopularPairsRepository by inject()
    private val configs: WidgetConfigStore by inject()
    private val settings: AppSettings by inject()
    private val refresher: GlanceWidgetRefresher by inject()
    private val marketData: MarketDataRepository by inject()
    private val sparklines: SparklineRepository by inject()
    private val appScope: CoroutineScope by inject(APP_SCOPE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val appWidgetId = intent?.extras
            ?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID

        // Anything other than an explicit Save must leave the widget unplaced.
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        setContent {
            val themeMode: ThemeMode? by settings.themeMode.collectAsState(initial = null)
            val dark = themeMode?.isDark(isSystemInDarkTheme()) ?: return@setContent
            LaunchedEffect(dark) { applySystemBarTheme(dark) }
            WidgetConfigTheme(dark = dark) {
                WidgetConfigScreen(
                    loadInitial = { configs.get(appWidgetId) },
                    refreshCatalogue = { markets.refreshAll() },
                    searchPage = { query, limit, offset, filters ->
                        markets.searchPage(
                            query = query,
                            limit = limit,
                            offset = offset,
                            instrumentKind = filters.instrumentKind,
                            exchange = filters.source,
                        )
                    },
                    loadPopularPairs = { popular.pairs() },
                    loadPreview = { key -> previewModel(key) },
                    onSave = { config -> save(appWidgetId, config) },
                    onCancel = { finish() },
                )
            }
        }
    }

    private fun applySystemBarTheme(dark: Boolean) {
        val darkBackground = TGColors.BACKGROUND.toInt()
        val darkBar = SystemBarStyle.dark(darkBackground)
        enableEdgeToEdge(
            statusBarStyle = if (dark) darkBar else {
                SystemBarStyle.light(TGLightColors.BACKGROUND.toInt(), darkBackground)
            },
            navigationBarStyle = if (dark) darkBar else {
                SystemBarStyle.light(TGLightColors.NAV_SURFACE.toInt(), darkBackground)
            },
        )
    }

    /**
     * The real price, 24 h change and cached 24 h closes of the picked pair, so the preview shows
     * what the widget will actually draw instead of a fixed sample (F5-4). Cache-only, exactly
     * like [GlanceWidgetRefresher]. Missing data stays blank until a real reading is available.
     */
    private suspend fun previewModel(key: MarketKey): WidgetRenderModel? {
        val ticker = refresher.tickerFor(key) ?: return null
        val market = refresher.marketFor(key)
        val period = MarketIndex.chartPeriod(key, SparkPeriod.HOURS_24)
        val history = refresher.historyFor(key)
        val usesIndicative = WidgetModelFactory.usesIndicativePrice(ticker, market)
        val verifiedHistory = history.takeIf { it.history == HistoryState.VERIFIED && !it.isEmpty }
        val indicativeHistory = usesIndicative && verifiedHistory?.priceBasis == PriceBasis.INDEX
        val sparkLast = WidgetModelFactory.sparkLastPriceOf(ticker, market, history.priceBasis)
        val rawSpark = history.points.toList()
        val spark = if (sparkLast != null && rawSpark.size >= 2 && period == SparkPeriod.HOURS_24 && history.forming) {
            rawSpark.dropLast(1) + sparkLast.toFloat()
        } else {
            rawSpark
        }
        val historyAnchor = when {
            verifiedHistory == null -> null
            usesIndicative && verifiedHistory.priceBasis == PriceBasis.INDEX -> verifiedHistory.firstClose
            verifiedHistory.priceBasis == PriceBasis.LAST -> verifiedHistory.firstClose
            else -> null
        }
        val priceState = marketData.currentState(key)
        val closed = priceState?.freshness == PriceFreshness.MARKET_CLOSED
        return WidgetModelFactory.build(
            config = WidgetConfig(key),
            ticker = ticker,
            pricePrecision = market?.pricePrecision ?: refresher.precisionFor(key),
            market = market,
            spark = spark,
            now = System.currentTimeMillis(),
            historyAnchor = historyAnchor,
            marketClosed = closed,
            indicativeHistory = indicativeHistory,
        )
    }

    private var saving = false

    /**
     * Persists the configuration before finishing so the launcher's `APPWIDGET_UPDATE` never races
     * DataStore and the live service keeps the foreground-activity FGS start exemption; then seeds
     * the first price and candle window in the background.
     */
    private fun save(appWidgetId: Int, config: WidgetConfig) {
        if (saving) return
        saving = true
        val context = applicationContext
        appScope.launch(Dispatchers.Main.immediate) {
            try {
                configs.put(appWidgetId, config)
                refresher.refreshOne(appWidgetId, includeSparklines = true)
                LiveTickerLauncher.onWidgetsChanged(context)
                if (!isFinishing && !isDestroyed) {
                    setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
                    finish()
                }
            } catch (e: CancellationException) {
                saving = false
                throw e
            } catch (_: Exception) {
                saving = false
                return@launch
            }
            appScope.launch {
                runCatching { marketData.refresh(listOf(config.key)) }
                runCatching { sparklines.refresh(listOf(config.key), SparkPeriod.HOURS_24) }
                refresher.refreshOne(appWidgetId, includeSparklines = true)
            }
        }
    }

}

/**
 * Every field the user can change is `rememberSaveable` (the query through `rememberTextFieldState`,
 * which saves itself): the activity has no `configChanges`, so rotation, a font-size change or a
 * process kill in the picker used to reset the whole screen to
 * "Pick a pair" (finding 15). [MarketKey] is a value class over `String` and not Parcelable, so
 * the pair travels as its raw key. `seeded` is saved too — otherwise the reconfigure path would
 * re-apply the persisted configuration on top of the restored edits.
 */
@Composable
private fun WidgetConfigScreen(
    loadInitial: suspend () -> WidgetConfig?,
    refreshCatalogue: suspend () -> Unit,
    searchPage: suspend (String, Int, Int, WidgetSearchFilters) -> List<Market>,
    loadPopularPairs: suspend () -> List<String>,
    loadPreview: suspend (MarketKey) -> WidgetRenderModel?,
    onSave: (WidgetConfig) -> Unit,
    onCancel: () -> Unit,
) {
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var background by rememberSaveable { mutableLongStateOf(TGColors.SURFACE) }
    var alpha by rememberSaveable { mutableFloatStateOf(1f) }
    var showSparkline by rememberSaveable { mutableStateOf(true) }
    // The query is a TextFieldState rather than a String so that writing into the field from the
    // outside — a chip tap — can place the caret after the pair it typed; the value overload keeps
    // whatever caret the user last had, which in an untouched field is index 0.
    val queryState = rememberTextFieldState()
    val query = queryState.text.toString()
    var seeded by rememberSaveable { mutableStateOf(false) }
    var instrumentKind by rememberSaveable { mutableStateOf<InstrumentKind?>(null) }
    var source by rememberSaveable { mutableStateOf<ExchangeId?>(null) }
    var tradFi by rememberSaveable { mutableStateOf<TradFiGroup?>(null) }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    val filters = remember(instrumentKind, source, tradFi) {
        WidgetSearchFilters(instrumentKind, source, tradFi)
    }
    var searchText by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(ScopedResults()) }
    var loading by remember { mutableStateOf(true) }
    var searchLoading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    var searchFailed by remember { mutableStateOf(false) }
    var failedOffset by remember { mutableStateOf<Int?>(null) }
    var searchGeneration by remember { mutableIntStateOf(0) }
    var retryCount by remember { mutableIntStateOf(0) }
    val resultsListState = rememberLazyListState()
    var preview by remember { mutableStateOf<WidgetRenderModel?>(null) }
    // Starts on the built-in list so the chip row never flashes empty, exactly as "+ Add pair" does.
    var popularPairs by remember { mutableStateOf(DEFAULT_POPULAR_PAIRS) }

    val selected = selectedKey?.let { MarketKey.parseOrNull(it) }

    LaunchedEffect(Unit) {
        if (!seeded) {
            loadInitial()?.let { saved ->
                selectedKey = saved.key.value
                background = saved.backgroundArgb
                alpha = saved.alpha
                showSparkline = saved.showSparkline
            }
            seeded = true
        }
        // The cached catalogue's ranking first, the refreshed one after, as "+ Add pair" does.
        try {
            refreshCatalogue()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Cached catalogue remains usable offline or when a venue fails.
        }
        loading = false
    }

    // Opening this sheet is the only thing that may refresh the ranking, and the repository still
    // lets at most one call per 24 h through to CoinGecko. Kept off the effect above so a slow
    // answer never holds back the instrument catalogue.
    LaunchedEffect(Unit) {
        popularPairs = loadPopularPairs()
    }

    LaunchedEffect(selected) {
        preview = selected?.let { loadPreview(it) }
    }

    // Typing is debounced; a tab tap, or the catalogue refresh landing, re-runs the query at once.
    LaunchedEffect(query) {
        val text = query.trim()
        if (text.isNotEmpty()) delay(SEARCH_DEBOUNCE_MS)
        searchText = text
    }

    LaunchedEffect(searchText, filters, retryCount) {
        val generation = ++searchGeneration
        val requestedQuery = searchText.trim()
        val retryOffset = failedOffset?.takeIf {
            it > 0 && results.query == requestedQuery && results.filters == filters && results.markets.isNotEmpty()
        }

        if (retryOffset != null) {
            searchFailed = false
            hasMore = true
            loadingMore = true
            try {
                val retriedPage = WidgetSearch.page(
                    text = requestedQuery,
                    filters = filters,
                    limit = SEARCH_PAGE_SIZE,
                    offset = retryOffset,
                    searchPage = { query, limit, offset, kind, exchange ->
                        searchPage(query, limit, offset, WidgetSearchFilters(kind, exchange))
                    },
                )
                if (generation == searchGeneration) {
                    val knownKeys = results.markets.mapTo(hashSetOf()) { it.key }
                    results = results.copy(
                        markets = results.markets + retriedPage.markets.filter { it.key !in knownKeys },
                        nextOffset = retriedPage.nextOffset,
                    )
                    failedOffset = null
                    hasMore = retriedPage.markets.size == SEARCH_PAGE_SIZE
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == searchGeneration) {
                    failedOffset = retryOffset
                    searchFailed = true
                    hasMore = false
                }
            } finally {
                if (generation == searchGeneration) loadingMore = false
            }
        } else {
            failedOffset = null
            results = ScopedResults(query = requestedQuery, filters = filters)
            searchLoading = true
            loadingMore = false
            hasMore = true
            searchFailed = false
            // The empty state has no LazyColumn to lay out until this first read finishes.
            resultsListState.requestScrollToItem(0)

            try {
                val firstPage = WidgetSearch.page(
                    text = requestedQuery,
                    filters = filters,
                    limit = SEARCH_PAGE_SIZE,
                    offset = 0,
                    searchPage = { query, limit, offset, kind, exchange ->
                        searchPage(query, limit, offset, WidgetSearchFilters(kind, exchange))
                    },
                )
                if (generation != searchGeneration) return@LaunchedEffect
                results = firstPage
                hasMore = firstPage.markets.size == SEARCH_PAGE_SIZE
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == searchGeneration) {
                    failedOffset = 0
                    searchFailed = true
                    hasMore = false
                }
            } finally {
                if (generation == searchGeneration) searchLoading = false
            }
        }

    }

    // Keep the scroll watcher alive when a cache is empty, so the first refreshed page can still
    // start pagination as soon as it becomes visible.
    LaunchedEffect(searchText, filters, searchGeneration) {
        val requestedQuery = searchText.trim()
        val requestedFilters = filters
        val generation = searchGeneration
        snapshotFlow {
            ScrollRequestState(
                lastVisibleIndex = resultsListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1,
                loadingMore = loadingMore,
                hasMore = hasMore,
                resultCount = results.markets.size,
                nextOffset = results.nextOffset,
                query = results.query,
                filters = results.filters,
            )
        }
            .distinctUntilChanged()
            .collect { state ->
                if (generation != searchGeneration || state.query != requestedQuery || state.filters != requestedFilters ||
                    state.loadingMore || !state.hasMore || state.resultCount == 0 ||
                    state.lastVisibleIndex < state.resultCount - 1 - SEARCH_PREFETCH_THRESHOLD
                ) return@collect

                loadingMore = true
                searchFailed = false
                try {
                    val nextPage = WidgetSearch.page(
                        text = requestedQuery,
                        filters = requestedFilters,
                        limit = SEARCH_PAGE_SIZE,
                        offset = state.nextOffset,
                        searchPage = { query, limit, offset, kind, exchange ->
                            searchPage(query, limit, offset, WidgetSearchFilters(kind, exchange))
                        },
                    )
                    if (generation == searchGeneration) {
                        val knownKeys = results.markets.mapTo(hashSetOf()) { it.key }
                        results = results.copy(
                            markets = results.markets + nextPage.markets.filter { it.key !in knownKeys },
                            nextOffset = nextPage.nextOffset,
                        )
                        failedOffset = null
                        hasMore = nextPage.markets.size == SEARCH_PAGE_SIZE
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (generation == searchGeneration) {
                        failedOffset = state.nextOffset
                        searchFailed = true
                        hasMore = false
                    }
                } finally {
                    if (generation == searchGeneration) loadingMore = false
                }
            }
    }

    // Refreshing the exchange catalogue can change ordering while this screen is open. Re-read
    // the rows already displayed, but keep the LazyColumn state and stable market keys in place.
    LaunchedEffect(loading) {
        if (loading) return@LaunchedEffect
        snapshotFlow { searchLoading || loadingMore }.first { !it }

        val requestedQuery = searchText.trim()
        val requestedFilters = filters
        val generation = searchGeneration
        if (results.query != requestedQuery || results.filters != requestedFilters) return@LaunchedEffect

        val oldHasMore = hasMore
        loadingMore = true
        try {
            val refreshed = WidgetSearch.refreshVisible(
                text = requestedQuery,
                filters = requestedFilters,
                visibleCount = results.markets.size,
                firstPageSize = SEARCH_PAGE_SIZE,
                searchPage = { query, limit, offset, kind, exchange ->
                    searchPage(query, limit, offset, WidgetSearchFilters(kind, exchange))
                },
            )
            if (generation == searchGeneration && results.query == requestedQuery && results.filters == requestedFilters) {
                results = refreshed.results
                hasMore = refreshed.hasMore
                failedOffset = null
                searchFailed = false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the existing rows and pagination state. The next scroll can still request its
            // page, and the footer remains available if that read also needs a retry.
            if (generation == searchGeneration) {
                failedOffset = 0
                searchFailed = true
                hasMore = oldHasMore
            }
        } finally {
            if (generation == searchGeneration) loadingMore = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TW.NavSurface)
            .navigationBarsPadding()
            .background(TW.Background)
            .safeDrawingPadding()
            .imePadding(),
    ) {
        Text(
            text = stringResource(R.string.widget_config_title),
            style = TWType.title,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        )

        // While a pair is being searched the preview gives its room to the results: with the
        // keyboard up they would otherwise get less than a row on a short screen. Picking a result
        // clears the query, so the preview returns showing that pair.
        val showAppearance = selected != null && query.isBlank() && !filters.isFiltered && !searchActive
        if (showAppearance) {
            WidgetPreview(
                key = selected,
                data = preview,
                backgroundArgb = background,
                alpha = alpha,
                showSparkline = showSparkline,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            Spacer(Modifier.height(12.dp))
        }

        SearchField(
            state = queryState,
            hint = stringResource(R.string.widget_config_search_hint),
            onFocusChange = { if (it) searchActive = true },
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        WidgetMarketFilterRow(
            kind = instrumentKind,
            source = source,
            tradFi = tradFi,
            onKindSelected = { instrumentKind = it },
            onSourceSelected = { source = it },
            onTradFiSelected = { tradFi = it },
        )

        val current = results.filters == filters && searchText == query.trim()
        // Quick-add chips only make sense as a starting point; once the user types they are noise.
        if (query.isBlank() && !filters.isFiltered) {
            PopularPairsRow(
                pairs = popularPairs,
                onPairClick = { pair -> queryState.setTextAndPlaceCursorAtEnd(pair) },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (showAppearance) {
                AppearancePane(
                    daily = MarketIndex.from(selected) != null,
                    backgroundArgb = background,
                    onBackgroundChange = { background = it },
                    alpha = alpha,
                    onAlphaChange = { alpha = it },
                    showSparkline = showSparkline,
                    onShowSparklineChange = { showSparkline = it },
                )
            } else {
                ResultsPane(
                    results = if (current) results.markets else emptyList(),
                    listState = resultsListState,
                    loading = loading || searchLoading,
                    pending = !current,
                    loadingMore = current && loadingMore,
                    failed = current && searchFailed,
                    selected = selected,
                    onRetry = { retryCount++ },
                    onPick = { market ->
                        selectedKey = market.key.value
                        queryState.clearText()
                        searchActive = false
                        instrumentKind = null
                        source = null
                        tradFi = null
                    },
                )
            }
        }

        HorizontalDivider(color = TW.Outline)
        SaveBar(
            enabled = selected != null,
            onCancel = onCancel,
            onSave = {
                val key = selected
                if (key != null) {
                    onSave(WidgetConfig(key, background, alpha, showSparkline))
                }
            },
        )
    }
}

// ---- Preview -------------------------------------------------------------------------------

/**
 * The widget as it will land on the home screen, drawn 1 : 1 with the rules [widgetPlan] uses. Two
 * slots are shown — a 2 × 1 beside a taller one — not because they are different layouts (they are
 * the same picture at two scales, which is the point) but so colour, transparency and the
 * sparkline are judged at both. [data] is the pair's real cached price/change/sparkline once it is
 * known. A preview must not invent a quote, change or price history for the selected pair.
 */
@Composable
private fun WidgetPreview(
    key: MarketKey?,
    data: WidgetRenderModel?,
    backgroundArgb: Long,
    alpha: Float,
    showSparkline: Boolean,
    modifier: Modifier = Modifier,
) {
    val blended = WidgetConfig.blend(backgroundArgb, alpha)
    val live = data?.takeIf { it.hasData && it.marketKey == key }?.copy(showSparkline = showSparkline)
    val scheme = WidgetPalette.of(blended)
    val resources = LocalResources.current
    val sample = PreviewData(
        monogram = key?.exchange?.monogram,
        pair = live?.pair ?: key?.fallbackLabel ?: stringResource(R.string.widget_config_preview_pair),
        chartTitle = live?.chartTitle,
        sparkColor = Color(live?.sparkColor(scheme) ?: scheme.secondary),
        price = live?.price ?: PriceFormat.NO_VALUE,
        change = live?.change ?: PriceFormat.NO_VALUE,
        up = live?.changeUp ?: true,
        knownChange = live?.hasChange == true,
        updated = live?.detailLine { resources.getString(R.string.widget_updated_at, it) }.orEmpty(),
        points = live?.spark?.toFloatArray() ?: floatArrayOf(),
        showSparkline = live?.hasSparkline == true,
        fill = Color(blended),
        // The contrast-aware foreground the widget itself will draw with, so the sheet shows the
        // black-on-yellow the home screen is about to get instead of the white it never gets.
        scheme = scheme,
    )
    Column(modifier) {
        val title = when {
            live == null -> R.string.widget_config_preview_missing
            showSparkline && !sample.showSparkline -> R.string.widget_config_preview_history
            else -> R.string.widget_config_preview
        }
        Text(stringResource(title), style = TWType.sectionHeader)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PreviewWidget(
                data = sample,
                slotWidthDp = PREVIEW_ROW_W_DP,
                slotHeightDp = PREVIEW_ROW_H_DP,
                modifier = Modifier.width(PREVIEW_ROW_W_DP.dp),
            )
            PreviewWidget(
                data = sample,
                slotWidthDp = PREVIEW_TALL_W_DP,
                slotHeightDp = PREVIEW_TALL_H_DP,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Everything both preview shapes draw, so the two composables stay signature-free. */
private class PreviewData(
    val monogram: String?,
    val pair: String,
    val chartTitle: String?,
    val sparkColor: Color,
    val price: String,
    val change: String,
    val up: Boolean,
    val knownChange: Boolean,
    val updated: String,
    val points: FloatArray,
    val showSparkline: Boolean,
    val fill: Color,
    val scheme: WidgetScheme,
) {
    val primary = Color(scheme.primary)
    val tertiary = Color(scheme.tertiary)
    val badge = Color(scheme.badge)
    val trend = if (!knownChange) primary else Color(if (up) scheme.up else scheme.down)
}

/**
 * One preview slot, run through exactly the same [widgetPlan] the launcher's widget runs through,
 * so what the sheet shows is what lands: same padding, same scale, same three bands.
 */
/**
 * The exchange badge, drawn with the fractions [ExchangeBadgeRenderer] rasterises for the widget,
 * so the sheet and the home screen agree down to the corner radius.
 */
@Composable
private fun PreviewBadge(monogram: String, sideDp: Float, tint: Color) {
    Box(
        modifier = Modifier
            .size(sideDp.dp)
            .border(
                width = ExchangeBadgeRenderer.BORDER_DP.dp,
                color = tint,
                shape = RoundedCornerShape((sideDp * ExchangeBadgeRenderer.CORNER_FRACTION).dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = monogram,
            style = WidgetPreviewType.exchange.copy(
                color = tint,
                fontSize = (sideDp * ExchangeBadgeRenderer.FONT_FRACTION).sp,
                lineHeight = (sideDp * ExchangeBadgeRenderer.FONT_FRACTION).sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.sp,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun PreviewWidget(
    data: PreviewData,
    slotWidthDp: Float,
    slotHeightDp: Float,
    modifier: Modifier = Modifier,
) {
    val padH = horizontalPaddingDp(slotHeightDp)
    val padV = verticalPaddingDp(slotHeightDp)
    val plan = widgetPlan(
        innerWidthDp = slotWidthDp - 2 * padH,
        innerHeightDp = slotHeightDp - 2 * padV,
        pair = data.chartTitle ?: data.pair,
        price = data.price,
        change = data.change,
        hasBadge = data.monogram != null,
        hasSparkline = data.showSparkline,
    )
    val checkerDark = TW.CheckerDark
    val checkerLight = TW.CheckerLight
    Box(
        modifier = modifier
            .height(slotHeightDp.dp)
            .clip(RoundedCornerShape(TGDimens.WIDGET_CORNER_DP.dp))
            .checkerboard(checkerDark, checkerLight)
            .background(data.fill)
            .padding(horizontal = padH.dp, vertical = padV.dp),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (plan.hasBand) data.chartTitle ?: data.pair else data.pair,
                    style = previewPair(plan.pairSp, data.primary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (plan.showBadge && data.monogram != null) {
                    Spacer(Modifier.width(plan.headerGapDp.dp))
                    PreviewBadge(data.monogram, plan.badgeDp, data.badge)
                }
            }
            if (plan.hasBand) {
                Spacer(Modifier.height(plan.bandGapDp.dp))
                PreviewSparkline(data.points, data.sparkColor, Modifier.fillMaxWidth().weight(1f))
                Spacer(Modifier.height(plan.bandGapDp.dp))
            } else {
                Spacer(Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Text(data.price, style = previewPrice(plan.priceSp, data.primary), maxLines = 1)
                Spacer(Modifier.width(plan.priceGapDp.dp))
                Spacer(Modifier.weight(1f))
                Text(data.change, style = previewChange(plan.changeSp, data.trend), maxLines = 1)
            }
            if (plan.showMeta) {
                Text(
                    text = data.updated,
                    style = previewMeta(plan.metaSp, data.tertiary),
                    maxLines = 1,
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * The 24 h shape in the preview uses only the pair's cached observations.
 * It is drawn through the same [SparklinePath] maths the widget bitmap uses, at the
 * same [sparkStrokePx] stroke and in the same [WidgetPalette] colour.
 */
@Composable
private fun PreviewSparkline(values: FloatArray, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = sparkStrokePx(density)
        val points = SparklinePath.points(values, size.width, size.height, stroke)
        if (points.isEmpty()) return@Canvas
        val line = Path()
        line.moveTo(points[0], points[1])
        for (i in 2 until points.size step 2) line.lineTo(points[i], points[i + 1])
        val area = Path().apply {
            addPath(line)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(
            path = area,
            brush = Brush.verticalGradient(
                0f to tint.copy(alpha = TGDimens.SPARK_FILL_ALPHA),
                1f to tint.copy(alpha = 0f),
            ),
        )
        drawPath(
            path = line,
            color = tint,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** Two-tone grid behind the preview, so a transparent background reads as transparent. */
private fun Modifier.checkerboard(dark: Color, light: Color): Modifier = drawBehind {
    val cell = 10.dp.toPx()
    var y = 0f
    var row = 0
    while (y < size.height) {
        var x = 0f
        var col = 0
        while (x < size.width) {
            drawRect(
                color = if ((row + col) % 2 == 0) dark else light,
                topLeft = Offset(x, y),
                size = Size(minOf(cell, size.width - x), minOf(cell, size.height - y)),
            )
            x += cell
            col++
        }
        y += cell
        row++
    }
}

// ---- Search --------------------------------------------------------------------------------

@Composable
private fun SearchField(
    state: TextFieldState,
    hint: String,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // BasicTextField exposes no label of its own, so the hint is published as the field's name for
    // TalkBack and for uiautomator (F5-4).
    val label = stringResource(R.string.widget_config_search_label)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .semantics { contentDescription = label }
            .clip(RoundedCornerShape(8.dp))
            .background(TW.ChipFill)
            .border(1.dp, TW.Outline, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (state.text.isEmpty()) {
            Text(hint, style = TWType.subtitle)
        }
        BasicTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = TWType.searchInput,
            cursorBrush = SolidColor(TW.Accent),
            modifier = Modifier.fillMaxWidth().onFocusChanged { onFocusChange(it.isFocused) },
        )
    }
}

/**
 * Quick-add chips under the search field: the top coins by market cap against USDT, the same row
 * the app's "+ Add pair" screen offers, accompanied by a clickable CoinGecko attribution.
 */
@Composable
private fun PopularPairsRow(pairs: List<String>, onPairClick: (String) -> Unit, modifier: Modifier = Modifier) {
    if (pairs.isEmpty()) return
    val uriHandler = LocalUriHandler.current
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = TGDimens.CHIP_ROW_DP.dp)
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            pairs.forEachIndexed { index, pair ->
                if (index > 0) Spacer(Modifier.width(8.dp))
                PopularPairChip(pair = pair, onClick = { onPairClick(pair) })
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.widget_powered_by_coingecko),
                style = TWType.subtitle.copy(fontSize = 11.sp, lineHeight = 13.sp, color = TW.Accent),
                maxLines = 1,
                modifier = Modifier
                    .clip(ChipShape)
                    .clickable(role = Role.Button) {
                        runCatching { uriHandler.openUri(COINGECKO_URL) }
                    }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

private const val COINGECKO_URL = "https://www.coingecko.com"

/** A chip says its pair, but not what tapping it does, so it carries the action as its name (F5-4). */
@Composable
private fun PopularPairChip(pair: String, onClick: () -> Unit) {
    val label = stringResource(R.string.widget_config_popular_chip, pair)
    Row(
        modifier = Modifier
            .heightIn(min = TGDimens.CHIP_H_DP.dp)
            .clip(ChipShape)
            .background(TW.ChipFill)
            .border(1.dp, TW.Outline, ChipShape)
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = pair, style = TWType.subtitle, maxLines = 1)
    }
}

@Composable
private fun WidgetMarketFilterRow(
    kind: InstrumentKind?,
    source: ExchangeId?,
    tradFi: TradFiGroup?,
    onKindSelected: (InstrumentKind?) -> Unit,
    onSourceSelected: (ExchangeId?) -> Unit,
    onTradFiSelected: (TradFiGroup?) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val kindLabel = stringResource(widgetKindResource(kind))
        WidgetFilterMenu(
            label = kindLabel,
            description = stringResource(R.string.widget_filter_kind, kindLabel),
            hint = stringResource(R.string.widget_filter_hint),
            options = listOf(null to stringResource(R.string.widget_kind_all)) +
                listOf(
                    InstrumentKind.SPOT to stringResource(R.string.widget_kind_spot),
                    InstrumentKind.PERPETUAL to stringResource(R.string.widget_kind_perpetual),
                    InstrumentKind.INDEX to stringResource(R.string.widget_kind_index),
                    InstrumentKind.OUTCOME to stringResource(R.string.widget_kind_outcome),
                ),
            selected = kind,
            onSelected = onKindSelected,
        )
        val sourceLabel = source?.displayName ?: stringResource(R.string.widget_source_all)
        WidgetFilterMenu(
            label = sourceLabel,
            description = stringResource(R.string.widget_filter_source, sourceLabel),
            hint = stringResource(R.string.widget_filter_hint),
            options = listOf(null to stringResource(R.string.widget_source_all)) +
                ExchangeId.entries.map { it to it.displayName },
            selected = source,
            onSelected = onSourceSelected,
        )
        val tradFiLabel = tradFi?.label ?: stringResource(R.string.widget_tradfi_all)
        WidgetFilterMenu(
            label = tradFiLabel,
            description = stringResource(R.string.widget_filter_tradfi, tradFiLabel),
            hint = stringResource(R.string.widget_filter_hint),
            options = listOf(null to stringResource(R.string.widget_markets_all)) +
                TradFiGroup.entries.map { it to it.label },
            selected = tradFi,
            onSelected = onTradFiSelected,
        )
    }
}

@Composable
private fun <T> WidgetFilterMenu(
    label: String,
    description: String,
    hint: String,
    options: List<Pair<T?, String>>,
    selected: T?,
    onSelected: (T?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val labelColor = if (selected == null) TW.TextSecondary else TW.TextPrimary
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(ChipShape)
                .background(TW.ChipFill)
                .border(1.dp, if (selected == null) TW.Outline else TW.Accent, ChipShape)
                .clickable(onClickLabel = hint, role = Role.Button) { expanded = true }
                .semantics { contentDescription = description }
                .padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Text(
                text = label,
                style = TWType.subtitle,
                color = labelColor,
                maxLines = 1,
            )
            Spacer(Modifier.width(5.dp))
            Canvas(Modifier.size(width = 10.dp, height = 6.dp)) {
                val path = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(size.width / 2f, size.height)
                    lineTo(size.width, 0f)
                }
                drawPath(
                    path = path,
                    color = labelColor,
                    style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = TW.Surface,
        ) {
            options.forEach { (value, optionLabel) ->
                DropdownMenuItem(
                    text = { Text(optionLabel) },
                    onClick = {
                        onSelected(value)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun widgetKindResource(kind: InstrumentKind?): Int = when (kind) {
    null -> R.string.widget_kind_all
    InstrumentKind.SPOT -> R.string.widget_kind_spot
    InstrumentKind.PERPETUAL -> R.string.widget_kind_perpetual
    InstrumentKind.INDEX -> R.string.widget_kind_index
    InstrumentKind.OUTCOME -> R.string.widget_kind_outcome
}

/** Filtered catalog rows; outcome sides and settlement details stay explicit in the picker. */
@Composable
private fun ResultsPane(
    results: List<Market>,
    listState: LazyListState,
    loading: Boolean,
    pending: Boolean,
    loadingMore: Boolean,
    failed: Boolean,
    selected: MarketKey?,
    onRetry: () -> Unit,
    onPick: (Market) -> Unit,
) {
    // A query/filter change whose page has not answered yet: hide rows from the old request.
    if (pending || results.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(
                    when {
                        failed -> R.string.widget_config_search_failed
                        loading || pending -> R.string.widget_config_loading
                        else -> R.string.widget_config_no_match
                    },
                ),
                style = TWType.subtitle,
            )
            if (failed) {
                Text(
                    text = stringResource(R.string.widget_config_retry),
                    style = TWType.subtitle.copy(color = TW.Accent),
                    modifier = Modifier.clickable(onClick = onRetry).padding(8.dp),
                )
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        items(results, key = { it.key.value }) { market ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPick(market) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = market.exchange.displayName.uppercase(Locale.ROOT),
                        style = TWType.exchange,
                        maxLines = 1,
                    )
                    Text(
                        text = market.compactDisplayLabel(),
                        style = TWType.row,
                        maxLines = if (market.instrumentKind == InstrumentKind.OUTCOME) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val details = listOfNotNull(
                        market.instrumentKind.label,
                        market.outcomeSide?.takeIf(String::isNotBlank),
                        market.unit?.takeIf(String::isNotBlank),
                    ).joinToString(" · ")
                    if (details.isNotEmpty()) {
                        Text(details, style = TWType.exchange, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val settlementDetails = listOfNotNull(
                        market.venue?.takeIf(String::isNotBlank),
                        market.expiresAt?.let { expiry ->
                            "Deadline ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(expiry))}"
                        },
                        if (!market.active) "Inactive" else null,
                    ).joinToString(" · ")
                    if (settlementDetails.isNotEmpty()) {
                        Text(settlementDetails, style = TWType.exchange, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (market.key == selected) {
                    Box(Modifier.padding(start = 8.dp).size(8.dp).clip(CircleShape).background(TW.Accent))
                }
            }
        }
        if (loadingMore) {
            item(key = LOAD_MORE_ITEM_KEY) {
                Text(
                    text = stringResource(R.string.widget_config_loading),
                    style = TWType.subtitle,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    textAlign = TextAlign.Center,
                )
            }
        } else if (failed) {
            item(key = LOAD_MORE_ITEM_KEY) {
                Text(
                    text = stringResource(R.string.widget_config_retry),
                    style = TWType.subtitle.copy(color = TW.Accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onRetry)
                        .padding(16.dp),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

// ---- Appearance ----------------------------------------------------------------------------

@Composable
private fun AppearancePane(
    daily: Boolean,
    backgroundArgb: Long,
    onBackgroundChange: (Long) -> Unit,
    alpha: Float,
    onAlphaChange: (Float) -> Unit,
    showSparkline: Boolean,
    onShowSparklineChange: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.widget_config_background), style = TWType.sectionHeader)
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(WidgetConfig.BACKGROUNDS) { argb ->
                val picked = argb == backgroundArgb
                // A bare colour circle has nothing to announce, so each swatch names itself by its
                // hex value and reports whether it is the chosen one (F5-4).
                val label = stringResource(R.string.widget_config_background_swatch, hexOf(argb))
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(argb.toInt()))
                        .border(
                            width = if (picked) 2.dp else 1.dp,
                            color = if (picked) TW.Accent else TW.Outline,
                            shape = CircleShape,
                        )
                        .semantics {
                            contentDescription = label
                            selected = picked
                        }
                        .clickable { onBackgroundChange(argb) },
                )
            }
        }

        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.widget_config_transparency),
                style = TWType.sectionHeader,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.widget_config_percent, ((1f - alpha) * 100f).toInt()),
                style = TWType.subtitle,
            )
        }
        Slider(
            value = 1f - alpha,
            onValueChange = { onAlphaChange(1f - it) },
            colors = SliderDefaults.colors(
                thumbColor = TW.Accent,
                activeTrackColor = TW.Accent,
                inactiveTrackColor = TW.Outline,
            ),
        )

        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.widget_config_sparkline), style = TWType.row)
                val note = if (daily) R.string.widget_config_daily_note else R.string.widget_config_sparkline_note
                Text(stringResource(note), style = TWType.subtitle)
            }
            Switch(
                checked = showSparkline,
                onCheckedChange = onShowSparklineChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = TW.Scrim,
                    checkedTrackColor = TW.AccentFill,
                    checkedBorderColor = TW.Accent,
                    uncheckedThumbColor = TW.TextSecondary,
                    uncheckedTrackColor = TW.ChipFill,
                    uncheckedBorderColor = TW.Outline,
                ),
            )
        }
    }
}

// ---- Save bar ------------------------------------------------------------------------------

@Composable
private fun SaveBar(enabled: Boolean, onCancel: () -> Unit, onSave: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.widget_config_cancel),
            style = TWType.row.copy(color = TW.TextSecondary),
            modifier = Modifier
                .clip(RoundedCornerShape(percent = 50))
                .clickable(onClick = onCancel)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier
                .height(TGDimens.FAB_H_DP.dp)
                .clip(RoundedCornerShape(percent = 50))
                .background(if (enabled) TW.AccentFill else TW.Outline)
                .clickable(enabled = enabled, onClick = onSave)
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.widget_config_save), style = TWType.button)
        }
    }
}

/** `#RRGGBB` of an opaque swatch, the shortest thing a screen reader can say about a colour. */
private fun hexOf(argb: Long): String = String.format(Locale.ROOT, "#%06X", argb and 0xFFFFFF)

/** The quick-add chips' pill, the shape the app's "+ Add pair" row uses. */
private val ChipShape = RoundedCornerShape(percent = 50)

private const val LOAD_MORE_ITEM_KEY = "load-more"

private const val SEARCH_DEBOUNCE_MS = 200L
private const val SEARCH_PAGE_SIZE = 60
private const val SEARCH_PREFETCH_THRESHOLD = 8

/** A 2 × 1 slot on a five-column launcher, i.e. the shape the owner actually places. */
private const val PREVIEW_ROW_W_DP = 168f
private const val PREVIEW_ROW_H_DP = 92f

/** A taller slot, where the widget earns its "Updated" line; the width is whatever is left. */
private const val PREVIEW_TALL_W_DP = 150f
private const val PREVIEW_TALL_H_DP = 150f

private data class ScrollRequestState(
    val lastVisibleIndex: Int,
    val loadingMore: Boolean,
    val hasMore: Boolean,
    val resultCount: Int,
    val nextOffset: Int,
    val query: String,
    val filters: WidgetSearchFilters,
)

/**
 * The widget's type scale, borrowed by the preview. `lineHeight` is pinned to the widget's own
 * [LINE_FACTOR] — the config sheet draws with `includeFontPadding = false` while Glance cannot —
 * so the bands land at the same heights on both sides.
 */
private fun previewPair(sp: Float, color: Color) =
    WidgetPreviewType.pair.copy(fontSize = sp.sp, lineHeight = (sp * LINE_FACTOR).sp, color = color)

private fun previewMeta(sp: Float, color: Color) =
    WidgetPreviewType.meta.copy(fontSize = sp.sp, lineHeight = (sp * LINE_FACTOR).sp, color = color)

private fun previewPrice(sp: Float, color: Color) =
    WidgetPreviewType.price.copy(fontSize = sp.sp, lineHeight = (sp * LINE_FACTOR).sp, color = color)

private fun previewChange(sp: Float, color: Color) =
    WidgetPreviewType.change.copy(fontSize = sp.sp, lineHeight = (sp * LINE_FACTOR).sp, color = color)
