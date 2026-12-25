package com.neatcode.tabgreater.ui.chart

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neatcode.tabgreater.R
import com.neatcode.tabgreater.core.model.DerivativesMetrics
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.ui.contextLabel
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.TGDimens
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.feature.chart.ChartBridge
import com.neatcode.tabgreater.feature.chart.HistoryTarget
import com.neatcode.tabgreater.feature.chart.HistoryWindow
import com.neatcode.tabgreater.feature.chart.ChartAvailability
import com.neatcode.tabgreater.feature.chart.ChartPeriods
import com.neatcode.tabgreater.feature.chart.ChartTarget
import com.neatcode.tabgreater.feature.chart.ChartView
import com.neatcode.tabgreater.feature.chart.ChartWebViewCache
import com.neatcode.tabgreater.feature.chart.DrawingAction
import com.neatcode.tabgreater.feature.chart.IndexChartSeries
import com.neatcode.tabgreater.ui.components.ExchangeGlyph
import com.neatcode.tabgreater.ui.components.TGIconButton
import com.neatcode.tabgreater.ui.components.TGTopBar
import com.neatcode.tabgreater.ui.icons.TGIcons
import com.neatcode.tabgreater.ui.search.TradFi
import com.neatcode.tabgreater.core.exchange.reference.Reference
import com.neatcode.tabgreater.ui.theme.TG
import com.neatcode.tabgreater.ui.theme.TGType
import com.neatcode.tabgreater.ui.watchlist.shrunkPrice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

private const val TAG = "ChartScreen"
private val StatsGridHeight = 44.dp
private val ToolbarHeight = 48.dp
private val FullscreenToolbarHeight = 40.dp
private val PillShape = RoundedCornerShape(percent = 50)
private val TabIndicatorShape = RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)

/** Keep the scale controls above both the time ticks and a crosshair's date. */
private val ScaleInset = 24.dp
private val PillsReserve = ScaleInset + TGDimens.CHIP_H_DP.dp + 4.dp

/** How long "Share chart" waits for the page to drop a selection or a half-placed tool. */
private const val SHARE_CLEAR_TIMEOUT_MS = 600L

/** After that, the WebView's next frame: the canvas repaints on its own frame, after Compose's. */
private const val SHARE_SETTLE_MS = 64L

/**
 * Below this window height the 44 dp statistics grid is folded into the header row.
 *
 * The rule is stated in available height rather than `orientation == LANDSCAPE` because that is
 * the actual constraint: at `h360dp` the header (56 + 44) plus the toolbar (48) leave ~210 dp for
 * the canvas, and KLineChart hands its sub-panes fixed pixel heights first, so the candle pane is
 * squeezed to nothing (emulator report F4-1). Height also covers split screen and freeform
 * windows, which an orientation check misses.
 */
private val CompactHeaderBelow = 480.dp

// At maximum text size the pair and price need their own lines on a phone.
internal fun separatePriceRow(width: Dp, fontScale: Float) = width / fontScale < 210.dp

/**
 * The chart screen (F4): header · 2 × 3 statistics grid · KLineChart canvas · toolbar.
 *
 * Nothing here scrolls vertically — the WebView owns every gesture inside its box
 *, so the layout is a fixed `Column` with the
 * canvas on `weight(1f)`.
 */
