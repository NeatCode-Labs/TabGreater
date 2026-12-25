package com.neatcode.tabgreater.core.data.repo

import com.neatcode.tabgreater.core.exchange.DerivativesData
import com.neatcode.tabgreater.core.exchange.ExchangeAdapter
import com.neatcode.tabgreater.core.exchange.ExchangeRegistry
import com.neatcode.tabgreater.core.exchange.binance.BinanceFuturesData
import com.neatcode.tabgreater.core.model.AssetClass
import com.neatcode.tabgreater.core.model.BinanceFuturesMetrics
import com.neatcode.tabgreater.core.model.BinanceFuturesPrice
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.DerivativesMetrics
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `observeSparkline` must never complete: `observeEach` subscribes one flow per market key and
 * does not re-subscribe a finished one, so a completion silently kills the tile's sparkline for
 * the rest of the session (review finding 2).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomSparklineRepositoryTest {

    private val key = MarketKey("binance:BTC/EUR")
    private val candleDao = FakeCandleDao()
    private val markets = FakeMarketRepository()

    @Test
    fun `emits the cached window before touching the network`() = runTest {
        val now = System.currentTimeMillis()
        candleDao.upsertAll(
            (0 until 4).map { candleEntity(key.value, now - (3L - it) * PERIOD.timeframe.millis, PERIOD.timeframe.id) },
        )
        markets.publish(market(key.value))
        val adapter = RecordingAdapter(ExchangeId.BINANCE, ohlcv = listOf(candle(now, 9.0)))
        val repository = repository(adapter)

        val emissions = mutableListOf<Sparkline>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observeSparkline(key, PERIOD).toList(emissions)
        }
        runCurrent()

        assertEquals(4, emissions.first().points.size)
        assertEquals(HistoryState.CACHED, emissions.first().history)
        // A fresh-looking disk timestamp is not proof that this process has verified the window.
        assertEquals(1, adapter.ohlcvCalls)
        assertEquals(HistoryState.VERIFIED, emissions.last().history)
        assertEquals(9.0, emissions.last().lastClose!!, 0.0)
    }

    @Test
    fun `an unknown market keeps the cache, retries and recovers`() = runTest {
        val now = System.currentTimeMillis()
        val adapter = RecordingAdapter(
            ExchangeId.BINANCE,
            ohlcv = listOf(candle(now - 2 * PERIOD.timeframe.millis, 1.0), candle(now - PERIOD.timeframe.millis, 2.0), candle(now, 3.0)),
        )
        val repository = repository(adapter)

        val emissions = mutableListOf<Sparkline>()
        var completed = false
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observeSparkline(key, PERIOD).onCompletion { completed = true }.toList(emissions)
        }
        runCurrent()

        // Offline first use: the market cannot be resolved, but the flow stays alive on the cache.
        assertEquals(1, emissions.size)
        assertTrue(emissions.single().isEmpty)
        assertEquals(1, markets.refreshCalls)
        assertEquals(0, adapter.ohlcvCalls)
        assertTrue(job.isActive)
        assertFalse(completed)

        // Nothing changes while the market stays unknown, but the retry keeps asking.
        advanceTimeBy(RETRY_MS + 1)
        runCurrent()
        assertEquals(1, emissions.size)
        assertEquals(2, markets.refreshCalls)

        // The instrument list finally arrives: the same subscription picks the market up.
        markets.publish(market(key.value))
        advanceTimeBy(RETRY_MS + 1)
        runCurrent()

        assertEquals(2, emissions.size)
        assertEquals(3, emissions.last().points.size)
        assertEquals(1, adapter.ohlcvCalls)
        assertTrue(job.isActive)
        assertFalse(completed)
    }

    @Test
    fun `a missing adapter emits the cache and stays subscribed`() = runTest {
        candleDao.upsertAll(listOf(candleEntity(key.value, 1L, PERIOD.timeframe.id)))
        val repository = repository(RecordingAdapter(ExchangeId.GATE))

        val emissions = mutableListOf<Sparkline>()
        var completed = false
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observeSparkline(key, PERIOD).onCompletion { completed = true }.toList(emissions)
        }
        runCurrent()
        advanceTimeBy(10 * RETRY_MS)
        runCurrent()

        assertEquals(1, emissions.size)
        assertEquals(0, markets.refreshCalls)
        assertTrue(job.isActive)
        assertFalse(completed)
    }

    @Test
    fun `an archived market keeps its cached sparkline without network requests`() = runTest {
        val now = System.currentTimeMillis()
        candleDao.upsertAll(listOf(candleEntity(key.value, now, PERIOD.timeframe.id)))
        markets.publish(market(key.value).copy(active = false))
        val adapter = RecordingAdapter(ExchangeId.BINANCE)
        val repository = repository(adapter)

        repository.refresh(listOf(key), PERIOD)
        assertEquals(0, adapter.ohlcvCalls)
        assertEquals(1.5, repository.cached(key, PERIOD).lastClose!!, 0.0)

        val emissions = mutableListOf<Sparkline>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observeSparkline(key, PERIOD).toList(emissions)
        }
        runCurrent()
        assertEquals(0, adapter.ohlcvCalls)
        assertEquals(0, adapter.watchCalls)
        assertEquals(1.5, emissions.first().lastClose!!, 0.0)
    }

    @Test
    fun `TradFi weekend snapshot anchors to Friday bars instead of returning empty`() = runTest {
        val aapl = MarketKey("gate:PERP_AAPL/USDT")
        val fridayEnd = 1_780_000_000_000L
        val sundayNow = fridayEnd + 48L * 3_600_000L
        markets.publish(market(aapl.value).copy(tradingSchedule = MarketHours.TRADFI_SESSION))
        val step = SparkPeriod.HOUR_1.timeframe.millis
        candleDao.upsertAll(
            listOf(
                candleEntity(aapl.value, fridayEnd - 2 * step, SparkPeriod.HOUR_1.timeframe.id).copy(open = 210.0, close = 212.0),
                candleEntity(aapl.value, fridayEnd - step, SparkPeriod.HOUR_1.timeframe.id).copy(open = 212.0, close = 214.0),
                candleEntity(aapl.value, fridayEnd, SparkPeriod.HOUR_1.timeframe.id).copy(open = 214.0, close = 215.0),
            ),
        )
        val repository = RoomSparklineRepository(
            candleDao, markets, ExchangeRegistry(listOf(RecordingAdapter(ExchangeId.GATE))),
            epoch = { sundayNow },
        )

        val spark = repository.cached(aapl, SparkPeriod.HOUR_1)
        assertEquals(3, spark.points.size)
        assertEquals(215.0, spark.lastClose!!, 1e-9)
        assertFalse(spark.forming)
    }

    @Test
    fun `Gate TradFi perpetual fetches and caches INDEX candles without polluting LAST cache`() = runTest {
        val eurusd = MarketKey("gate:PERP_EUR/USDT")
        val now = 1_780_000_000_000L
        val step = PERIOD.timeframe.millis
        markets.publish(tradFiPerp(eurusd))
        // Pre-seed LAST candles under the plain timeframe key to ensure complete isolation.
        candleDao.upsertAll(
            listOf(
                candleEntity(eurusd.value, now - 2 * step, PERIOD.timeframe.id).copy(open = 1.90, high = 1.95, low = 1.85, close = 1.91),
                candleEntity(eurusd.value, now - step, PERIOD.timeframe.id).copy(open = 1.91, high = 1.96, low = 1.86, close = 1.92),
            ),
        )
        val indexStream = MutableSharedFlow<Candle>(extraBufferCapacity = 4)
        val lastStream = MutableSharedFlow<Candle>(extraBufferCapacity = 4)
        val adapter = RecordingDerivativesAdapter(
            id = ExchangeId.GATE,
            ohlcv = listOf(candle(now - step, 9.99), candle(now, 9.98)),
            indexCandles = listOf(
                candle(now - 2 * step, 1.0800, volume = 0.0),
                candle(now - step, 1.0820, volume = 0.0),
                candle(now, 1.0850, volume = 0.0),
            ),
            klines = lastStream,
            indexStream = indexStream,
        )
        val repository = RoomSparklineRepository(
            candleDao, markets, ExchangeRegistry(listOf(adapter)),
            epoch = { now },
        )

        val emissions = mutableListOf<Sparkline>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observeSparkline(eurusd, PERIOD).toList(emissions)
        }
        runCurrent()

        assertEquals(0, adapter.ohlcvCalls)
        assertEquals(1, adapter.priceCandleCalls)
        assertEquals(listOf(PriceBasis.INDEX), adapter.requestedBases)
        assertEquals(0, adapter.watchLastCalls)
        assertEquals(1, adapter.watchPriceCalls)
        assertEquals(listOf(PriceBasis.INDEX), adapter.watchedBases)

        val verified = emissions.last()
        assertEquals(PriceBasis.INDEX, verified.priceBasis)
        assertEquals(HistoryState.VERIFIED, verified.history)
        assertEquals(1.0850, verified.lastClose!!, 1e-9)
        assertNull(verified.volume)

        // LAST candles in Room remain untouched and isolated from INDEX candles.
        val lastRows = candleDao.latest(eurusd.value, PERIOD.timeframe.id, 10)
        assertEquals(listOf(1.92, 1.91), lastRows.map { it.close })
        val indexRows = candleDao.latest(eurusd.value, candleCacheTimeframe(PERIOD.timeframe, PriceBasis.INDEX), 10)
        assertEquals(listOf(1.0850, 1.0820, 1.0800), indexRows.map { it.close })

        // Emitting on the LAST kline stream cannot affect the INDEX sparkline; INDEX stream updates it.
        lastStream.emit(candle(now, 9.99, volume = 50.0))
        runCurrent()
        assertEquals(1.0850, emissions.last().lastClose!!, 1e-9)

        indexStream.emit(candle(now, 1.0875, volume = 0.0))
        runCurrent()
        assertEquals(1.0875, emissions.last().lastClose!!, 1e-9)
        assertEquals(PriceBasis.INDEX, emissions.last().priceBasis)
        assertEquals(listOf(1.92, 1.91), candleDao.latest(eurusd.value, PERIOD.timeframe.id, 10).map { it.close })
    }

    @Test
    fun `Binance TradFi perpetual fetches INDEX candles and skips both LAST and polling streams`() = runTest {
        val xau = MarketKey("binance:PERP_XAU/USDT")
        val now = 1_780_000_000_000L
        val step = PERIOD.timeframe.millis
        markets.publish(tradFiPerp(xau))
        candleDao.upsertAll(
            listOf(
                candleEntity(xau.value, now - step, PERIOD.timeframe.id).copy(open = 2500.0, high = 2510.0, low = 2490.0, close = 2505.0),
            ),
        )
        val adapter = RecordingBinanceFuturesAdapter(
            indexCandles = listOf(
                candle(now - step, 2600.0, volume = 0.0),
                candle(now, 2610.0, volume = 0.0),
            ),
        )
        val repository = RoomSparklineRepository(
            candleDao, markets, ExchangeRegistry(listOf(adapter)),
            epoch = { now },
        )

        val emissions = mutableListOf<Sparkline>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observeSparkline(xau, PERIOD).toList(emissions)
        }
        runCurrent()

        assertEquals(0, adapter.ohlcvCalls)
        assertEquals(1, adapter.priceCandleCalls)
        assertEquals(listOf(PriceBasis.INDEX), adapter.requestedBases)
        assertEquals(0, adapter.watchLastCalls)
        assertEquals(0, adapter.watchPriceCalls)

        val verified = emissions.last()
        assertEquals(PriceBasis.INDEX, verified.priceBasis)
        assertEquals(HistoryState.VERIFIED, verified.history)
        assertEquals(2610.0, verified.lastClose!!, 1e-9)
        assertNull(verified.volume)

        // Pre-existing LAST cache row stays untouched; INDEX cache lives under isolated timeframe key.
        assertEquals(listOf(2505.0), candleDao.latest(xau.value, PERIOD.timeframe.id, 10).map { it.close })
        assertEquals(
            listOf(2610.0, 2600.0),
            candleDao.latest(xau.value, candleCacheTimeframe(PERIOD.timeframe, PriceBasis.INDEX), 10).map { it.close },
        )
    }

    @Test
    fun `cached reads isolated INDEX rows for TradFi perpetuals and ignores LAST rows`() = runTest {
        val aapl = MarketKey("gate:PERP_AAPL/USDT")
        val fridayEnd = 1_780_000_000_000L
        val sundayNow = fridayEnd + 48L * 3_600_000L
        val step = SparkPeriod.HOUR_1.timeframe.millis
        markets.publish(tradFiPerp(aapl))
        candleDao.upsertAll(
            listOf(
                candleEntity(aapl.value, fridayEnd - step, SparkPeriod.HOUR_1.timeframe.id).copy(open = 100.0, high = 101.0, low = 99.0, close = 100.5),
                candleEntity(aapl.value, fridayEnd, SparkPeriod.HOUR_1.timeframe.id).copy(open = 100.5, high = 102.0, low = 100.0, close = 101.0),
                candleEntity(aapl.value, fridayEnd - step, candleCacheTimeframe(SparkPeriod.HOUR_1.timeframe, PriceBasis.INDEX))
                    .copy(open = 210.0, high = 213.0, low = 209.0, close = 212.0, volume = 0.0),
                candleEntity(aapl.value, fridayEnd, candleCacheTimeframe(SparkPeriod.HOUR_1.timeframe, PriceBasis.INDEX))
                    .copy(open = 212.0, high = 216.0, low = 211.0, close = 215.0, volume = 0.0),
            ),
        )
        val repository = RoomSparklineRepository(
            candleDao, markets, ExchangeRegistry(listOf(RecordingDerivativesAdapter(ExchangeId.GATE))),
            epoch = { sundayNow },
        )

        val spark = repository.cached(aapl, SparkPeriod.HOUR_1)
        assertEquals(PriceBasis.INDEX, spark.priceBasis)
        assertEquals(215.0, spark.lastClose!!, 1e-9)
        assertNull(spark.volume)
        assertFalse(spark.forming)
    }

    @Test
    fun `Hyperliquid TradFi and non-TradFi derivatives stay on LAST fetchOHLCV`() = runTest {
        val hlStock = MarketKey("hyperliquid:NVDA/USD")
        val gateCryptoPerp = MarketKey("gate:PERP_BTC/USDT")
        val now = 1_780_000_000_000L
        val step = PERIOD.timeframe.millis
        markets.publish(
            market(hlStock.value).copy(
                instrumentKind = InstrumentKind.PERPETUAL,
                tradingSchedule = MarketHours.TRADFI_SESSION,
            ),
        )
        markets.publish(
            market(gateCryptoPerp.value).copy(
                instrumentKind = InstrumentKind.PERPETUAL,
                tradingSchedule = MarketHours.ALWAYS_24_7,
            ),
        )
        val hlAdapter = RecordingAdapter(
            ExchangeId.HYPERLIQUID,
            ohlcv = listOf(candle(now - step, 140.0), candle(now, 142.0)),
        )
        val gateAdapter = RecordingDerivativesAdapter(
            ExchangeId.GATE,
            ohlcv = listOf(candle(now - step, 95_000.0), candle(now, 96_000.0)),
            indexCandles = listOf(candle(now - step, 1.0, volume = 0.0), candle(now, 1.0, volume = 0.0)),
        )
        val repository = RoomSparklineRepository(
            candleDao, markets, ExchangeRegistry(listOf(hlAdapter, gateAdapter)),
            epoch = { now },
        )

        repository.refresh(listOf(hlStock, gateCryptoPerp), PERIOD)

        assertEquals(1, hlAdapter.ohlcvCalls)
        val hlSpark = repository.cached(hlStock, PERIOD)
        assertEquals(PriceBasis.LAST, hlSpark.priceBasis)
        assertEquals(142.0, hlSpark.lastClose!!, 1e-9)

        assertEquals(1, gateAdapter.ohlcvCalls)
        assertEquals(0, gateAdapter.priceCandleCalls)
        val btcSpark = repository.cached(gateCryptoPerp, PERIOD)
        assertEquals(PriceBasis.LAST, btcSpark.priceBasis)
        assertEquals(96_000.0, btcSpark.lastClose!!, 1e-9)
    }

    @Test
    fun `cold start switches from LAST to INDEX once TradFi market metadata arrives`() = runTest {
        val nas100 = MarketKey("gate:PERP_NAS100/USDT")
        val now = 1_780_000_000_000L
        val step = PERIOD.timeframe.millis
        // Pre-seed stale LAST bars before the market catalogue is loaded.
        candleDao.upsertAll(
            listOf(
                candleEntity(nas100.value, now - step, PERIOD.timeframe.id).copy(open = 19000.0, high = 19100.0, low = 18900.0, close = 19050.0),
                candleEntity(nas100.value, now, PERIOD.timeframe.id).copy(open = 19050.0, high = 19150.0, low = 19000.0, close = 19100.0),
            ),
        )
        val adapter = RecordingDerivativesAdapter(
            ExchangeId.GATE,
            indexCandles = listOf(
                candle(now - step, 21000.0, volume = 0.0),
                candle(now, 21050.0, volume = 0.0),
            ),
        )
        val repository = RoomSparklineRepository(
            candleDao, markets, ExchangeRegistry(listOf(adapter)),
            epoch = { now },
        )

        val emissions = mutableListOf<Sparkline>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observeSparkline(nas100, PERIOD).toList(emissions)
        }
        runCurrent()
        assertEquals(PriceBasis.LAST, emissions.first().priceBasis)

        markets.publish(tradFiPerp(nas100))
        advanceTimeBy(RETRY_MS + 1)
        runCurrent()

        val latest = emissions.last()
        assertEquals(PriceBasis.INDEX, latest.priceBasis)
        assertEquals(HistoryState.VERIFIED, latest.history)
        assertEquals(21050.0, latest.lastClose!!, 1e-9)
        assertEquals(0, adapter.ohlcvCalls)
        assertEquals(1, adapter.priceCandleCalls)
        // Old LAST rows remain intact and did not leak into the INDEX window.
        assertEquals(listOf(19100.0, 19050.0), candleDao.latest(nas100.value, PERIOD.timeframe.id, 10).map { it.close })
    }

    private fun tradFiPerp(key: MarketKey): Market = market(key.value).copy(
        instrumentKind = InstrumentKind.PERPETUAL,
        tradingSchedule = MarketHours.TRADFI_SESSION,
    )

    private fun repository(vararg adapters: ExchangeAdapter) =
        RoomSparklineRepository(candleDao, markets, ExchangeRegistry(adapters.toList()))

    private fun candle(openTime: Long, close: Double, volume: Double = 1.0) =
        Candle(openTime = openTime, open = close, high = close, low = close, close = close, volume = volume)

    private companion object {
        val PERIOD = SparkPeriod.HOURS_24

        /** Mirrors `RoomSparklineRepository.RETRY_MS`. */
        const val RETRY_MS = 60_000L
    }
}

