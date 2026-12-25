package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.data.repo.HistoryState
import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.data.repo.SparklineRepository
import com.neatcode.tabgreater.core.data.repo.WatchlistRepository
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Limits
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.core.model.TradFiGroup
import com.neatcode.tabgreater.feature.chart.CandleType
import com.neatcode.tabgreater.feature.chart.DrawingAction
import com.neatcode.tabgreater.feature.chart.DrawingCommand
import com.neatcode.tabgreater.feature.chart.DrawingState
import com.neatcode.tabgreater.feature.chart.IndicatorCatalogue
import com.neatcode.tabgreater.feature.chart.MagnetMode
import com.neatcode.tabgreater.ui.testing.FakeAppSettings
import com.neatcode.tabgreater.ui.testing.FakeChartPreferences
import com.neatcode.tabgreater.ui.testing.FakeMarketDataRepository
import com.neatcode.tabgreater.ui.testing.FakeMarketRepository
import com.neatcode.tabgreater.ui.testing.FakeSparklineRepository
import com.neatcode.tabgreater.ui.testing.FakeWatchlistRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What the chart header shows and what the toolbar's actions persist. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChartViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val markets = FakeMarketRepository()
    private val watchlists = FakeWatchlistRepository()
    private val live = FakeMarketDataRepository()
    private val sparklines = FakeSparklineRepository()
    private val chartSettings = FakeChartPreferences()
    private var appSettings = FakeAppSettings()
    private val drawingState = MutableStateFlow(DrawingState.IDLE)

    private val key = MarketKey("gate:BTC/EUR")

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        markets.put(key, pricePrecision = 1)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() =
        ChartViewModel(key, markets, watchlists, live, sparklines, chartSettings, appSettings, drawingState)

    /** Collects `state` so the `WhileSubscribed` pipeline actually runs. */
    private fun TestScope.collecting(viewModel: ChartViewModel) {
        backgroundScope.launch(dispatcher) { viewModel.state.collect {} }
    }

    /**
     * The next one-shot event, or `null` when none arrives. The channel is buffered, so an event
     * emitted before this call is still there; the timeout runs on virtual time.
     */
    private suspend fun ChartViewModel.nextEvent(): ChartEvent? =
        withTimeoutOrNull(EVENT_TIMEOUT_MS) { events.first() }

    @Test
    fun `header formats the ticker with the market's price precision`() = runTest(dispatcher) {
        live.tickers.value = mapOf(
            key to Ticker(
                key = key,
                last = 65609.75,
                high24h = 67403.1,
                low24h = 65085.895,
                volumeBase24h = 1_234_567.0,
                changePct24h = -2.873,
                bid = 65609.7,
                ask = 65609.8,
                timestamp = 1L,
            ),
        )
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals("65,609.8", state.priceText)
        assertEquals("65,609.8", state.lastPriceText)
        assertFalse(state.indicativePrice)
        assertFalse(state.statsFromLast)
        assertEquals("-2.87%", state.changeText)
        assertFalse(state.isUp)
        assertTrue(state.hasTrend)
        assertEquals("67,403.1", state.highText)
        assertEquals("65,085.9", state.lowText)
        assertEquals("65,609.7", state.bidText)
        assertEquals("65,609.8", state.askText)
        assertEquals("1.2M", state.volumeText)
        assertEquals("GATE.IO", state.exchangeLabel)
        assertEquals("BTC/EUR", state.pair)
    }

    @Test
    fun `a ticker without a 24h figure takes the change from the sparkline window`() = runTest(dispatcher) {
        // Kraken over REST: today's open is not a 24 h open, so the adapter sends neither field.
        live.tickers.value = mapOf(key to Ticker(key = key, last = 110.0, timestamp = 1L))
        sparklines.setPoints(key, 100f, 104f, 110f)
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals("+10.00%", state.changeText)
        assertTrue(state.isUp)
        assertTrue(state.hasTrend)
        assertEquals(listOf(key to SparkPeriod.HOURS_24), sparklines.starts)

        // The socket's rolling figure wins as soon as it arrives.
        live.tickers.value = mapOf(key to Ticker(key = key, last = 110.0, changePct24h = 8.25, timestamp = 2L))
        advanceUntilIdle()
        assertEquals("+8.25%", viewModel.state.value.changeText)
    }

    @Test
    fun `the window alone does not invent a change for a missing ticker`() = runTest(dispatcher) {
        sparklines.setPoints(key, 100f, 110f)
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()

        assertEquals(PriceFormat.NO_VALUE, viewModel.state.value.changeText)
        assertFalse(viewModel.state.value.hasTrend)
    }

    @Test
    fun `without a ticker the header shows placeholders and no caret`() = runTest(dispatcher) {
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(PriceFormat.NO_VALUE, state.priceText)
        assertEquals(PriceFormat.NO_VALUE, state.askText)
        assertFalse(state.hasTrend)
        assertFalse(state.unavailable)
        assertEquals(key, state.market?.key)
    }

    @Test
    fun `a cached micro price keeps its digits while the chart is looking up the market`() = runTest(dispatcher) {
        val small = MarketKey("binance:ALT/BTC")
        val ready = CompletableDeferred<Unit>()
        markets.onRefreshMarket = { _, _ ->
            ready.await()
            markets.put(small, pricePrecision = 8)
        }
        live.tickers.value = mapOf(small to Ticker(key = small, last = 0.00005311, bid = 0.0000531, timestamp = 4L))
        val vm = ChartViewModel(small, markets, watchlists, live, sparklines, chartSettings, appSettings, drawingState)
        collecting(vm)
        advanceUntilIdle()
        assertEquals("0.00005311", vm.state.value.priceText)
        assertEquals("0.0000531", vm.state.value.bidText)
        ready.complete(Unit)
        advanceUntilIdle()
        assertEquals("0.00005310", vm.state.value.bidText)
    }

    @Test
    fun `a pair the exchange does not list is reported as unavailable`() = runTest(dispatcher) {
        val unknown = MarketKey("gate:FOO/EUR")
        val viewModel =
            ChartViewModel(unknown, markets, watchlists, live, sparklines, chartSettings, appSettings, drawingState)
        backgroundScope.launch(dispatcher) { viewModel.state.collect {} }
        advanceUntilIdle()

        assertTrue(viewModel.state.value.unavailable)
        assertEquals(null, viewModel.state.value.market)
    }

    @Test
    fun `an archived outcome retains its question and side after the live market disappears`() = runTest(dispatcher) {
        val outcomeKey = MarketKey("hyperliquid:OUTCOME_123_YES/USDC")
        val outcome = Market(outcomeKey, "#1230", 4, active = false, displayName = "Will BTC close above target? · Yes")
        val repository = FakeMarketRepository(mutableMapOf(outcomeKey to outcome))
        val viewModel = ChartViewModel(outcomeKey, repository, watchlists, live, sparklines, chartSettings, appSettings, drawingState)
        collecting(viewModel)
        advanceUntilIdle()

        assertTrue(viewModel.state.value.unavailable)
        assertEquals(outcome.displayName, viewModel.state.value.pair)
    }

    @Test
    fun `the star adds to and removes from the selected watchlist`() = runTest(dispatcher) {
        watchlists.seed("Main")
        val second = watchlists.seed("Alt")
        appSettings = FakeAppSettings(selectedWatchlistId = second)
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()
        assertFalse(viewModel.state.value.starred)
        assertTrue(viewModel.state.value.canStar)

        viewModel.toggleStar()
        advanceUntilIdle()
        assertEquals(listOf(key), watchlists.items(second).map { it.key })
        assertTrue(viewModel.state.value.starred)

        viewModel.toggleStar()
        advanceUntilIdle()
        assertEquals(emptyList<MarketKey>(), watchlists.items(second).map { it.key })
        assertFalse(viewModel.state.value.starred)
    }

    @Test
    fun `opening a chart needs no list and the first star creates Main with the market`() = runTest(dispatcher) {
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()
        assertTrue(watchlists.watchlists.isEmpty())
        assertTrue(viewModel.state.value.canStar)

        viewModel.toggleStar()
        advanceUntilIdle()
        val main = watchlists.watchlists.single()
        assertEquals("Main", main.name)
        assertEquals(listOf(key), watchlists.items(main.id).map { it.key })
        assertTrue(viewModel.state.value.starred)
        assertNull(viewModel.nextEvent())

        viewModel.toggleStar()
        advanceUntilIdle()
        assertFalse(viewModel.state.value.starred)
        assertEquals(main, watchlists.watchlists.single())
        assertTrue(watchlists.items(main.id).isEmpty())
    }

    @Test
    fun `the first tap before state collection is saved and visible after reopening`() = runTest(dispatcher) {
        viewModel().toggleStar()
        advanceUntilIdle()
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.starred)
        assertEquals(listOf(key), watchlists.items(watchlists.watchlists.single().id).map { it.key })
    }

    @Test
    fun `stale selection uses the first remaining list without creating Main`() = runTest(dispatcher) {
        val removed = watchlists.seed("Removed")
        val first = watchlists.seed("First")
        val second = watchlists.seed("Second")
        appSettings = FakeAppSettings(selectedWatchlistId = removed)
        watchlists.deleteWatchlist(removed)
        val viewModel = viewModel()
        collecting(viewModel)
        viewModel.toggleStar()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.starred)
        assertEquals(listOf(first, second), watchlists.watchlists.map { it.id })
        assertEquals(listOf(key), watchlists.items(first).map { it.key })
        assertTrue(watchlists.items(second).isEmpty())
    }

    @Test
    fun `a failed watchlist write reports an error and a new tap can retry`() = runTest(dispatcher) {
        val repository = object : WatchlistRepository by watchlists {
            private var fail = true
            override suspend fun toggleItem(selectedWatchlistId: Long?, key: MarketKey): Boolean {
                if (fail) {
                    fail = false
                    throw java.io.IOException("Test write failure")
                }
                return watchlists.toggleItem(selectedWatchlistId, key)
            }
        }
        val vm = ChartViewModel(key, markets, repository, live, sparklines, chartSettings, appSettings, drawingState)
        collecting(vm)
        vm.toggleStar()
        advanceUntilIdle()
        assertEquals(ChartEvent.WatchlistUpdateFailed, vm.nextEvent())
        assertTrue(watchlists.watchlists.isEmpty())
        assertFalse(vm.state.value.starred)
        vm.toggleStar()
        advanceUntilIdle()
        assertTrue(vm.state.value.starred)
        assertNull(vm.nextEvent())
    }

    @Test
    fun `a full watchlist disables the star and reports the cap`() = runTest(dispatcher) {
        val full = watchlists.seed("Main", keys = (1..Limits.MAX_ITEMS_PER_WATCHLIST).map { "gate:C$it/EUR" })
        appSettings = FakeAppSettings(selectedWatchlistId = full)
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()
        assertFalse(viewModel.state.value.canStar)

        viewModel.toggleStar()
        advanceUntilIdle()
        assertEquals(ChartEvent.WatchlistFull(Limits.MAX_ITEMS_PER_WATCHLIST), viewModel.nextEvent())
        assertEquals(Limits.MAX_ITEMS_PER_WATCHLIST, watchlists.items(full).size)
        assertFalse(viewModel.state.value.starred)
    }

    @Test
    fun `un-starring stays possible on a full watchlist`() = runTest(dispatcher) {
        val keys = (1 until Limits.MAX_ITEMS_PER_WATCHLIST).map { "gate:C$it/EUR" } + key.value
        val full = watchlists.seed("Main", keys = keys)
        appSettings = FakeAppSettings(selectedWatchlistId = full)
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.canStar)
        assertTrue(viewModel.state.value.starred)

        viewModel.toggleStar()
        advanceUntilIdle()
        assertNull(viewModel.nextEvent())
        assertEquals(Limits.MAX_ITEMS_PER_WATCHLIST - 1, watchlists.items(full).size)
        assertFalse(viewModel.state.value.starred)
    }

    @Test
    fun `the shrink-zeros setting reaches the chart header`() = runTest(dispatcher) {
        appSettings = FakeAppSettings(shrinkZeros = false)
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()
        assertFalse(viewModel.state.value.shrinkZeros)

        appSettings.setShrinkZeros(true)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.shrinkZeros)
    }

    @Test
    fun `base volume is printed in full below a million and compacted above it`() = runTest(dispatcher) {
        val viewModel = viewModel()
        collecting(viewModel)

        live.tickers.value = mapOf(key to Ticker(key = key, last = 1.0, volumeBase24h = 32_085.6445, timestamp = 1L))
        advanceUntilIdle()
        assertEquals("32,085.64", viewModel.state.value.volumeText)

        live.tickers.value = mapOf(key to Ticker(key = key, last = 1.0, volumeBase24h = 225.4, timestamp = 2L))
        advanceUntilIdle()
        assertEquals("225.40", viewModel.state.value.volumeText)

        live.tickers.value = mapOf(key to Ticker(key = key, last = 1.0, volumeBase24h = 9_810_000.0, timestamp = 3L))
        advanceUntilIdle()
        assertEquals("9.8M", viewModel.state.value.volumeText)
    }

    @Test
    fun `toolbar changes persist immediately`() = runTest(dispatcher) {
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()

        viewModel.setTimeframe(Timeframe.M15)
        viewModel.setCandleType(CandleType.AREA)
        viewModel.setLogScale(true)
        advanceUntilIdle()

        assertEquals(Timeframe.M15, chartSettings.value.timeframe)
        assertEquals(CandleType.AREA, chartSettings.value.candleType)
        assertTrue(chartSettings.value.logScale)
        assertEquals(Timeframe.M15, viewModel.state.value.settings.timeframe)
    }

    @Test
    fun `toggling an indicator adds it once and then removes it`() = runTest(dispatcher) {
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()
        assertEquals(listOf("VOL"), chartSettings.value.indicators.map { it.name })

        viewModel.toggleIndicator("MACD")
        advanceUntilIdle()
        assertEquals(listOf("VOL", "MACD"), chartSettings.value.indicators.map { it.name })
        assertEquals(IndicatorCatalogue.find("MACD"), chartSettings.value.indicators.last())

        viewModel.toggleIndicator("MACD")
        advanceUntilIdle()
        assertEquals(listOf("VOL"), chartSettings.value.indicators.map { it.name })
    }

    @Test
    fun `an indicator outside the catalogue is ignored`() = runTest(dispatcher) {
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()

        viewModel.toggleIndicator("ATR")
        advanceUntilIdle()
        assertEquals(listOf("VOL"), chartSettings.value.indicators.map { it.name })
    }

    // ------------------------------------------------------------------ drawing tools

    @Test
    fun `issue numbers every command with a growing sequence`() {
        val viewModel = viewModel()
        assertNull(viewModel.drawingCommand.value)

        viewModel.issue(DrawingAction.StartTool("segment"))
        assertEquals(DrawingCommand(1, DrawingAction.StartTool("segment")), viewModel.drawingCommand.value)

        // The same action again is a new command, not a no-op.
        viewModel.issue(DrawingAction.StartTool("segment"))
        assertEquals(2, viewModel.drawingCommand.value?.seq)

        viewModel.issue(DrawingAction.ClearAll)
        assertEquals(DrawingCommand(3, DrawingAction.ClearAll), viewModel.drawingCommand.value)
    }

    @Test
    fun `a handled command is dropped but a newer one survives`() {
        val viewModel = viewModel()
        viewModel.issue(DrawingAction.Cancel)
        val first = viewModel.drawingCommand.value!!

        viewModel.issue(DrawingAction.Deselect)
        viewModel.onDrawingCommandHandled(first)
        assertEquals(DrawingCommand(2, DrawingAction.Deselect), viewModel.drawingCommand.value)

        viewModel.onDrawingCommandHandled(viewModel.drawingCommand.value!!)
        assertNull(viewModel.drawingCommand.value)

        // Numbering continues after a handled command.
        viewModel.issue(DrawingAction.RemoveSelected)
        assertEquals(3, viewModel.drawingCommand.value?.seq)
    }

    @Test
    fun `drawing options persist and reach the state`() = runTest(dispatcher) {
        val viewModel = viewModel()
        collecting(viewModel)
        advanceUntilIdle()
        assertEquals(MagnetMode.WEAK, viewModel.state.value.settings.magnetMode)
        assertTrue(viewModel.state.value.settings.drawingsVisible)

        viewModel.setMagnetMode(MagnetMode.STRONG)
        viewModel.setDrawingsVisible(false)
        advanceUntilIdle()

        assertEquals(MagnetMode.STRONG, chartSettings.value.magnetMode)
        assertFalse(chartSettings.value.drawingsVisible)
        assertEquals(MagnetMode.STRONG, viewModel.state.value.settings.magnetMode)
        assertFalse(viewModel.state.value.settings.drawingsVisible)
    }

    @Test
    fun `picking a tool while drawings are hidden turns the setting back on`() = runTest(dispatcher) {
        val viewModel = viewModel()
        collecting(viewModel)
        viewModel.setDrawingsVisible(false)
        advanceUntilIdle()
        assertFalse(viewModel.state.value.settings.drawingsVisible)

        // Other drawing actions leave the setting alone.
        viewModel.issue(DrawingAction.Deselect)
        advanceUntilIdle()
        assertFalse(chartSettings.value.drawingsVisible)

        viewModel.issue(DrawingAction.StartTool("segment"))
        advanceUntilIdle()

        assertTrue(chartSettings.value.drawingsVisible)
        assertTrue(viewModel.state.value.settings.drawingsVisible)
        assertEquals(DrawingAction.StartTool("segment"), viewModel.drawingCommand.value?.action)
    }

    @Test
    fun `the page's drawing state is passed through`() {
        val viewModel = viewModel()
        val selected = DrawingState(selectedId = "o1", selectedName = "rect", count = 2)

        drawingState.value = selected

        assertEquals(selected, viewModel.drawingState.value)
    }

    // ------------------------------------------------------------------ TradFi indicative pricing

    @Test
    fun `TradFi chart uses verified Index 24h sparkline for change high and low while keeping real Last for FuturesPanel`() =
        runTest(dispatcher) {
            val tradFiKey = MarketKey("gate:PERP_NVDA/USDT")
            val market = Market(
                key = tradFiKey,
                nativeSymbol = "NVDA_USDT",
                pricePrecision = 2,
                instrumentKind = InstrumentKind.PERPETUAL,
                displayName = "NVDA/USDT.P",
                tradingSchedule = MarketHours.TRADFI_SESSION,
                tradFiGroup = TradFiGroup.STOCKS,
            )
            val repo = FakeMarketRepository(mutableMapOf(tradFiKey to market))
            val sparkFlow = MutableStateFlow(
                Sparkline(
                    points = floatArrayOf(142f, 144f, 145f),
                    firstClose = 142.0,
                    lastClose = 145.0,
                    high = 145.5,
                    low = 141.0,
                    volume = null,
                    updatedAt = 1L,
                    history = HistoryState.VERIFIED,
                    forming = true,
                    priceBasis = PriceBasis.INDEX,
                ),
            )
            val customSparks = object : SparklineRepository {
                override fun observeSparkline(key: MarketKey, period: SparkPeriod) = sparkFlow
                override suspend fun refresh(keys: Collection<MarketKey>, period: SparkPeriod) = Unit
                override suspend fun cached(key: MarketKey, period: SparkPeriod) = sparkFlow.value
            }
            live.tickers.value = mapOf(
                tradFiKey to Ticker(
                    key = tradFiKey,
                    last = 140.0,
                    indexPrice = 146.0,
                    changePct24h = -2.0,
                    open24h = 143.0,
                    high24h = 143.0,
                    low24h = 138.0,
                    bid = 139.9,
                    ask = 140.1,
                    volumeBase24h = 5_000.0,
                    timestamp = 1L,
                ),
            )

            val vm = ChartViewModel(tradFiKey, repo, watchlists, live, customSparks, chartSettings, appSettings, drawingState)
            collecting(vm)
            advanceUntilIdle()

            val state = vm.state.value
            assertEquals("146.00", state.priceText)
            assertEquals("140.00", state.lastPriceText)
            assertTrue(state.indicativePrice)
            assertFalse(state.statsFromLast)
            // (146 - 142) / 142 * 100 = +2.8169...%
            assertEquals("+2.82%", state.changeText)
            assertTrue(state.isUp)
            assertTrue(state.hasTrend)
            // High widened from 145.5 to 146.0 so displayedPrice is inside [low, high].
            assertEquals("146.00", state.highText)
            assertEquals("141.00", state.lowText)
            // Order book and volume stay on the contract ticker.
            assertEquals("140.10", state.askText)
            assertEquals("139.90", state.bidText)
            assertEquals("5,000.00", state.volumeText)
        }

    @Test
    fun `TradFi chart without verified Index history keeps Last stats consistent and never mixes indexPrice with open24h`() =
        runTest(dispatcher) {
            val tradFiKey = MarketKey("hyperliquid:NVDA/USDC")
            val market = Market(
                key = tradFiKey,
                nativeSymbol = "xyz:NVDA",
                pricePrecision = 2,
                instrumentKind = InstrumentKind.PERPETUAL,
                displayName = "NVDA/USDC.P",
                tradingSchedule = MarketHours.TRADFI_SESSION,
                tradFiGroup = TradFiGroup.STOCKS,
            )
            val repo = FakeMarketRepository(mutableMapOf(tradFiKey to market))
            val sparkFlow = MutableStateFlow(
                Sparkline(
                    points = floatArrayOf(100f, 102f, 104f),
                    firstClose = 100.0,
                    lastClose = 104.0,
                    high = 104.5,
                    low = 99.5,
                    volume = null,
                    updatedAt = 1L,
                    history = HistoryState.VERIFIED,
                    forming = true,
                    priceBasis = PriceBasis.LAST,
                ),
            )
            val customSparks = object : SparklineRepository {
                override fun observeSparkline(key: MarketKey, period: SparkPeriod) = sparkFlow
                override suspend fun refresh(keys: Collection<MarketKey>, period: SparkPeriod) = Unit
                override suspend fun cached(key: MarketKey, period: SparkPeriod) = sparkFlow.value
            }
            // indexPrice (95) < open24h (100) < last (105): Last change is +5.00%, never -5.00%.
            live.tickers.value = mapOf(
                tradFiKey to Ticker(
                    key = tradFiKey,
                    last = 105.0,
                    indexPrice = 95.0,
                    open24h = 100.0,
                    high24h = 106.0,
                    low24h = 99.0,
                    timestamp = 1L,
                ),
            )

            val vm = ChartViewModel(tradFiKey, repo, watchlists, live, customSparks, chartSettings, appSettings, drawingState)
            collecting(vm)
            advanceUntilIdle()

            val withOpen = vm.state.value
            assertEquals("95.00", withOpen.priceText)
            assertEquals("105.00", withOpen.lastPriceText)
            assertTrue(withOpen.indicativePrice)
            assertTrue(withOpen.statsFromLast)
            assertEquals("+5.00%", withOpen.changeText)
            assertTrue(withOpen.isUp)
            assertEquals("106.00", withOpen.highText)
            assertEquals("99.00", withOpen.lowText)

            // Without open24h or changePct24h, fallback uses Last against Last sparkline, never indexPrice.
            live.tickers.value = mapOf(
                tradFiKey to Ticker(
                    key = tradFiKey,
                    last = 105.0,
                    indexPrice = 95.0,
                    timestamp = 2L,
                ),
            )
            advanceUntilIdle()
            val withWindow = vm.state.value
            assertEquals("+5.00%", withWindow.changeText)
            assertTrue(withWindow.isUp)
            assertTrue(withWindow.statsFromLast)

            // An unverified (CACHED) Index sparkline does not replace Last stats either.
            sparkFlow.value = Sparkline(
                points = floatArrayOf(90f, 94f),
                firstClose = 90.0,
                lastClose = 94.0,
                high = 94.0,
                low = 90.0,
                volume = null,
                updatedAt = 0L,
                history = HistoryState.CACHED,
                priceBasis = PriceBasis.INDEX,
            )
            live.tickers.value = mapOf(
                tradFiKey to Ticker(
                    key = tradFiKey,
                    last = 105.0,
                    indexPrice = 95.0,
                    changePct24h = 3.25,
                    timestamp = 3L,
                ),
            )
            advanceUntilIdle()
            val cachedIndex = vm.state.value
            assertEquals("+3.25%", cachedIndex.changeText)
            assertTrue(cachedIndex.statsFromLast)
        }

    private companion object {
        /** Virtual-time budget for a one-shot event; nothing here ever waits in real time. */
        const val EVENT_TIMEOUT_MS = 1_000L
    }
}