@Composable
fun ChartScreen(
    key: MarketKey,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    debuggable: Boolean = false,
) {
    val index = MarketIndex.from(key)
    if (index != null) {
        IndexScreen(index, onBack, modifier, debuggable)
        return
    }
    if (key == Reference.BroadDollar.key) {
        ReferenceScreen(Reference.BroadDollar, onBack, modifier, debuggable)
        return
    }
    if (key == Reference.BisDollar.key) {
        ReferenceScreen(Reference.BisDollar, onBack, modifier, debuggable)
        return
    }
    val viewModel: ChartViewModel = koinViewModel { parametersOf(key) }
    // Collect only structural state at the root so high-frequency live price ticks recompose
    // only the header/stats quote sub-scopes instead of ChartView and the whole screen.
    val structuralState by remember(viewModel) {
        viewModel.state.map { it.withoutLiveQuote() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = ChartUiState(key = key))
    MarketChart(viewModel, structuralState, onBack, modifier, debuggable, liveQuoteFlow = viewModel.state)
}

/** One chart host, editing session, share action and toolbar for pairs and sampled indices. */
@Composable
internal fun MarketChart(
    viewModel: ChartViewModel,
    state: ChartUiState,
    onBack: () -> Unit,
    modifier: Modifier,
    debuggable: Boolean,
    indexSeries: IndexChartSeries? = null,
    periods: List<Timeframe> = ChartPeriods.toolbarOrder,
    indexRanges: List<IndexChartSeries> = emptyList(),
    onIndexRange: (Long?) -> Unit = {},
    referenceInfo: (() -> Unit)? = null,
    liveQuoteFlow: StateFlow<ChartUiState>? = null,
    indexSummary: (@Composable (sharing: Boolean) -> Unit)? = null,
) {
    val key = state.key
    val bridge: ChartBridge = koinInject()
    val drawingState by viewModel.drawingState.collectAsStateWithLifecycle()
    val drawingCommand by viewModel.drawingCommand.collectAsStateWithLifecycle()
    val availability by bridge.availability.collectAsStateWithLifecycle()
    val autoScale by bridge.autoScale.collectAsStateWithLifecycle()
    val chartHistory by bridge.history.collectAsStateWithLifecycle()
    val perpetual = state.market?.takeIf { it.supportsDerivatives }
    var userBasis by rememberSaveable(key.value) { mutableStateOf<PriceBasis?>(null) }
    var showInterest by rememberSaveable(key.value) { mutableStateOf(false) }
    var futuresExpanded by rememberSaveable(key.value) { mutableStateOf(false) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    val defaultBasis = if (perpetual?.tradingSchedule == MarketHours.TRADFI_SESSION) {
        PriceBasis.INDEX
    } else {
        PriceBasis.LAST
    }
    val activeBasis = if (perpetual != null) (userBasis ?: defaultBasis) else PriceBasis.LAST
    val source = activeBasis.takeIf { it != PriceBasis.LAST }
    val active = state.market?.takeIf { it.active }
    var dated by remember(active?.key, source) { mutableStateOf<HistoryWindow?>(null) }
    val window = dated
    val marketReference = TradFi.entry(key)?.reference?.takeIf {
        (source == null || source == PriceBasis.INDEX) && window == null
    }
    val preferred = state.settings.timeframe
    val idle = !drawingState.drawing && drawingState.editingPoint < 0
    val timeframe = window?.target?.timeframe ?: preferred
    val archive = marketReference?.takeIf { it.supports(timeframe) }
    // Live pairs and clean official public macro archives (ECB, Fed, Treasury, EIA, BIS) all allow
    // chart image export.
    val canExport = true
    val chartTarget = window?.target ?: active?.let {
        ChartTarget(it.key, timeframe, source)
    }
    var chooseDate by remember(chartTarget) { mutableStateOf(false) }
    var request by remember(chartTarget) { mutableStateOf<HistoryRequest?>(null) }
    var missing by remember(chartTarget) { mutableStateOf<HistoryRequest?>(null) }
    val datedHeader = if (window == null) state else state.copy(
        priceText = PriceFormat.formatPrice(window.last.close,
            ((state.market?.pricePrecision ?: 2) + if (source == null) 0 else 2).coerceAtMost(12)),
        hasTrend = false,
        indicativePrice = false,
        statsFromLast = false,
    )
    // Chart candles have their own stream. Do not poll funding or OI behind a closed panel
    // unless the user has left the OI pane on the chart.
    val needsMetrics = window == null && ((futuresExpanded && !fullscreen) || showInterest)
    val metrics = if (perpetual == null || !needsMetrics) null else androidx.compose.runtime.key(key) {
        remember(viewModel, perpetual) { viewModel.futuresMetrics(perpetual) }
            .collectAsStateWithLifecycle(initialValue = DerivativesMetrics()).value
    }
    val history: List<BinanceOpenInterest>? = if (!showInterest || perpetual == null ||
        (availability as? ChartAvailability.Ready)?.target != chartTarget) null else
        androidx.compose.runtime.key(chartTarget) {
            remember(viewModel, perpetual, chartTarget, bridge) {
                val oldest = bridge.history.map { it?.first }.distinctUntilChanged()
                viewModel.openInterestHistory(perpetual, timeframe, oldest, window?.target?.before)
            }.collectAsStateWithLifecycle(initialValue = null).value
        }
    val interest = remember(history, metrics?.openInterest) { interestSeries(history, metrics?.openInterest) }
    val chartAvailability = when (val current = availability) {
        is ChartAvailability.Ready -> if (current.target == chartTarget) current else ChartAvailability.Loading(chartTarget)
        is ChartAvailability.Unsupported -> if (current.target == chartTarget) current else ChartAvailability.Loading(chartTarget)
        is ChartAvailability.Unavailable -> if (current.target == chartTarget) current else ChartAvailability.Loading(chartTarget)
        is ChartAvailability.Loading -> if (current.target == chartTarget) current else ChartAvailability.Loading(chartTarget)
    }
    val chartReady = chartAvailability is ChartAvailability.Ready && chartTarget != null
    val context = LocalContext.current
    val resources = LocalResources.current

    // A one-shot trigger, deliberately not saveable: restoring it would re-run an autoscale.
    var autoScaleTick by remember { mutableIntStateOf(0) }
    var historyTarget by remember(chartTarget) { mutableStateOf<HistoryTarget?>(null) }
    var showLoadingHistory by remember(chartTarget) { mutableStateOf(false) }
    LaunchedEffect(chartTarget, chartHistory?.loading) {
        if (chartHistory?.loading == true) {
            delay(350)
            showLoadingHistory = true
        } else showLoadingHistory = false
    }
    var sheet by remember { mutableStateOf<ChartSheet?>(null) }
    var confirmDeleteDrawings by remember { mutableStateOf(false) }
    val repeatTool = { viewModel.issue(DrawingAction.StartTool(state.settings.lastTool, state.settings.precisionDrawing)) }
    // The annotation whose text dialog was already answered: the page clears `needsTextId` a
    // round trip later, and the dialog must not flash up again in between.
    var answeredTextId by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(window, history?.isEmpty(), showInterest) {
        if (window != null && showInterest && history?.isEmpty() == true) {
            snackbarHostState.showSnackbar(resources.getString(R.string.chart_interest_unavailable))
        }
    }
    val canChooseDate = indexSeries == null && timeframe.millis < Timeframe.D1.millis
    val selectTimeframe: (Timeframe) -> Unit = { next ->
        val before = window?.target?.before
        when {
            next == timeframe -> Unit
            before != null && next.millis < Timeframe.D1.millis -> {
                if (idle) request = HistoryRequest(before, next)
            }
            else -> {
                request = null
                dated = null
                if (next != state.settings.timeframe) viewModel.setTimeframe(next)
            }
        }
    }
    if (chooseDate) {
        HistoryDateDialog(
            initial = chartHistory?.last ?: System.currentTimeMillis(),
            onDismiss = { chooseDate = false },
            onOpen = { chooseDate = false; request = HistoryRequest(it, timeframe) },
        )
    }
    val download = remember(chartTarget, request) { HistoryDownload() }
    if (request != null) download.Prompt { request = null }
    LaunchedEffect(chartTarget, request, idle) {
        val query = request ?: return@LaunchedEffect
        missing = null
        val market = state.market
        if (!idle || market == null || chartTarget == null || !canChooseDate) {
            request = null
            return@LaunchedEffect
        }
        val loaded = try {
            bridge.loadWindow(market, chartTarget, query.before, download, query.frame)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            request = null
            scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.chart_history_unavailable)) }
            return@LaunchedEffect
        }
        if (loaded == null) {
            missing = query
        } else {
            futuresExpanded = false
            dated = loaded
            if (query.frame != timeframe) viewModel.setTimeframe(query.frame)
        }
        request = null
    }
    LaunchedEffect(chartTarget, missing, request, idle, chooseDate) {
        val failed = missing ?: return@LaunchedEffect
        if (!idle || request != null || chooseDate) {
            missing = null
            return@LaunchedEffect
        }
        val retry = failed.coarser()?.takeUnless { it.before == window?.target?.before && it.frame == timeframe }
        val date = historyDate.format(Instant.ofEpochMilli(failed.before - 1))
        val answer = snackbarHostState.showSnackbar(
            resources.getString(R.string.chart_history_empty, failed.frame.label, date),
            actionLabel = retry?.let { resources.getString(R.string.chart_history_try, it.frame.label) },
            duration = androidx.compose.material3.SnackbarDuration.Short,
        )
        missing = null
        if (answer == androidx.compose.material3.SnackbarResult.ActionPerformed) request = retry
    }
    LaunchedEffect(chartTarget, chartHistory?.earlierEnd) {
        val older = chartHistory?.earlierEnd ?: return@LaunchedEffect
        if (!canChooseDate || !chartReady) return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            resources.getString(R.string.chart_history_available),
            actionLabel = resources.getString(R.string.chart_history_show),
            duration = androidx.compose.material3.SnackbarDuration.Short,
        )
        if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) request = HistoryRequest(older, timeframe)
    }
    // Keep portrait scroll separate from a wider toolbar that can show all periods.
    val chipScroll = rememberLazyListState()
    val fullscreenScroll = rememberLazyListState()
    // Window-pixel bounds of what "Share chart" captures. A plain holder, not snapshot state:
    // only the click handler reads it, so nothing should recompose when layout moves it.
    val captureBounds = remember { arrayOfNulls<androidx.compose.ui.geometry.Rect>(1) }
    var sharing by remember { mutableStateOf(false) }
    val activity = LocalActivity.current
    val density = LocalDensity.current
    val shareFailed = stringResource(R.string.chart_share_failed)
    val shareBackground = TG.NavSurface.toArgb()
    val shareTextColor = TG.TextSecondary.toArgb()
    // When the header is part of the picture (compact layout) its status-bar inset is not.
    val statusBarPx = WindowInsets.statusBars.getTop(density)

    // Keep only the prepared image's name if Android recreates the activity during Save As.
    var pendingImage by rememberSaveable { mutableStateOf<String?>(null) }
    val saveDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ChartShare.MIME)) { uri ->
        val name = pendingImage
        pendingImage = null
        if (uri != null && name != null) scope.launch {
            val message = try {
                ChartShare.saveToDocument(context, name, uri)
                R.string.chart_saved_document
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "chart document write failed", e)
                R.string.chart_save_failed
            }
            snackbarHostState.showSnackbar(resources.getString(message))
        }
    }

    fun exportChart(action: ChartImageAction) {
        if (sharing || !chartReady || !canExport) return
        val bounds = captureBounds[0]
        val host = activity
        if (bounds == null || host == null) {
            scope.launch { snackbarHostState.showSnackbar(shareFailed) }
            return
        }
        // In fullscreen the toolbar floats over the bottom of the canvas box: leave it out.
        val toolbarPx = if (fullscreen) with(density) { FullscreenToolbarHeight.roundToPx() } else 0
        val rect = android.graphics.Rect(
            bounds.left.toInt(),
            maxOf(bounds.top.toInt(), statusBarPx),
            bounds.right.toInt(),
            bounds.bottom.toInt() - toolbarPx,
        )
        sharing = true
        scope.launch {
            var failure = shareFailed
            try {
                // The picture is the chart, not the editing session: no selection handles, no
                // half-placed tool, no strip (it is hidden while `sharing`). The page confirms
                // through drawingState; then one Compose frame drops the strip and the WebView
                // gets a frame of its own to repaint the canvas.
                if (viewModel.drawingState.value.busy) {
                    viewModel.issue(DrawingAction.ClearFocus)
                    withTimeoutOrNull(SHARE_CLEAR_TIMEOUT_MS) { viewModel.drawingState.first { !it.busy } }
                }
                withFrameNanos { }
                withFrameNanos { }
                delay(SHARE_SETTLE_MS)
                val image = ChartShare.prepare(
                    host, rect, state.key, timeframe,
                    footerBackground = shareBackground,
                    footerTextColor = shareTextColor,
                    marketLabel = state.pair,
                    fullscreenIndexThrough = if (fullscreen) indexSeries?.lastSampleMs else null,
                )
                when (action) {
                    ChartImageAction.SHARE -> {
                        failure = resources.getString(R.string.chart_send_failed)
                        host.startActivity(ChartShare.shareIntent(host, image))
                    }
                    ChartImageAction.SAVE -> {
                        failure = resources.getString(R.string.chart_save_failed)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ChartShare.saveToGallery(host, image)
                            val message = resources.getString(R.string.chart_saved_gallery, ChartShare.galleryFolder(host))
                            scope.launch { snackbarHostState.showSnackbar(message) }
                        } else {
                            pendingImage = image.name
                            saveDocument.launch(image.name)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingImage = null
                Log.w(TAG, "chart image export failed", e)
                scope.launch { snackbarHostState.showSnackbar(failure) }
            } finally {
                sharing = false
            }
        }
    }

    FullscreenEffect(fullscreen)
    BackHandler(enabled = window != null || request != null) {
        if (request != null) request = null else dated = null
    }
    val leaveChart: () -> Unit = {
        when {
            window != null -> dated = null
            else -> onBack()
        }
    }
    BackHandler(enabled = fullscreen) { fullscreen = false }
    // Composed after the fullscreen handler so it wins: Back first drops the tool being placed or
    // the selection, and only then leaves fullscreen or the screen.
    BackHandler(enabled = chartReady && (drawingState.drawing || drawingState.selectedId != null)) {
        viewModel.issue(
            when {
                drawingState.editingPoint >= 0 -> DrawingAction.CancelPointEdit
                drawingState.drawing -> DrawingAction.Cancel
                else -> DrawingAction.Deselect
            },
        )
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event -> snackbarHostState.showSnackbar(context.describe(event)) }
    }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(TG.Background),
    ) {
        val compactHeader = indexSeries == null && maxHeight < CompactHeaderBelow
        val headerWidth = maxWidth
        val scalesInSummary = indexSummary != null && !fullscreen
        val scalesInToolbar = indexSeries != null && fullscreen && headerWidth >= 500.dp
        val scales: @Composable (Modifier) -> Unit = { placement ->
            ScalePills(
                logScale = state.settings.logScale,
                autoScale = autoScale,
                onToggleLog = { viewModel.setLogScale(!state.settings.logScale) },
                onAuto = { autoScaleTick++ },
                enabled = chartReady,
                modifier = placement,
            )
        }
        val splitPrice = indexSeries == null && !compactHeader && separatePriceRow(headerWidth, density.fontScale)
        // On very short screens an expanded grid would take almost the whole candle pane.
        val sheetForFutures = splitPrice || compactHeader && (headerWidth < 540.dp ||
            maxHeight - with(density) { statusBarPx.toDp() } < 300.dp || density.fontScale > 1.1f)
        val futuresControl: (@Composable () -> Unit)? = if (perpetual == null) null else {
            { FuturesDisclosure(activeBasis, futuresExpanded) { futuresExpanded = !futuresExpanded } }
        }

        Column(Modifier.fillMaxSize()) {
            // The app bar row stays out of the shared picture — a back arrow and a ★ belong to
            // the screen — unless the statistics have been folded into it (compact header).
            if (!fullscreen && !compactHeader) {
                if (window != null) {
                    ChartHeader(
                        state = datedHeader,
                        compactStats = false,
                        showPrice = !splitPrice,
                        onBack = leaveChart,
                        onToggleStar = viewModel::toggleStar,
                        referenceInfo = referenceInfo,
                    )
                } else {
                    LiveQuoteScope(liveQuoteFlow, state) { liveState ->
                        ChartHeader(
                            state = liveState,
                            compactStats = false,
                            showPrice = !splitPrice,
                            onBack = leaveChart,
                            onToggleStar = viewModel::toggleStar,
                            referenceInfo = referenceInfo,
                        )
                    }
                }
            }
            // Statistics + canvas: the region "Share chart" captures.
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onGloballyPositioned { captureBounds[0] = it.boundsInWindow() },
            ) {
                if (!fullscreen) {
                    if (window != null) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            val label = stringResource(R.string.chart_history_through,
                                historyDate.format(Instant.ofEpochMilli(window.last.timestamp)))
                            if (sharing) {
                                Text(label, style = TGType.subLabel, modifier = Modifier.padding(vertical = 8.dp))
                            } else {
                                TextButton(onClick = { chooseDate = true }, modifier = Modifier.weight(1f),
                                    enabled = idle && request == null) {
                                    Text(label, color = TG.Warning, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (perpetual != null) {
                                    val description = stringResource(R.string.chart_interest_toggle)
                                    TextButton(
                                        onClick = { showInterest = !showInterest }, enabled = idle,
                                        modifier = Modifier.semantics {
                                            contentDescription = description
                                            selected = showInterest
                                        },
                                    ) {
                                        Text(stringResource(R.string.chart_oi_short),
                                            color = if (showInterest) TG.Accent else TG.TextSecondary)
                                    }
                                }
                                TextButton(onClick = { dated = null }, enabled = idle) {
                                    Text(stringResource(R.string.chart_history_latest))
                                }
                            }
                        }
                    } else if (indexSummary != null) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { indexSummary(sharing) }
                            if (scalesInSummary && !sharing) scales(Modifier.padding(end = 12.dp))
                        }
                    } else if (compactHeader) {
                        LiveQuoteScope(liveQuoteFlow, state) { liveState ->
                            ChartHeader(
                                state = liveState,
                                compactStats = true,
                                onBack = leaveChart,
                                onToggleStar = viewModel::toggleStar,
                                futuresControl = futuresControl,
                                showExtremes = headerWidth / density.fontScale >= 580.dp,
                                showChange = headerWidth / density.fontScale >= 410.dp,
                            )
                        }
                    } else {
                        state.market?.takeIf { it.exchange == ExchangeId.HYPERLIQUID }?.let { market ->
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                                if (market.instrumentKind == InstrumentKind.OUTCOME) {
                                    Text(state.pair, style = TGType.pair, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                }
                                Text(market.contextLabel(), style = TGType.subLabel)
                            }
                        }
                        LiveQuoteScope(liveQuoteFlow, state) { liveState ->
                            ChartStats(liveState, splitPrice, futuresControl)
                        }
                    }
                    if (futuresExpanded && perpetual != null && metrics != null) {
                        LiveQuoteScope(liveQuoteFlow, state) { liveState ->
                            FuturesPanel(
                                market = perpetual, last = liveState.lastPriceText, metrics = metrics, timeframe = timeframe,
                                selected = activeBasis, onSelect = { userBasis = it },
                                interest = showInterest, historyLoaded = history?.isNotEmpty(),
                                onInterest = { showInterest = it }, compact = compactHeader && !sheetForFutures,
                                dismissSheet = if (sheetForFutures) ({ futuresExpanded = false }) else null,
                            )
                        }
                    }
                }
                if (!fullscreen) {
                    if (archive != null && !sharing && chartReady) {
                        ArchiveCaption(archive, chartHistory, state.exchangeLabel) {
                            if (idle) ChartWebViewCache.manualRetry(bridge)
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = TG.Outline)
                }

                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val canvasHeight = maxHeight
                    val market = state.market
                    val activeIndicators = remember(state.settings.indicators, source) {
                        state.settings.indicators.filter { source == null || !it.requiresTrades }
                    }
                    if (market != null && market.active) {
                        ChartView(
                            market = market,
                            timeframe = timeframe,
                            indexSeries = indexSeries,
                            indicators = activeIndicators,
                            priceSource = source,
                            interest = interest,
                            candleType = state.settings.candleType,
                            logScale = state.settings.logScale,
                            autoScaleTick = autoScaleTick,
                            historyTarget = historyTarget,
                            window = window,
                            onHistoryHandled = { historyTarget = null },
                            bridge = bridge,
                            // A reused WebView can still contain the outgoing target between
                            // composition and setMarket. Reveal only after JS adopts this data.
                            modifier = Modifier.fillMaxSize()
                                .padding(bottom = if (fullscreen) FullscreenToolbarHeight else 0.dp)
                                .alpha(if (chartReady) 1f else 0f),
                            magnetMode = state.settings.magnetMode,
                            drawingsVisible = state.settings.drawingsVisible,
                            drawingCommand = drawingCommand,
                            onDrawingCommandHandled = viewModel::onDrawingCommandHandled,
                            debuggable = debuggable,
                        )
                        if (!chartReady) {
                            ChartAvailabilityPanel(
                                state = chartAvailability,
                                onRetry = {
                                    com.neatcode.tabgreater.core.exchange.ExchangeRequests.retry(market.key.exchange)
                                    ChartWebViewCache.manualRetry(bridge)
                                },
                                modifier = Modifier.align(Alignment.Center)
                                    .padding(bottom = if (fullscreen) FullscreenToolbarHeight else 0.dp),
                            )
                        }
                    } else if (state.unavailable) {
                        Text(
                            text = stringResource(R.string.chart_unavailable, state.pair),
                            style = TGType.body,
                            modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        )
                    }

                    // Bottom-left of the candle pane's plot: clear of every legend, of the price
                    // and time labels and of the scale pills (see stripSlot). Never in a share.
                    if (!sharing) {
                        DrawingStrip(
                            state = drawingState,
                            immersive = fullscreen,
                            onAction = viewModel::issue,
                            onCancel = { viewModel.issue(DrawingAction.Cancel) },
                            onToggleLock = { viewModel.issue(DrawingAction.ToggleSelectedLock) },
                            onDelete = { viewModel.issue(DrawingAction.RemoveSelected) },
                            canvasHeight = canvasHeight,
                            bottomReserve = when {
                                scalesInToolbar -> FullscreenToolbarHeight + ScaleInset
                                fullscreen -> FullscreenToolbarHeight + PillsReserve
                                scalesInSummary -> ScaleInset
                                else -> PillsReserve
                            },
                            enabled = chartReady,
                            modifier = Modifier.align(Alignment.TopStart),
                        )
                    }

                    if ((showLoadingHistory || request != null) && chartReady && !sharing && !drawingState.busy) {
                        Text(
                            stringResource(R.string.chart_loading_history),
                            style = TGType.toolbarChip, color = TG.TextPrimary, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.BottomStart)
                                .padding(start = 8.dp, end = if (scalesInSummary || scalesInToolbar) 8.dp else 132.dp,
                                    bottom = if (fullscreen) FullscreenToolbarHeight + ScaleInset else ScaleInset)
                                .background(TG.NavSurface, PillShape).padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    if (!scalesInSummary && !scalesInToolbar && !sharing) {
                        scales(Modifier.align(Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = if (fullscreen) FullscreenToolbarHeight + ScaleInset else ScaleInset))
                    }

                    if (fullscreen) {
                        ChartToolbar(
                            timeframe = timeframe,
                            periods = periods,
                            snapshots = indexSeries?.snapshots == true,
                            chartReady = chartReady,
                            timeframeEnabled = chartReady,
                            fullscreen = true,
                            height = FullscreenToolbarHeight,
                            scales = scales.takeIf { scalesInToolbar },
                            chipScroll = fullscreenScroll,
                            onTimeframe = selectTimeframe,
                            onShare = if (!canExport) null else ({ if (!sharing) sheet = ChartSheet.IMAGE }),
                            onDraw = { sheet = ChartSheet.DRAWING },
                            onRepeatTool = repeatTool,
                            drawingsHidden = !state.settings.drawingsVisible,
                            onCandleType = { sheet = ChartSheet.CANDLE_TYPE },
                            onIndicators = { sheet = ChartSheet.INDICATORS },
                            onFullscreen = { fullscreen = false },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }

                    // The host lives inside the canvas box, so the message floats just above the
                    // toolbar in both layouts instead of covering it.
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .alpha(if (sharing) 0f else 1f)
                            .align(Alignment.BottomCenter)
                            .padding(bottom = if (fullscreen) FullscreenToolbarHeight else 0.dp),
                    ) { data ->
                        Snackbar(
                            snackbarData = data,
                            containerColor = TG.Surface,
                            contentColor = TG.TextPrimary,
                            actionColor = TG.Accent,
                        )
                    }
                }
            }

            if (!fullscreen) {
                ChartToolbar(
                    timeframe = timeframe,
                    periods = periods,
                    snapshots = indexSeries?.snapshots == true,
                    chartReady = chartReady,
                    timeframeEnabled = chartReady,
                    fullscreen = false,
                    height = ToolbarHeight,
                    chipScroll = chipScroll,
                    onTimeframe = selectTimeframe,
                    onShare = if (!canExport) null else ({ if (!sharing) sheet = ChartSheet.IMAGE }),
                    onDraw = { sheet = ChartSheet.DRAWING },
                    onRepeatTool = repeatTool,
                    drawingsHidden = !state.settings.drawingsVisible,
                    onCandleType = { sheet = ChartSheet.CANDLE_TYPE },
                    onIndicators = { sheet = ChartSheet.INDICATORS },
                    onFullscreen = { fullscreen = true },
                )
            }
        }
    }

    ChartSheets(
        sheet = sheet,
        state = if (state.settings.timeframe == timeframe) state else state.copy(settings = state.settings.copy(timeframe = timeframe)),
        onDismiss = { sheet = null },
        onCandleType = viewModel::setCandleType,
        history = chartHistory,
        onChooseDate = if (canChooseDate) ({ chooseDate = true }) else null,
        onOpenArchive = { request = HistoryRequest(it, timeframe) },
        onHistory = {
            if (it == HistoryTarget.LATEST && window != null) {
                dated = null
            } else if (it == HistoryTarget.LATEST && indexSeries != null && indexRanges.firstOrNull() !== indexSeries) {
                onIndexRange(null)
            } else historyTarget = it
        },
        indexRanges = indexRanges,
        onIndexRange = onIndexRange,
        onImageAction = ::exportChart,
        onToggleIndicator = viewModel::toggleIndicator,
        tradeCandles = source == null,
        indexSeries = indexSeries,
        drawingState = drawingState,
        onPickTool = { name -> viewModel.issue(DrawingAction.StartTool(name, state.settings.precisionDrawing)) },
        onFavorite = viewModel::toggleFavorite,
        onPrecision = viewModel::setPrecisionDrawing,
        onDrawingAction = viewModel::issue,
        onMagnetMode = viewModel::setMagnetMode,
        onDrawingsVisible = viewModel::setDrawingsVisible,
        onDeleteAllDrawings = { confirmDeleteDrawings = true },
        enabled = chartReady,
        immersive = fullscreen,
    )

    val textId = drawingState.needsTextId
    if (chartReady && textId != null && textId != answeredTextId) {
        DrawingTextDialog(
            tool = drawingState.needsTextTool,
            onConfirm = { text ->
                answeredTextId = textId
                viewModel.issue(DrawingAction.SetText(textId, text))
            },
            onCancel = {
                answeredTextId = textId
                viewModel.issue(DrawingAction.RemoveDrawing(textId))
            },
            immersive = fullscreen,
        )
    }

    if (confirmDeleteDrawings) {
        DeleteAllDrawingsDialog(
            market = "${state.key.exchange.displayName} ${state.pair}",
            enabled = chartReady,
            onConfirm = {
                confirmDeleteDrawings = false
                viewModel.issue(DrawingAction.ClearAll)
            },
            onDismiss = { confirmDeleteDrawings = false },
            immersive = fullscreen,
        )
    }
}