/** [MarketRepository] whose instrument list can be published mid-test, counting refresh calls. */
private class FakeMarketRepository : MarketRepository {
    private val known = LinkedHashMap<MarketKey, Market>()

    var refreshCalls: Int = 0
        private set

    fun publish(market: Market) {
        known[market.key] = market
    }

    override suspend fun refreshMarkets(exchange: ExchangeId, force: Boolean): Result<Unit> {
        refreshCalls++
        return Result.success(Unit)
    }

    override suspend fun refreshAll(force: Boolean) = Unit

    override suspend fun getMarket(key: MarketKey): Market? = known[key]

    override suspend fun getMarkets(keys: Collection<MarketKey>): Map<MarketKey, Market> =
        keys.mapNotNull { key -> known[key]?.let { key to it } }.toMap()

    override suspend fun searchPage(
            query: String, limit: Int, offset: Int, instrumentKind: InstrumentKind?, exchange: ExchangeId?,
    ): List<Market> = emptyList()
}

/** [FakeExchangeAdapter] with a canned OHLCV response and kline stream. */
private class RecordingAdapter(
    id: ExchangeId,
    private val ohlcv: List<Candle> = emptyList(),
    private val klines: Flow<Candle> = emptyFlow(),
) : ExchangeAdapter by FakeExchangeAdapter(id) {

    var ohlcvCalls: Int = 0
        private set
    var watchCalls: Int = 0
        private set

    override suspend fun fetchOHLCV(
        market: Market,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> {
        ohlcvCalls++
        return ohlcv
    }

    override fun watchKlines(market: Market, timeframe: Timeframe): Flow<Candle> {
        watchCalls++
        return klines
    }
}

/** Derivatives adapter like GateAdapter (WebSocket-backed `watchPriceCandles`). */
private class RecordingDerivativesAdapter(
    id: ExchangeId,
    private val ohlcv: List<Candle> = emptyList(),
    private val indexCandles: List<Candle> = emptyList(),
    private val klines: Flow<Candle> = emptyFlow(),
    private val indexStream: Flow<Candle> = emptyFlow(),
) : ExchangeAdapter by FakeExchangeAdapter(id), DerivativesData {

    var ohlcvCalls: Int = 0
        private set
    var priceCandleCalls: Int = 0
        private set
    var watchLastCalls: Int = 0
        private set
    var watchPriceCalls: Int = 0
        private set
    val requestedBases = mutableListOf<PriceBasis>()
    val watchedBases = mutableListOf<PriceBasis>()

    override suspend fun fetchOHLCV(
        market: Market,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> {
        ohlcvCalls++
        return ohlcv
    }

    override fun watchKlines(market: Market, timeframe: Timeframe): Flow<Candle> {
        watchLastCalls++
        return klines
    }

    override fun watchMetrics(market: Market): Flow<DerivativesMetrics> = emptyFlow()

    override suspend fun fetchPriceCandles(
        market: Market,
        source: PriceBasis,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> {
        priceCandleCalls++
        requestedBases += source
        return indexCandles
    }

    override fun watchPriceCandles(market: Market, source: PriceBasis, timeframe: Timeframe): Flow<Candle> {
        watchPriceCalls++
        watchedBases += source
        return indexStream
    }
}

/** Derivatives adapter like BinanceAdapter (implements [BinanceFuturesData], where live index candles poll REST). */
private class RecordingBinanceFuturesAdapter(
    private val ohlcv: List<Candle> = emptyList(),
    private val indexCandles: List<Candle> = emptyList(),
) : ExchangeAdapter by FakeExchangeAdapter(ExchangeId.BINANCE), BinanceFuturesData {

    var ohlcvCalls: Int = 0
        private set
    var priceCandleCalls: Int = 0
        private set
    var watchLastCalls: Int = 0
        private set
    var watchPriceCalls: Int = 0
        private set
    val requestedBases = mutableListOf<PriceBasis>()

    override suspend fun fetchOHLCV(
        market: Market,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> {
        ohlcvCalls++
        return ohlcv
    }

    override fun watchKlines(market: Market, timeframe: Timeframe): Flow<Candle> {
        watchLastCalls++
        return emptyFlow()
    }

    override fun watchFuturesMetrics(market: Market): Flow<BinanceFuturesMetrics> = emptyFlow()

    override suspend fun fetchFuturesPriceCandles(
        market: Market,
        source: BinanceFuturesPrice,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<Candle> {
        priceCandleCalls++
        requestedBases += source.toPriceBasis()
        return indexCandles
    }

    override fun watchFuturesPriceCandles(
        market: Market,
        source: BinanceFuturesPrice,
        timeframe: Timeframe,
    ): Flow<Candle> {
        watchPriceCalls++
        return emptyFlow()
    }

    override suspend fun fetchOpenInterestHistory(
        market: Market,
        timeframe: Timeframe,
        endTime: Long?,
        limit: Int,
    ): List<BinanceOpenInterest> = emptyList()
}
