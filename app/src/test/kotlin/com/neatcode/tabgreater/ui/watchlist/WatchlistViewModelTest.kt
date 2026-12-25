package com.neatcode.tabgreater.ui.watchlist

import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.SortMode
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.ui.testing.FakeAppSettings
import com.neatcode.tabgreater.ui.testing.FakeMarketDataRepository
import com.neatcode.tabgreater.ui.testing.FakeMarketRepository
import com.neatcode.tabgreater.ui.testing.FakeSparklineRepository
import com.neatcode.tabgreater.ui.testing.FakeWatchlistRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * View-model behaviour that the screen depends on: per-key sparkline subscriptions, selection
 * mode, drag commits and the settings that reach the tiles.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchlistViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val watchlists = FakeWatchlistRepository()
    private val markets = FakeMarketRepository()
    private val sparklines = FakeSparklineRepository()
    private val live = FakeMarketDataRepository()
    private var settings = FakeAppSettings()

    private val btc = MarketKey("binance:BTC/USDT")
    private val eth = MarketKey("binance:ETH/USDT")
    private val sol = MarketKey("gate:SOL/EUR")

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `adding a ticker subscribes only the new sparkline`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc, eth))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        assertEquals(listOf(btc, eth), sparklines.starts.map { it.first })

        watchlists.addItems(listId, listOf(sol))
        advanceUntilIdle()

        assertEquals(listOf(btc, eth, sol), sparklines.starts.map { it.first })
        assertEquals(1, sparklines.startsFor(btc))
        assertEquals(1, sparklines.startsFor(eth))
    }

    @Test
    fun `daily outcome expiry refreshes and retries before rolling every list while preserving row identity`() = runTest(dispatcher) {
        val main = watchlists.ensureDefault()
        val second = watchlists.createWatchlist("Second")
        val keep = btc
        val btcOldKey = MarketKey("hyperliquid:OUTCOME_95_SIDE_0/USDC")
        val solOldKey = MarketKey("hyperliquid:OUTCOME_96_SIDE_1/USDC")
        val btcNextKey = MarketKey("hyperliquid:OUTCOME_105_SIDE_0/USDC")
        val solNextKey = MarketKey("hyperliquid:OUTCOME_106_SIDE_1/USDC")
        val expiry = java.time.Instant.parse("2026-11-20T06:00:00Z").toEpochMilli()
        val nextExpiry = expiry + DAY_MS
        val btcSeries = "priceBinary:BTC:1d:21600000"
        val solSeries = "priceBinary:SOL:1d:21600000"
        val btcOld = dailyOutcome(btcOldKey, "95", "Yes", expiry, btcSeries)
        val solOld = dailyOutcome(solOldKey, "96", "No", expiry, solSeries)
        val btcNext = dailyOutcome(btcNextKey, "105", "Yes", nextExpiry, btcSeries)
        val solNext = dailyOutcome(solNextKey, "106", "No", nextExpiry, solSeries)
        markets.put(btcOld)
        markets.put(solOld)
        watchlists.addItems(main, listOf(keep, btcOldKey))
        watchlists.addItems(second, listOf(solOldKey))
        val btcItemBefore = watchlists.items(main).last()
        val solItemBefore = watchlists.items(second).single()
        watchlists.setAccentColor(btcItemBefore.id, 0xFF38A4D8L)
        watchlists.setAccentColor(solItemBefore.id, 0xFFB877D8L)

        var now = expiry - 1L
        var forcedRefreshes = 0
        markets.onRefreshMarket = { exchange, force ->
            if (exchange == com.neatcode.tabgreater.core.model.ExchangeId.HYPERLIQUID && force) {
                forcedRefreshes++
                if (forcedRefreshes == 2) {
                    markets.put(btcNext)
                    markets.put(solNext)
                }
            }
        }
        val vm = viewModel(nowEpochMs = { now }, outcomeRolloverRetryMs = 5_000L)
        vm.onForeground()
        runCurrent()
        assertEquals(0, forcedRefreshes)

        now = expiry
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, forcedRefreshes)
        assertEquals(btcOldKey, watchlists.items(main).last().key)
        assertEquals(solOldKey, watchlists.items(second).single().key)

        now = expiry + 5_000L
        advanceTimeBy(5_000L)
        runCurrent()

        assertEquals(2, forcedRefreshes)
        val btcItemAfter = watchlists.items(main).last()
        val solItemAfter = watchlists.items(second).single()
        assertEquals(btcNextKey, btcItemAfter.key)
        assertEquals(solNextKey, solItemAfter.key)
        assertEquals(btcItemBefore.id, btcItemAfter.id)
        assertEquals(btcItemBefore.position, btcItemAfter.position)
        assertEquals(0xFF38A4D8L, btcItemAfter.accentColor)
        assertEquals(solItemBefore.id, solItemAfter.id)
        assertEquals(solItemBefore.position, solItemAfter.position)
        assertEquals(0xFFB877D8L, solItemAfter.accentColor)
        assertEquals("Yes", markets.getMarket(btcItemAfter.key)?.outcomeSide)
        assertEquals("No", markets.getMarket(solItemAfter.key)?.outcomeSide)
        assertEquals(nextExpiry, markets.getMarket(btcItemAfter.key)?.expiresAt)
        assertEquals(nextExpiry, markets.getMarket(solItemAfter.key)?.expiresAt)

        vm.onBackground()
    }

    @Test
    fun `resume after expiry forces catalogue refresh before adopting a confirmed contract`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        val oldKey = MarketKey("hyperliquid:OUTCOME_95_SIDE_0/USDC")
        val nextKey = MarketKey("hyperliquid:OUTCOME_105_SIDE_0/USDC")
        val expiry = java.time.Instant.parse("2026-11-20T06:00:00Z").toEpochMilli()
        val series = "priceBinary:BTC:1d:21600000"
        markets.put(dailyOutcome(oldKey, "95", "Yes", expiry, series))
        markets.put(dailyOutcome(nextKey, "105", "Yes", expiry + DAY_MS, series))
        watchlists.addItems(listId, listOf(oldKey))
        var forcedRefreshes = 0
        markets.onRefreshMarket = { _, force -> if (force) forcedRefreshes++ }
        val vm = viewModel(nowEpochMs = { expiry + 1L })

        vm.onBackground()
        runCurrent()
        assertEquals(oldKey, watchlists.items(listId).single().key)
        vm.onForeground()
        runCurrent()

        assertEquals(1, forcedRefreshes)
        assertEquals(nextKey, watchlists.items(listId).single().key)
        vm.onBackground()
    }

    @Test
    fun `outcome more than one day ahead is held until it enters the confirmed rollover window`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        val oldKey = MarketKey("hyperliquid:OUTCOME_95_SIDE_0/USDC")
        val nextKey = MarketKey("hyperliquid:OUTCOME_105_SIDE_0/USDC")
        val expiry = java.time.Instant.parse("2026-11-20T06:00:00Z").toEpochMilli()
        val series = "priceBinary:BTC:1d:21600000"
        val nextExpiry = expiry + 3 * DAY_MS
        markets.put(dailyOutcome(oldKey, "95", "Yes", expiry, series))
        markets.put(dailyOutcome(nextKey, "105", "Yes", nextExpiry, series))
        watchlists.addItems(listId, listOf(oldKey))
        var now = expiry
        var forcedRefreshes = 0
        markets.onRefreshMarket = { _, force -> if (force) forcedRefreshes++ }
        val vm = viewModel(nowEpochMs = { now })
        vm.onForeground()
        runCurrent()

        assertEquals(1, forcedRefreshes)
        assertEquals(oldKey, watchlists.items(listId).single().key)

        now = nextExpiry - DAY_MS
        advanceTimeBy(nextExpiry - DAY_MS - expiry)
        runCurrent()

        assertEquals(2, forcedRefreshes)
        assertEquals(nextKey, watchlists.items(listId).single().key)
        vm.onBackground()
    }

    @Test
    fun `removing a ticker cancels only its sparkline`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc, eth))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        val ethItem = watchlists.items(listId).first { it.key == eth }
        watchlists.removeItems(setOf(ethItem.id))
        advanceUntilIdle()

        assertEquals(setOf(btc), sparklines.active.toSet())
        assertEquals(1, sparklines.startsFor(btc))
    }

    @Test
    fun `changing the period restarts every sparkline`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc, eth))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        vm.setPeriod(SparkPeriod.DAYS_7)
        advanceUntilIdle()

        assertEquals(2, sparklines.startsFor(btc))
        assertEquals(2, sparklines.startsFor(eth))
        assertEquals(
            listOf(SparkPeriod.DAYS_7, SparkPeriod.DAYS_7),
            sparklines.starts.takeLast(2).map { it.second },
        )
        assertEquals(SparkPeriod.DAYS_7, vm.uiState.value.period)
    }

    @Test
    fun `selection toggles, deletes and leaves selection mode`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc, eth))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        val ids = watchlists.items(listId).map { it.id }
        vm.toggleSelection(ids[0])
        vm.toggleSelection(ids[1])
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isSelecting)
        assertEquals(ids.toSet(), vm.uiState.value.selectedIds)

        vm.toggleSelection(ids[1])
        advanceUntilIdle()
        assertEquals(setOf(ids[0]), vm.uiState.value.selectedIds)

        vm.deleteSelected()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isSelecting)
        assertEquals(listOf(eth), watchlists.items(listId).map { it.key })
        assertEquals(listOf(eth), vm.uiState.value.tiles.map { it.key })
    }

    @Test
    fun `switching watchlist clears the selection`() = runTest(dispatcher) {
        val first = watchlists.ensureDefault()
        val second = watchlists.createWatchlist("Second")
        watchlists.addItems(first, listOf(btc))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        vm.toggleSelection(watchlists.items(first).first().id)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isSelecting)

        vm.selectWatchlist(second)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isSelecting)
        assertEquals(second, vm.uiState.value.selectedId)
    }

    @Test
    fun `colouring the selection applies to every ticked item`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc, eth))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        watchlists.items(listId).forEach { vm.toggleSelection(it.id) }
        advanceUntilIdle()
        vm.colourSelected(0xFF51C872L)
        advanceUntilIdle()

        assertEquals(listOf(0xFF51C872L, 0xFF51C872L), watchlists.items(listId).map { it.accentColor })
        assertFalse(vm.uiState.value.isSelecting)
    }

    @Test
    fun `moving the selection to another watchlist empties the source`() = runTest(dispatcher) {
        val first = watchlists.ensureDefault()
        val second = watchlists.createWatchlist("Second")
        watchlists.addItems(first, listOf(btc, eth))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        vm.toggleSelection(watchlists.items(first).first { it.key == btc }.id)
        advanceUntilIdle()
        vm.moveSelectedTo(second)
        advanceUntilIdle()

        assertEquals(listOf(eth), watchlists.items(first).map { it.key })
        assertEquals(listOf(btc), watchlists.items(second).map { it.key })
        assertFalse(vm.uiState.value.isSelecting)
    }

    @Test
    fun `dropping a dragged tile persists the order and switches to Custom`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc, eth, sol))
        watchlists.setSort(listId, SortMode.PAIR_EXCHANGE)
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        val displayed = vm.uiState.value.tiles.map { it.itemId }
        vm.moveTile(fromIndex = 0, toIndex = 2)
        advanceUntilIdle()

        val expected = moveItem(displayed, 0, 2)
        // The optimistic order shows straight away, and the chip already reads "Custom".
        assertEquals(expected, vm.uiState.value.tiles.map { it.itemId })
        assertEquals(SortMode.CUSTOM, vm.uiState.value.sort)

        vm.commitOrder()
        advanceUntilIdle()

        assertEquals(SortMode.CUSTOM, watchlists.watchlist(listId)?.sort)
        assertEquals(expected, watchlists.items(listId).map { it.id })
        assertEquals(expected, vm.uiState.value.tiles.map { it.itemId })
    }

    @Test
    fun `dragging a tile back through its original order does not reset pending order before drop`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc, eth, sol))
        watchlists.setSort(listId, SortMode.PAIR_EXCHANGE)
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        val initial = vm.uiState.value.tiles.map { it.itemId }
        vm.moveTile(fromIndex = 0, toIndex = 1)
        advanceUntilIdle()
        assertEquals(SortMode.CUSTOM, vm.uiState.value.sort)

        // Dragging back through the starting order mid-gesture must keep the drag active and
        // must not flip back to the non-Custom sort before commitOrder().
        vm.moveTile(fromIndex = 1, toIndex = 0)
        advanceUntilIdle()
        assertEquals(initial, vm.uiState.value.tiles.map { it.itemId })
        assertEquals(SortMode.CUSTOM, vm.uiState.value.sort)

        vm.commitOrder()
        advanceUntilIdle()
        assertEquals(SortMode.CUSTOM, watchlists.watchlist(listId)?.sort)
        assertEquals(initial, vm.uiState.value.tiles.map { it.itemId })
    }

    @Test
    fun `shrink zeros comes from the app settings`() = runTest(dispatcher) {
        settings = FakeAppSettings(shrinkZeros = false)
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.shrinkZeros)

        settings.setShrinkZeros(true)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.shrinkZeros)
    }

    @Test
    fun `the refresh rate caps how often the tiles redraw`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc))
        val vm = viewModel()
        val prices = ArrayList<String?>()
        backgroundScope.launch { vm.uiState.collect { prices += it.tiles.firstOrNull()?.priceText } }
        advanceUntilIdle()

        // The first quote is never held back: an empty tile is worse than a slightly stale one.
        live.tickers.value = mapOf(btc to ticker(100.0))
        advanceUntilIdle()
        assertEquals("100", vm.uiState.value.tiles.single().priceText)

        // The next quote is not held either — one free frame per market, so a fresh price never
        // waits out a window — and *that* one opens the 5 s window the three ticks after it
        // collapse into.
        live.tickers.value = mapOf(btc to ticker(101.0))
        runCurrent()
        val redrawsBefore = prices.size
        live.tickers.value = mapOf(btc to ticker(102.0))
        advanceTimeBy(300)
        live.tickers.value = mapOf(btc to ticker(103.0))
        advanceTimeBy(300)
        live.tickers.value = mapOf(btc to ticker(104.0))
        advanceTimeBy(400)
        assertEquals("nothing may reach the grid inside the window", redrawsBefore, prices.size)

        advanceUntilIdle()
        assertEquals("104", vm.uiState.value.tiles.single().priceText)
        assertEquals(redrawsBefore + 1, prices.size)
    }

    @Test
    fun `the fastest rate lets every tick through`() = runTest(dispatcher) {
        settings = FakeAppSettings(watchlistRefreshMs = 1_000L)
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        live.tickers.value = mapOf(btc to ticker(100.0))
        advanceUntilIdle()
        assertEquals("100", vm.uiState.value.tiles.single().priceText)

        live.tickers.value = mapOf(btc to ticker(101.0))
        advanceTimeBy(1_100)
        assertEquals("101", vm.uiState.value.tiles.single().priceText)
    }

    @Test
    fun `switching watchlist mid-window paints the new tiles with their mini-charts`() = runTest(dispatcher) {
        val first = watchlists.ensureDefault()
        val second = watchlists.createWatchlist("Second")
        watchlists.addItems(first, listOf(btc))
        watchlists.addItems(second, listOf(sol))
        sparklines.setPoints(btc, 1f, 2f)
        sparklines.setPoints(sol, 3f, 4f)
        live.tickers.value = mapOf(btc to ticker(100.0), sol to ticker(20.0, sol))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()
        assertEquals(listOf(btc), vm.uiState.value.tiles.map { it.key })

        // A candle update opens a fresh 5 s window on the sparkline stream; the tab is switched
        // 1 s into it, which is where the throttle used to hold the new watchlist's mini-charts.
        sparklines.setPoints(btc, 1f, 3f)
        advanceTimeBy(1_000)
        vm.selectWatchlist(second)
        runCurrent()

        val tile = vm.uiState.value.tiles.single()
        assertEquals(sol, tile.key)
        assertEquals("20", tile.priceText)
        assertNotNull("the mini-chart must arrive with the price, not a window later", tile.spark)
    }

    @Test
    fun `the first fresh price after a resubscribe is not held for a window`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc))
        // What Room had on disk: the prices the grid paints before anything reaches the network.
        live.tickers.value = mapOf(btc to ticker(100.0))
        val vm = viewModel()
        collectState(vm)
        runCurrent()
        assertEquals("100", vm.uiState.value.tiles.single().priceText)

        // The exchange answers 1 s into the 5 s window that stale value opened.
        advanceTimeBy(1_000)
        live.tickers.value = mapOf(btc to ticker(101.0))
        runCurrent()

        assertEquals("101", vm.uiState.value.tiles.single().priceText)
        assertEquals("no window may be spent on prices the user is already looking at", 1_000L, testScheduler.currentTime)
    }

    @Test
    fun `a tick that draws nothing leaves the free frame to the fresh price`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc))
        live.tickers.value = mapOf(btc to ticker(100.0))
        val vm = viewModel()
        collectState(vm)
        runCurrent()
        assertEquals("100", vm.uiState.value.tiles.single().priceText)

        // A ticker stream pushes an update roughly once a second whether or not a trade happened:
        // a new exchange timestamp on an unchanged price draws nothing and must cost nothing.
        advanceTimeBy(400)
        live.tickers.value = mapOf(btc to ticker(100.0).copy(timestamp = 1_000L))
        runCurrent()

        advanceTimeBy(400)
        live.tickers.value = mapOf(btc to ticker(101.0))
        runCurrent()

        assertEquals("101", vm.uiState.value.tiles.single().priceText)
        assertEquals(800L, testScheduler.currentTime)
    }

    @Test
    fun `each tile's first fresh price arrives without waiting for the others`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc, eth))
        live.tickers.value = mapOf(btc to ticker(100.0), eth to ticker(100.0, eth))
        val vm = viewModel()
        collectState(vm)
        runCurrent()

        // One market's answer must not spend the free frame of the market next to it.
        advanceTimeBy(500)
        live.tickers.value = mapOf(btc to ticker(101.0), eth to ticker(100.0, eth))
        runCurrent()
        advanceTimeBy(500)
        live.tickers.value = mapOf(btc to ticker(101.0), eth to ticker(101.0, eth))
        runCurrent()

        val prices = vm.uiState.value.tiles.associate { it.key to it.priceText }
        assertEquals("101", prices[btc])
        assertEquals("101", prices[eth])
        assertEquals(1_000L, testScheduler.currentTime)
    }

    @Test
    fun `daily context is labelled and never supplies an intraday change`() = runTest(dispatcher) {
        val main = watchlists.ensureDefault()
        val key = MarketIndex.TOTAL3.key
        watchlists.addItems(main, listOf(key, btc))
        val month = FloatArray(31) { 900f - it * 5 }
        sparklines.setPoints(key, *month)
        sparklines.setPoints(btc, 1f, 2f)
        val tick = ticker(750.0, key).copy(changePct24h = null)
        live.tickers.value = mapOf(key to tick, btc to ticker(2.0).copy(changePct24h = -30.0))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()
        fun indexTile() = vm.uiState.value.tiles.single { it.key == key }
        val tile = indexTile()
        assertTrue(sparklines.starts.contains(key to SparkPeriod.DAYS_30))
        assertTrue(sparklines.starts.contains(btc to SparkPeriod.HOURS_24))
        assertEquals(2, vm.uiState.value.tiles.single { it.key == btc }.spark!!.size)
        assertTrue(tile.spark!!.contentEquals(month))
        assertTrue(tile.statusLabel!!.endsWith("30D chart"))
        assertTrue(tile.statusDescription.contains("24 hours unavailable"))
        assertFalse(tile.sparkMatchesPeriod)
        assertNull(tile.changeText)
        assertNull(tile.highText)
        assertNull(tile.lowText)

        vm.setSort(SortMode.CHANGE)
        advanceUntilIdle()
        assertEquals(listOf(btc, key), vm.uiState.value.tiles.map { it.key })

        // The last day can rise even when the month falls.
        live.tickers.value = mapOf(key to tick.copy(changePct24h = 1.0), btc to ticker(2.0))
        advanceUntilIdle()
        assertEquals("+1.00%", indexTile().changeText)
        assertTrue(indexTile().isUp)
        assertFalse(indexTile().sparkMatchesPeriod)
        vm.setPeriod(SparkPeriod.HOUR_1)
        advanceUntilIdle()
        assertNull(indexTile().changeText)
        assertEquals(31, indexTile().spark!!.size)
        assertEquals(SparkPeriod.HOUR_1, sparklines.starts.last { it.first == btc }.second)
        assertEquals(SparkPeriod.DAYS_30, sparklines.starts.last { it.first == key }.second)

        vm.setPeriod(SparkPeriod.DAYS_7)
        sparklines.setPoints(key, *month.takeLast(8).toFloatArray())
        advanceUntilIdle()
        assertEquals(SparkPeriod.DAYS_7, sparklines.starts.last { it.first == key }.second)
        assertEquals("-4.46%", indexTile().changeText)
        assertTrue(indexTile().sparkMatchesPeriod)
        assertTrue(indexTile().statusLabel!!.endsWith("7D chart"))
        vm.setPeriod(SparkPeriod.DAYS_30)
        sparklines.setPoints(key, *month)
        advanceUntilIdle()
        assertEquals("-16.67%", indexTile().changeText)
        assertTrue(indexTile().sparkMatchesPeriod)
    }

    @Test
    fun `a cached index preview needs three readings and reports only the available days`() = runTest(dispatcher) {
        val main = watchlists.ensureDefault()
        val alts = watchlists.createWatchlist("Indices")
        val key = MarketIndex.BTC_D.key
        val short = MarketIndex.ETH_D.key
        watchlists.addItems(main, listOf(btc))
        watchlists.addItems(alts, listOf(key, short))
        sparklines.setPoints(key, 53f, 55f, 54f, 52f)
        sparklines.setPoints(short, 10f, 9f)
        live.tickers.value = mapOf(short to ticker(9.0, short))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()
        var preview: WatchlistPageUiState? = null
        val previewJob = backgroundScope.launch { vm.previewPageState(alts).collect { preview = it } }
        runCurrent()
        advanceUntilIdle()
        val tile = preview!!.tiles.single { it.key == key }
        assertEquals("Cached · 3D chart", tile.statusLabel)
        assertEquals("52.00%", tile.priceText)
        assertNull(tile.changeText)
        assertEquals(4, tile.spark!!.size)
        val other = preview!!.tiles.single { it.key == short }
        assertEquals("Cached", other.statusLabel)
        assertNull(other.spark)
        assertEquals("+1.00%", other.changeText)
        assertEquals(0, sparklines.startsFor(key))
        previewJob.cancel()
    }

    @Test
    fun `the mini-chart's last point follows the live price`() = runTest(dispatcher) {
        val listId = watchlists.ensureDefault()
        watchlists.addItems(listId, listOf(btc))
        sparklines.setPoints(btc, 1f, 2f)
        live.tickers.value = mapOf(btc to ticker(3.0))
        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()

        assertEquals(3f, vm.uiState.value.tiles.single().spark!!.last(), 0f)
    }

    @Test
    fun `neighbor preview renders cached tiles without subscribing to its markets or sparklines`() = runTest(dispatcher) {
        val main = watchlists.ensureDefault()
        val alts = watchlists.createWatchlist("Alts")
        watchlists.addItems(main, listOf(btc))
        watchlists.addItems(alts, listOf(eth))
        live.tickers.value = mapOf(btc to ticker(101.0), eth to ticker(202.0, eth))
        sparklines.setPoints(btc, 1f, 2f)
        sparklines.setPoints(eth, 3f, 4f)

        val vm = viewModel()
        collectState(vm)
        advanceUntilIdle()
        var preview: WatchlistPageUiState? = null
        val previewJob = backgroundScope.launch { vm.previewPageState(alts).collect { preview = it } }
        runCurrent()
        advanceUntilIdle()

        assertNotNull(preview)
        assertEquals(alts, preview!!.watchlistId)
        assertEquals(listOf(eth), preview!!.tiles.map { it.key })
        assertEquals(listOf(3f, 202f), preview!!.tiles.single().spark!!.toList())
        assertTrue(live.observedKeySets.isNotEmpty())
        assertTrue(live.observedKeySets.none { eth in it })
        assertEquals(setOf(btc), sparklines.active)
        assertEquals(0, sparklines.startsFor(eth))

        previewJob.cancel()
    }

    private fun ticker(last: Double, key: MarketKey = btc) =
        Ticker(key = key, last = last, changePct24h = 1.0, timestamp = 0L)

    private fun viewModel(
        nowEpochMs: () -> Long = System::currentTimeMillis,
        outcomeRolloverRetryMs: Long = 300_000L,
    ) = WatchlistViewModel(
        watchlistRepository = watchlists,
        marketRepository = markets,
        sparklineRepository = sparklines,
        marketDataRepository = live,
        settingsStore = settings,
        marketCatalogRefreshSignals = emptyFlow(),
        nowEpochMs = nowEpochMs,
        outcomeRolloverRetryMs = outcomeRolloverRetryMs,
    )

    private fun dailyOutcome(
        key: MarketKey,
        outcomeId: String,
        side: String,
        expiresAt: Long,
        seriesId: String,
    ) = Market(
        key = key,
        nativeSymbol = "#${outcomeId}${if (side == "No") 1 else 0}",
        pricePrecision = 4,
        instrumentKind = InstrumentKind.OUTCOME,
        displayName = "BTC binary · $side",
        description = "class:priceBinary|underlying:BTC|expiry:$expiresAt|targetPrice:63330|period:1d",
        outcomeId = outcomeId,
        outcomeSide = side,
        expiresAt = expiresAt,
        rolloverSeriesId = seriesId,
    )

    /** `uiState` is `WhileSubscribed`, so every test needs a collector that outlives the body. */
    private fun TestScope.collectState(vm: WatchlistViewModel) {
        backgroundScope.launch { vm.uiState.collect { } }
    }

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1_000
    }
}