@Composable
internal fun ChartAvailabilityPanel(
    state: ChartAvailability,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val failure = state as? ChartAvailability.Unavailable
    val limited = failure?.failureKind == ExchangeFailureKind.RATE_LIMITED ||
        failure?.failureKind == ExchangeFailureKind.DEFERRED
    val paused = failure?.failureKind == ExchangeFailureKind.MARKET_PAUSED
    val automaticRetryAt = failure?.automaticRetryAtElapsed
    val deadline = remember(failure) {
        when {
            failure == null -> 0L
            automaticRetryAt != null -> automaticRetryAt
            limited || paused -> SystemClock.elapsedRealtime() + failure.retryAfterMs
            else -> 0L
        }
    }
    fun secondsLeft() = ((deadline - SystemClock.elapsedRealtime() + 999) / 1_000).coerceAtLeast(0).toInt()
    var seconds by remember(deadline) { mutableIntStateOf(secondsLeft()) }
    LaunchedEffect(deadline) {
        while (seconds > 0) {
            delay(1_000)
            seconds = secondsLeft()
        }
    }
    val messageRes = when (state) {
        is ChartAvailability.Loading -> R.string.chart_loading
        is ChartAvailability.Ready -> return
        is ChartAvailability.Unsupported -> R.string.chart_renderer_unsupported
        is ChartAvailability.Unavailable -> when (state.failureKind) {
            ExchangeFailureKind.RATE_LIMITED, ExchangeFailureKind.DEFERRED -> R.string.chart_data_rate_limited
            ExchangeFailureKind.MARKET_PAUSED -> R.string.price_status_issue_paused
            ExchangeFailureKind.INVALID_MARKET -> R.string.chart_data_market_unavailable
            null -> R.string.chart_renderer_unavailable
            else -> R.string.chart_data_unavailable
        }
    }
    Surface(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 480.dp),
        shape = RoundedCornerShape(12.dp),
        color = TG.NavSurface,
        contentColor = TG.TextPrimary,
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val message = when {
                automaticRetryAt != null && !limited -> stringResource(R.string.chart_data_auto_retry)
                else -> stringResource(messageRes)
            }
            Text(message, style = TGType.body)
            if (failure != null && automaticRetryAt == null && seconds == 0) {
                TextButton(onClick = onRetry) {
                    Text(text = stringResource(R.string.chart_retry), color = TG.Accent)
                }
            }
        }
    }
}

/** The snackbar text for a one-shot [ChartEvent]. */
internal fun Context.describe(event: ChartEvent): String = when (event) {
    is ChartEvent.WatchlistFull -> getString(R.string.chart_star_list_full, event.limit)
    ChartEvent.WatchlistUpdateFailed -> getString(R.string.chart_star_update_failed)
}

/**
 * Locks the activity to landscape and hides the system bars while [fullscreen] is on, and puts
 * both back when it goes off or the screen is left.
 *
 * `MainActivity` declares `configChanges`, so the orientation lock no longer recreates the
 * activity — the WebView keeps its chart and only `tg.resize()` fires.
 */
@Composable
internal fun FullscreenEffect(fullscreen: Boolean) {
    val activity = LocalActivity.current
    val view = LocalView.current
    val windowInfo = LocalWindowInfo.current
    var restorePortrait by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(activity, fullscreen) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (fullscreen) {
            restorePortrait = windowInfo.containerSize.run { height > width }
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (restorePortrait) {
                // Starting the inset animation at the landscape height can leave Android's
                // gesture bar over the plot. Wait for the new window and its first frame.
                // Rotation can be declined, e.g. if the user now holds the phone sideways.
                withTimeoutOrNull(500L) {
                    snapshotFlow { windowInfo.containerSize }.first { it.height > it.width }
                    withFrameNanos { }
                }
                restorePortrait = false
            }
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Hiding the bars once per state change is not enough: any window that takes focus away
    // (a bottom sheet, the recents switcher, a system dialog) leaves them shown when focus comes
    // back, so re-assert the immersive state on every focus gain while fullscreen is on.
    DisposableEffect(view, activity, fullscreen) {
        val window = activity?.window
        if (!fullscreen || window == null) return@DisposableEffect onDispose { }
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (!hasFocus) return@OnWindowFocusChangeListener
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose { view.viewTreeObserver.removeOnWindowFocusChangeListener(listener) }
    }

    DisposableEffect(activity) {
        onDispose {
            val window = activity?.window ?: return@onDispose
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

/**
 * Back · exchange + pair · last price with its trend caret · ★.
 *
 * With [compactStats] the 24 h change and the High/Low pair move in here on one line, because the
 * separate grid would leave the canvas too short to draw a candle pane (F4-1).
 */
@Composable
internal fun ChartHeader(
    state: ChartUiState,
    compactStats: Boolean,
    onBack: () -> Unit,
    onToggleStar: () -> Unit,
    futuresControl: (@Composable () -> Unit)? = null,
    showExtremes: Boolean = true,
    showChange: Boolean = true,
    showPrice: Boolean = true,
    referenceInfo: (() -> Unit)? = null,
) {
    val trend = if (state.isUp) TG.Up else TG.Down
    val tight = !compactStats && LocalDensity.current.fontScale > 1.1f
    val actionGap = if (tight) 4.dp else 12.dp
    val barHeight = with(LocalDensity.current) {
        maxOf(TGDimens.APP_BAR_DP.dp, 11.sp.toDp() + 18.sp.toDp() + 6.dp)
    }
    TGTopBar(barHeight = barHeight) {
        TGIconButton(
            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
            contentDescription = stringResource(R.string.cd_back),
            onClick = onBack,
        )
        Spacer(Modifier.width(actionGap))
        Column(Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = state.exchangeLabel,
                    style = TGType.exchange,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (referenceInfo == null) ExchangeGlyph(state.key.exchange, size = 10.dp)
                if (state.indicativePrice) {
                    BasicText(
                        text = stringResource(R.string.chart_indicative_badge),
                        style = TGType.exchange.copy(color = TG.Accent),
                        autoSize = TextAutoSize.StepBased(8.sp, 9.sp, 0.5.sp),
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            val label = if (!compactStats && state.market?.instrumentKind == InstrumentKind.OUTCOME) {
                stringResource(R.string.market_kind_outcome)
            } else state.pair
            BasicText(
                text = label, style = TGType.pair.copy(lineHeight = 1.1.em), maxLines = 1, overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(10.sp, 15.sp, 0.5.sp),
            )
        }
        if (showPrice) {
            Spacer(Modifier.width(if (tight) 4.dp else 8.dp))
            ChartPrice(state, if (tight) Modifier.widthIn(max = 112.dp) else Modifier)
        }
        if (compactStats && showChange) {
            Spacer(Modifier.width(16.dp))
            StatCell(
                label = stringResource(if (state.statsFromLast) R.string.chart_stat_24h_last else R.string.chart_stat_24h),
                value = AnnotatedString(state.changeText),
                valueColor = if (state.hasTrend) trend else TG.TextPrimary,
            )
        }
        if (compactStats && showExtremes) {
            Spacer(Modifier.width(16.dp))
            StatCell(
                label = stringResource(R.string.chart_stat_high),
                value = shrunkPrice(state.highText, state.shrinkZeros),
            )
            Spacer(Modifier.width(16.dp))
            StatCell(
                label = stringResource(R.string.chart_stat_low),
                value = shrunkPrice(state.lowText, state.shrinkZeros),
            )
        }
        if (futuresControl != null) {
            Spacer(Modifier.width(8.dp))
            futuresControl()
        }
        Spacer(Modifier.width(actionGap))
        if (referenceInfo != null) TGIconButton(
            imageVector = Icons.Outlined.Info,
            contentDescription = stringResource(R.string.reference_about),
            onClick = referenceInfo,
        ) else TGIconButton(
            imageVector = if (state.starred) TGIcons.Star else TGIcons.StarOutline,
            contentDescription = stringResource(
                if (state.starred) R.string.cd_chart_unstar else R.string.cd_chart_star,
            ),
            onClick = onToggleStar,
            tint = if (state.starred) TG.Accent else TG.TextSecondary,
        )
    }
}

@Composable
private fun ChartPrice(state: ChartUiState, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        BasicText(
            text = shrunkPrice(state.priceText, state.shrinkZeros),
            style = TGType.chartPrice,
            modifier = Modifier.weight(1f, fill = false),
            autoSize = TextAutoSize.StepBased(11.sp, 22.sp, 0.5.sp),
            maxLines = 1,
        )
        if (state.hasTrend) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (state.isUp) TGIcons.CaretUp else TGIcons.CaretDown,
                contentDescription = null,
                tint = if (state.isUp) TG.Up else TG.Down,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

/** Keep the six trade statistics readable and the price basis visible even with details closed. */
@Composable
internal fun ChartStats(
    state: ChartUiState,
    splitPrice: Boolean = false,
    futuresControl: (@Composable () -> Unit)? = null,
) {
    if (splitPrice) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ChartPrice(state, Modifier.weight(1f))
            futuresControl?.invoke()
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val compact = futuresControl != null && !splitPrice
        val available = (maxWidth - if (compact) futuresButtonWidth() else 0.dp) / density.fontScale
        val narrow = available < 280.dp
        val twoColumns = available < 235.dp
        val shortVolume = available < 320.dp
        val gridHeight = if (compact) TGDimens.STATUS_TOUCH_DP.dp else StatsGridHeight
        val lineHeight = maxOf(gridHeight / 2, with(density) { 14.sp.toDp() } + 4.dp)
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(
                    start = if (narrow) 8.dp else 16.dp,
                    end = if (compact) 8.dp else 16.dp,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val change = Stat(
                    R.string.chart_stat_24h, AnnotatedString(state.changeText),
                    if (state.hasTrend) (if (state.isUp) TG.Up else TG.Down) else TG.TextPrimary,
                )
                val volume = Stat(
                    if (shortVolume) R.string.chart_stat_vol else R.string.chart_stat_volume, AnnotatedString(state.volumeText),
                )
                val ask = Stat(R.string.chart_stat_ask, shrunkPrice(state.askText, state.shrinkZeros), state.askText.sideColor(TG.Down))
                val bid = Stat(R.string.chart_stat_bid, shrunkPrice(state.bidText, state.shrinkZeros), state.bidText.sideColor(TG.Up))
                val high = Stat(if (narrow) R.string.chart_stat_h else R.string.chart_stat_high, shrunkPrice(state.highText, state.shrinkZeros))
                val low = Stat(if (narrow) R.string.chart_stat_l else R.string.chart_stat_low, shrunkPrice(state.lowText, state.shrinkZeros))
                val rows = if (twoColumns) {
                    listOf(listOf(change, volume), listOf(ask, bid), listOf(high, low))
                } else {
                    listOf(listOf(change, ask, high), listOf(volume, bid, low))
                }
                Column(Modifier.weight(1f)) {
                    for (row in rows) {
                        Row(Modifier.fillMaxWidth().height(lineHeight), verticalAlignment = Alignment.CenterVertically) {
                            for (stat in row) {
                                StatCell(stringResource(stat.label), stat.value, Modifier.weight(1f), stat.color ?: TG.TextPrimary)
                            }
                        }
                    }
                }
                if (!splitPrice) futuresControl?.invoke()
            }
            if (state.statsFromLast) {
                BasicText(
                    text = stringResource(R.string.chart_stats_from_last),
                    style = TGType.chartHeaderLabel,
                    autoSize = TextAutoSize.StepBased(9.sp, 10.sp, 0.5.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = if (narrow) 8.dp else 16.dp,
                            end = if (compact) 8.dp else 16.dp,
                            bottom = 4.dp,
                        ),
                )
            }
        }
    }
}

private data class Stat(val label: Int, val value: AnnotatedString, val color: Color? = null)

/** [side] for a real quote, secondary grey for the `—` an exchange without a book leaves behind. */
@Composable
private fun String.sideColor(side: Color): Color = if (this == PriceFormat.NO_VALUE) TG.TextSecondary else side

@Composable
private fun StatCell(
    label: String,
    value: AnnotatedString,
    modifier: Modifier = Modifier,
    valueColor: Color = TG.TextPrimary,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, style = TGType.chartHeaderLabel, maxLines = 1)
        Spacer(Modifier.width(4.dp))
        BasicText(
            text = value,
            style = TGType.chartHeaderValue.copy(color = valueColor),
            autoSize = TextAutoSize.StepBased(10.sp, 12.sp, 0.5.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(end = 4.dp),
        )
    }
}

/** The `log` / `auto` pills, drawn in Compose over the canvas' lower-right corner. */
@Composable
private fun ScalePills(
    logScale: Boolean,
    autoScale: Boolean,
    onToggleLog: () -> Unit,
    onAuto: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val scaleDescription = stringResource(if (autoScale) R.string.chart_scale_automatic else R.string.chart_scale_manual)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ScalePill(
            label = stringResource(R.string.chart_scale_log),
            active = logScale,
            enabled = enabled,
            modifier = Modifier.toggleable(value = logScale, enabled = enabled, role = Role.Switch) { onToggleLog() },
        )
        ScalePill(
            label = stringResource(R.string.chart_scale_auto),
            active = autoScale,
            enabled = enabled,
            modifier = Modifier.semantics { stateDescription = scaleDescription }
                .clickable(enabled = enabled, role = Role.Button, onClick = onAuto),
        )
    }
}

@Composable
private fun ScalePill(label: String, active: Boolean, enabled: Boolean, modifier: Modifier) {
    val highlighted = enabled && active
    val foreground = when {
        !enabled -> TG.TextTertiary
        highlighted -> TG.OnAccent
        else -> TG.TextPrimary
    }
    val outline = when {
        !enabled -> TG.Outline
        highlighted -> TG.Accent
        else -> TG.TextTertiary
    }
    Box(
        modifier = Modifier
            .height(maxOf(TGDimens.CHIP_H_DP.dp, with(LocalDensity.current) { 14.sp.toDp() } + 4.dp))
            .clip(PillShape)
            .background(if (highlighted) TG.Accent else TG.ChipFill)
            .border(1.dp, outline, PillShape)
            .then(modifier)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = TGType.toolbarChip, color = foreground, maxLines = 1)
    }
}

/** Bottom toolbar: scrolling timeframe chips · share · draw · candle type · indicators · fullscreen. */
@Composable
internal fun ChartToolbar(
    timeframe: Timeframe,
    periods: List<Timeframe>,
    snapshots: Boolean,
    chartReady: Boolean,
    timeframeEnabled: Boolean,
    fullscreen: Boolean,
    height: Dp,
    chipScroll: LazyListState,
    onTimeframe: (Timeframe) -> Unit,
    onShare: (() -> Unit)?,
    onDraw: () -> Unit,
    onRepeatTool: () -> Unit,
    drawingsHidden: Boolean,
    onCandleType: () -> Unit,
    onIndicators: () -> Unit,
    onFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
    scales: (@Composable (Modifier) -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(TG.NavSurface)
            .then(if (fullscreen) Modifier else Modifier.windowInsetsPadding(WindowInsets.navigationBars))
            .height(height),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TimeframeStrip(timeframe, timeframeEnabled, chipScroll, onTimeframe, Modifier.weight(1f).fillMaxHeight(), periods)
        scales?.invoke(Modifier.padding(end = 12.dp))
        VerticalDivider(
            modifier = Modifier.height(height - 16.dp),
            thickness = 1.dp,
            color = TG.Outline,
        )
        if (onShare != null) {
            ToolbarAction(Icons.Outlined.Share, stringResource(R.string.cd_chart_share), onShare, enabled = chartReady)
        }
        // A dot on the pencil while "Show drawings" is off, so hidden drawings are not forgotten.
        ToolbarAction(
            imageVector = TGIcons.Draw,
            contentDescription = stringResource(if (drawingsHidden) R.string.cd_chart_draw_hidden else R.string.cd_chart_draw),
            onClick = onDraw,
            onHold = onRepeatTool,
            badge = drawingsHidden,
            enabled = chartReady,
        )
        ToolbarAction(if (snapshots) TGIcons.ShowChart else TGIcons.CandleType,
            stringResource(R.string.cd_chart_type), onCandleType, enabled = chartReady)
        ToolbarAction(TGIcons.Indicators, stringResource(R.string.cd_chart_indicators), onIndicators, enabled = chartReady)
        ToolbarAction(
            imageVector = if (fullscreen) TGIcons.FullscreenExit else TGIcons.Fullscreen,
            contentDescription = stringResource(
                if (fullscreen) R.string.cd_chart_fullscreen_exit else R.string.cd_chart_fullscreen,
            ),
            onClick = onFullscreen,
        )
        Spacer(Modifier.width(12.dp))
    }
}

/** Keep the current period visible when a chart opens. The strip rests on whole touch targets. */
@Composable
internal fun TimeframeStrip(
    timeframe: Timeframe,
    enabled: Boolean,
    scroll: LazyListState,
    onTimeframe: (Timeframe) -> Unit,
    modifier: Modifier = Modifier,
    entries: List<Timeframe> = ChartPeriods.toolbarOrder,
) {
    BoxWithConstraints(modifier) {
        // The three index labels are only two characters, even at maximum system text size.
        val minWidth = if (entries.all { it.label.length <= 2 }) 48.dp
            else maxOf(48.dp, with(LocalDensity.current) { 12.sp.toDp() * 2.5f } + 12.dp)
        val overflow = minWidth * entries.size > maxWidth
        val slots = if (overflow) ((maxWidth - 56.dp) / minWidth).toInt().coerceAtLeast(1) else entries.size
        val edge = if (overflow) minOf(36.dp, (maxWidth - minWidth * slots) / 2)
            .coerceAtLeast(minOf(24.dp, maxWidth / 4)) else 0.dp
        val itemWidth = with(LocalDensity.current) {
            // Round down once, so the final label fits even at fractional density.
            val pixels = (constraints.maxWidth - 2 * edge.roundToPx()).coerceAtLeast(0) / slots
            if (overflow) pixels.toDp() else minOf(pixels.toDp(), maxOf(60.dp, minWidth))
        }
        val selected = entries.indexOf(timeframe)
        val scope = rememberCoroutineScope()
        fun page(direction: Int) {
            val target = (scroll.firstVisibleItemIndex + slots * direction).coerceIn(0, entries.size - slots)
            scope.launch { scroll.animateScrollToItem(target) }
        }
        LaunchedEffect(scroll, selected, slots, entries) {
            val first = scroll.firstVisibleItemIndex
            if (selected !in first until first + slots || scroll.firstVisibleItemScrollOffset > 0) {
                scroll.scrollToItem((selected - (slots - 1) / 2).coerceIn(0, entries.size - slots))
            }
        }
        Row(Modifier.fillMaxSize()) {
            val control = Modifier.width(edge).fillMaxHeight()
            if (overflow) {
                ChartScrollArrow(scroll.canScrollBackward, Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    stringResource(R.string.chart_shorter_periods), control) { page(-1) }
            }
            LazyRow(
                Modifier.width(itemWidth * slots).fillMaxHeight().selectableGroup(),
                state = scroll,
                flingBehavior = rememberSnapFlingBehavior(scroll, snapPosition = SnapPosition.Start),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(entries.size) { i ->
                    val entry = entries[i]
                    TimeframeChip(entry.label, itemWidth, entry == timeframe, enabled) { onTimeframe(entry) }
                }
            }
            if (overflow) {
                ChartScrollArrow(scroll.canScrollForward, Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    stringResource(R.string.chart_longer_periods), control) { page(1) }
            }
        }
    }
}

/** A timeframe chip: accent label plus the 3 dp accent underline the watchlist tab row uses. */
@Composable
private fun TimeframeChip(label: String, width: Dp, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .width(width)
            .selectable(selected = active, enabled = enabled, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Text(
            text = label,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            style = TGType.toolbarChip,
            color = when { !enabled -> TG.TextTertiary; active -> TG.Accent; else -> TG.TextSecondary },
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        Box(
            Modifier
                .width(20.dp)
                .height(3.dp)
                .clip(TabIndicatorShape)
                .background(if (active) TG.Accent else Color.Transparent),
        )
    }
}

@Composable
private fun ToolbarAction(
    imageVector: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    badge: Boolean = false,
    enabled: Boolean = true,
    onHold: (() -> Unit)? = null,
) {
    Spacer(Modifier.width(2.dp))
    Box {
        Box(
            Modifier.size(36.dp).clip(PillShape).combinedClickable(
                enabled = enabled, onClick = onClick, onLongClick = onHold,
                onLongClickLabel = if (onHold != null) stringResource(R.string.chart_draw_last) else null,
            ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = imageVector,
                contentDescription = contentDescription,
                tint = if (enabled) TG.TextSecondary else TG.TextTertiary,
                modifier = Modifier.size(20.dp),
            )
        }
        if (badge) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(BadgeSize)
                    .clip(PillShape)
                    .background(TG.Accent),
            )
        }
    }
}

private fun ChartUiState.withoutLiveQuote(): ChartUiState = copy(
    priceText = PriceFormat.NO_VALUE,
    lastPriceText = PriceFormat.NO_VALUE,
    changeText = PriceFormat.NO_VALUE,
    isUp = true,
    hasTrend = false,
    indicativePrice = false,
    statsFromLast = false,
    askText = PriceFormat.NO_VALUE,
    bidText = PriceFormat.NO_VALUE,
    highText = PriceFormat.NO_VALUE,
    lowText = PriceFormat.NO_VALUE,
    volumeText = PriceFormat.NO_VALUE,
)

@Composable
private fun LiveQuoteScope(
    liveQuoteFlow: StateFlow<ChartUiState>?,
    fallback: ChartUiState,
    content: @Composable (ChartUiState) -> Unit,
) {
    val state = if (liveQuoteFlow != null) {
        liveQuoteFlow.collectAsStateWithLifecycle().value
    } else {
        fallback
    }
    content(state)
}

private val BadgeSize = 6.dp
