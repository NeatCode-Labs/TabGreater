package com.neatcode.tabgreater.core.data.repo

import android.os.SystemClock
import android.util.Log
import com.neatcode.tabgreater.core.data.db.CandleDao
import com.neatcode.tabgreater.core.data.popular.MarketIndexAdapter
import com.neatcode.tabgreater.core.exchange.*
import com.neatcode.tabgreater.core.exchange.binance.BinanceFuturesData
import com.neatcode.tabgreater.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

/** One candle session per market/period; disk changes and network results reach existing observers. */
class RoomSparklineRepository(
    private val candleDao: CandleDao,
    private val markets: MarketRepository,
    private val registry: ExchangeRegistry,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val epoch: () -> Long = System::currentTimeMillis,
) : SparklineRepository {
    private data class Key(val market: MarketKey, val period: SparkPeriod)

    private class Session(
        val key: Key,
        initial: List<Candle>,
        context: CoroutineContext,
        initialSchedule: MarketHours = MarketHours.ALWAYS_24_7,
        initialPriceBasis: PriceBasis = PriceBasis.LAST,
    ) {
        val owner = SupervisorJob()
        // Never inherit Dispatchers.Main onto a session scope; keep test dispatchers intact for runTest.
        val scope = CoroutineScope(backgroundContext(context) + owner)
        val lock = Mutex()
        val flights = SingleFlight<Unit, Boolean>()
        val window = initial.toMutableList()
        val revisions = mutableMapOf<Long, Long>()
        val pendingPersist = linkedMapOf<Long, Candle>()
        var lastPersistAt = 0L
        var tradingSchedule: MarketHours = initialSchedule
        var priceBasis: PriceBasis = initialPriceBasis
        val basisFlow = MutableStateFlow(initialPriceBasis)
        var version = 0L
        var refs = 0
        var started = false
        var recovery: Job? = null
        var nextRecoveryAt = 0L
        var refreshedAt = 0L
        var history = HistoryState.CACHED
        val state = MutableStateFlow(
            buildSparkline(initial, 0, initialPriceBasis).copy(history = HistoryState.CACHED),
        )
    }

    private val entriesLock = Mutex()
    private val entries = mutableMapOf<Key, Session>()
    private data class Retained(
        val bars: List<Candle>,
        val refreshedAt: Long,
        val history: HistoryState,
        val tradingSchedule: MarketHours = MarketHours.ALWAYS_24_7,
        val priceBasis: PriceBasis = PriceBasis.LAST,
    )
    // Data only: released sessions retain no jobs or HTTP owners. Also covers a failed Room write.
    private val retained = linkedMapOf<Key, Retained>()

    private suspend fun acquire(key: Key): Session {
        val context = currentCoroutineContext()
        // Fast path: already active in memory — no disk I/O under entriesLock.
        entriesLock.withLock {
            entries[key]?.let { existing ->
                existing.refs++
                return existing
            }
        }
        // Perform Room read outside entriesLock so other markets never block on SQLite I/O.
        val market = runCatching { markets.getMarket(key.market) }.getOrNull()
        val schedule = market?.tradingSchedule ?: MarketHours.ALWAYS_24_7
        val basis = sparkPriceBasis(market, registry.getOrNull(key.market.exchange))
        val diskBars = load(key, basis)
        return entriesLock.withLock {
            entries.getOrPut(key) {
                val saved = retained.remove(key)?.takeIf { it.priceBasis == basis }
                val bars = (diskBars + saved?.bars.orEmpty()).associateBy { it.openTime }.values.sortedBy { it.openTime }
                Session(key, bars, context, saved?.tradingSchedule ?: schedule, basis).also {
                    if (saved != null) {
                        it.refreshedAt = saved.refreshedAt
                        it.history = saved.history
                    }
                    publish(it)
                }
            }.also { it.refs++ }
        }
    }

    private suspend fun release(session: Session) = withContext(NonCancellable) {
        var flushBars: List<Candle> = emptyList()
        var flushBasis = PriceBasis.LAST
        var removed = false
        entriesLock.withLock {
            session.refs--
            if (session.refs == 0) {
                removed = true
                if (entries[session.key] === session) entries.remove(session.key)
                session.owner.cancel()
                session.lock.withLock {
                    flushBasis = session.priceBasis
                    if (session.pendingPersist.isNotEmpty()) {
                        flushBars = session.pendingPersist.values.toList()
                        session.pendingPersist.clear()
                    }
                    retained[session.key] = Retained(
                        session.window.toList(),
                        session.refreshedAt,
                        session.history,
                        session.tradingSchedule,
                        session.priceBasis,
                    )
                    while (retained.size > 128) retained.remove(retained.keys.first())
                }
            }
        }
        if (removed && flushBars.isNotEmpty()) {
            persist(session.key, flushBasis, flushBars)
        }
    }

    override fun observeSparkline(key: MarketKey, period: SparkPeriod): Flow<Sparkline> = flow {
        if (key.exchange == ExchangeId.INDICES) {
            val adapter = registry.getOrNull(key.exchange) as? MarketIndexAdapter
            emitAll(adapter?.observeSpark(key, period) ?: flowOf(Sparkline.EMPTY))
            return@flow
        }
        val session = acquire(Key(key, period))
        try {
            entriesLock.withLock {
                if (!session.started) {
                    session.started = true
                    start(session)
                }
            }
            emitAll(session.state)
        } finally { release(session) }
    }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun start(session: Session) {
        val key = session.key
        session.scope.launch {
            // Quiet markets still advance their time window and stop treating a closed bar as forming.
            while (isActive) { delay(5_000); session.lock.withLock { publish(session) } }
        }
        session.scope.launch {
            // Room also changes during an explicit refresh and during cache maintenance.
            while (isActive) {
                try {
                    session.basisFlow
                        .flatMapLatest { basis ->
                            candleDao.observeLatest(
                                key.market.value,
                                candleCacheTimeframe(key.period.timeframe, basis),
                                key.period.candles * 2,
                            ).distinctUntilChanged().map { rows -> basis to rows }
                        }
                        .collect { (basis, rows) ->
                            session.lock.withLock {
                                if (basis != session.priceBasis) return@withLock
                                var changed = false
                                for (bar in rows.asReversed().map { it.toModel() }) {
                                    // A disk replay has no authority over a value accepted in this session.
                                    if (bar.openTime !in session.revisions) {
                                        session.window.mergeCandle(bar, key.period.candles * 2)
                                        changed = true
                                    }
                                }
                                if (changed) publish(session)
                            }
                        }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.w(TAG, "candle cache read failed", e); delay(RETRY_MS) }
            }
        }
        val adapter = registry.getOrNull(key.market.exchange) ?: return
        session.scope.launch {
            var resolved: Market? = null
            while (isActive && resolved == null) {
                resolved = resolve(key.market)
                if (resolved == null) delay(RETRY_MS)
            }
            val market = resolved ?: return@launch
            val resolvedBasis = sparkPriceBasis(market, adapter)
            var basisChanged = false
            session.lock.withLock {
                val scheduleChanged = session.tradingSchedule != market.tradingSchedule
                basisChanged = switchBasisLocked(session, resolvedBasis)
                if (scheduleChanged) session.tradingSchedule = market.tradingSchedule
                if (scheduleChanged || basisChanged) publish(session)
            }
            if (basisChanged) session.basisFlow.value = resolvedBasis
            if (!market.active) return@launch
            val isTradFi = market.tradingSchedule == MarketHours.TRADFI_SESSION
            val needsRecovery = session.lock.withLock {
                val newest = session.window.lastOrNull()?.openTime
                session.history != HistoryState.VERIFIED || newest == null ||
                    (!isTradFi && epoch() - newest >= 2 * key.period.timeframe.millis)
            }
            if (needsRecovery) {
                requestRecovery(session, adapter)
            }
            launch {
                while (isActive) {
                    delay(SparklineRepository.REFRESH_INTERVAL_MS)
                    requestRecovery(session, adapter)
                }
            }
            // Binance has no index kline WebSocket (watchPriceCandles polls REST every 3 s per tile),
            // so Binance INDEX sparklines rely on periodic REST refresh + live ticker index updates
            // instead of polling per tile or subscribing to LAST klines.
            if (resolvedBasis == PriceBasis.INDEX && (adapter !is DerivativesData || adapter is BinanceFuturesData)) {
                return@launch
            }
            var attempts = 0
            while (isActive) {
                try {
                    val liveStream = if (resolvedBasis == PriceBasis.INDEX && adapter is DerivativesData) {
                        adapter.watchPriceCandles(market, PriceBasis.INDEX, key.period.timeframe)
                    } else {
                        adapter.watchKlines(market, key.period.timeframe)
                    }
                    liveStream.collect { candle ->
                        ensureActive()
                        if (!valid(candle)) return@collect
                        var gap = false
                        var toPersist: List<Candle> = emptyList()
                        val nowElapsed = elapsed()
                        session.lock.withLock {
                            if (session.priceBasis != resolvedBasis) return@withLock
                            val previous = session.window.lastOrNull()?.openTime
                            val hasTimeGap = previous != null && candle.openTime - previous > key.period.timeframe.millis
                            // Weekend/overnight breaks on TradFi sessions are expected, never INCOMPLETE.
                            gap = hasTimeGap && session.tradingSchedule != MarketHours.TRADFI_SESSION
                            session.version++
                            session.revisions[candle.openTime] = session.version
                            session.window.mergeCandle(candle, key.period.candles * 2)
                            if (gap) session.history = HistoryState.INCOMPLETE
                            publish(session)
                            session.pendingPersist[candle.openTime] = candle
                            val shouldFlush = candle.closed ||
                                session.lastPersistAt == 0L ||
                                nowElapsed - session.lastPersistAt >= PERSIST_DEBOUNCE_MS
                            if (shouldFlush) {
                                toPersist = session.pendingPersist.values.toList()
                                session.pendingPersist.clear()
                                session.lastPersistAt = nowElapsed
                            }
                        }
                        // Persist outside session.lock in a single atomic transaction.
                        if (toPersist.isNotEmpty()) persist(key, resolvedBasis, toPersist)
                        if (gap) requestRecovery(session, adapter, jittered = isTradFi)
                        attempts = 0
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    Log.w(TAG, "candle stream failed", e)
                    if (!e.canRetryAutomatically()) break
                }
                delay(retryDelay(attempts++))
            }
        }
    }

    private fun requestRecovery(session: Session, adapter: ExchangeAdapter, jittered: Boolean = false) {
        synchronized(session) {
            if (session.recovery?.isActive == true || elapsed() < session.nextRecoveryAt) return
            session.recovery = session.scope.launch {
                if (jittered) delay(kotlin.random.Random.nextLong(TRADFI_RECONNECT_JITTER_MIN_MS, TRADFI_RECONNECT_JITTER_MAX_MS))
                recover(session, adapter)
            }
        }
    }

    private suspend fun recover(session: Session, adapter: ExchangeAdapter) {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            try { refreshSession(session, adapter); return }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (!e.canRetryAutomatically() || attempt >= 5) {
                    session.nextRecoveryAt = if (e.canRetryAutomatically()) elapsed() + SparklineRepository.REFRESH_INTERVAL_MS else Long.MAX_VALUE
                    return
                }
                val pause = retryDelay(attempt++)
                val wait = maxOf(pause + kotlin.random.Random.nextLong(pause / 5 + 1), e.retryDelayMs())
                delay(wait)
            }
        }
    }

    override suspend fun refresh(keys: Collection<MarketKey>, period: SparkPeriod) {
        val failures = mutableListOf<Throwable>()
        for (key in keys.distinct()) {
            if (key.exchange == ExchangeId.INDICES) continue // Refreshed with the daily ranking.
            val adapter = registry.getOrNull(key.exchange) ?: continue
            val session = acquire(Key(key, period))
            try {
                val market = markets.getMarket(key) ?: run {
                    markets.refreshMarkets(key.exchange).getOrThrow()
                    markets.getMarket(key)
                } ?: throw ExchangeHttpException(key.exchange, 404, "Market is no longer available")
                if (!market.active) continue
                val basis = sparkPriceBasis(market, adapter)
                val basisChanged = session.lock.withLock {
                    session.tradingSchedule = market.tradingSchedule
                    switchBasisLocked(session, basis)
                }
                if (basisChanged) session.basisFlow.value = basis
                refreshSession(session, adapter)
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                session.lock.withLock { session.history = HistoryState.UNAVAILABLE; publish(session) }
                failures += e
            }
            finally { release(session) }
        }
        if (failures.isNotEmpty()) throw failures.first()
    }

    private suspend fun refreshSession(session: Session, adapter: ExchangeAdapter): Boolean =
        session.flights.run(Unit) {
            val key = session.key
            val currentMarket = markets.getMarket(key.market) ?: return@run false
            if (!currentMarket.active) return@run false
            val basis = sparkPriceBasis(currentMarket, adapter)
            var basisChanged = false
            val started = session.lock.withLock {
                session.tradingSchedule = currentMarket.tradingSchedule
                basisChanged = switchBasisLocked(session, basis)
                session.version
            }
            if (basisChanged) session.basisFlow.value = basis
            try {
                val fetched = if (basis == PriceBasis.INDEX && adapter is DerivativesData) {
                    adapter.fetchPriceCandles(currentMarket, PriceBasis.INDEX, key.period.timeframe, null, key.period.candles + 1)
                } else {
                    adapter.fetchOHLCV(currentMarket, key.period.timeframe, null, key.period.candles + 1)
                }.filter(::valid).distinctBy { it.openTime }.sortedBy { it.openTime }
                val toPersist: List<Candle>
                val ok = session.lock.withLock {
                    val accepted = fetched.filter { (session.revisions[it.openTime] ?: 0) <= started }
                    for (bar in accepted) {
                        session.version++
                        session.revisions[bar.openTime] = session.version
                        session.window.mergeCandle(bar, key.period.candles * 2)
                    }
                    session.refreshedAt = epoch()
                    session.nextRecoveryAt = 0L
                    session.history = if (fetched.isEmpty()) HistoryState.INCOMPLETE else HistoryState.VERIFIED
                    session.pendingPersist.clear()
                    session.lastPersistAt = elapsed()
                    publish(session)
                    toPersist = accepted
                    fetched.isNotEmpty()
                }
                if (toPersist.isNotEmpty()) persist(key, basis, toPersist)
                ok
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                session.lock.withLock { session.history = HistoryState.UNAVAILABLE; publish(session) }
                throw e
            }
        }

    private fun switchBasisLocked(session: Session, basis: PriceBasis): Boolean {
        if (session.priceBasis == basis) return false
        session.priceBasis = basis
        session.window.clear()
        session.revisions.clear()
        session.pendingPersist.clear()
        session.lastPersistAt = 0L
        session.refreshedAt = 0L
        session.history = HistoryState.CACHED
        return true
    }

    private fun sparkPriceBasis(market: Market?, adapter: ExchangeAdapter?): PriceBasis {
        if (market == null || adapter !is DerivativesData) return PriceBasis.LAST
        if (market.tradingSchedule != MarketHours.TRADFI_SESSION) return PriceBasis.LAST
        val isPerpetual = market.instrumentKind == InstrumentKind.PERPETUAL || market.key.base.startsWith("PERP_")
        return if (isPerpetual) PriceBasis.INDEX else PriceBasis.LAST
    }

    private fun publish(session: Session) {
        session.state.value = snapshot(
            session.key,
            session.window,
            session.refreshedAt,
            session.history,
            session.tradingSchedule,
            session.priceBasis,
        )
        val retained = session.window.mapTo(hashSetOf()) { it.openTime }
        session.revisions.keys.retainAll(retained)
    }

    private fun snapshot(
        key: Key,
        window: List<Candle>,
        refreshedAt: Long,
        history: HistoryState,
        tradingSchedule: MarketHours = MarketHours.ALWAYS_24_7,
        priceBasis: PriceBasis = PriceBasis.LAST,
    ): Sparkline {
        val step = key.period.timeframe.millis
        var end = (epoch() / step) * step
        var start = end - key.period.candles * step
        var bars = window.filter { it.openTime >= start && it.openTime < end + step }
        var anchoredToClosedSession = false
        // Over weekends/holidays, TradFi 1h/24h windows have <2 bars in wall-clock time; anchor to Friday's last bar.
        if (tradingSchedule == MarketHours.TRADFI_SESSION && bars.size < 2 && window.size >= 2) {
            val latestBar = window.lastOrNull { it.openTime <= end }
            if (latestBar != null) {
                end = latestBar.openTime
                start = end - key.period.candles * step
                bars = window.filter { it.openTime >= start && it.openTime <= end }
                anchoredToClosedSession = true
            }
        }
        val anchor = bars.firstOrNull()?.takeIf { it.openTime == start }?.open
            ?: window.lastOrNull { it.openTime < start }?.close
            ?: if (anchoredToClosedSession) bars.firstOrNull()?.open else null
        return buildSparkline(bars, refreshedAt, priceBasis).copy(
            firstClose = anchor,
            lastClose = bars.lastOrNull()?.close ?: window.lastOrNull { it.openTime <= end }?.close,
            history = history,
            lastOpenTime = bars.lastOrNull()?.openTime,
            forming = !anchoredToClosedSession && bars.lastOrNull()?.let { it.openTime >= end && it.openTime < end + step } == true,
            priceBasis = priceBasis,
        )
    }

    private suspend fun persist(key: Key, basis: PriceBasis, bars: List<Candle>) {
        if (bars.isEmpty()) return
        try {
            candleDao.upsertAndPrune(
                key = key.market.value,
                timeframe = candleCacheTimeframe(key.period.timeframe, basis),
                candles = bars.map { it.toEntity(key.market, key.period.timeframe, basis) },
                maxKeep = key.period.candles * 2,
            )
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.w(TAG, "candle cache write failed", e) }
    }

    override suspend fun cached(key: MarketKey, period: SparkPeriod): Sparkline {
        if (key.exchange == ExchangeId.INDICES) {
            return (registry.getOrNull(key.exchange) as? MarketIndexAdapter)?.cachedSpark(key, period) ?: Sparkline.EMPTY
        }
        entriesLock.withLock {
            entries[Key(key, period)]?.let { return it.state.value }
        }
        val market = runCatching { markets.getMarket(key) }.getOrNull()
        val schedule = market?.tradingSchedule ?: MarketHours.ALWAYS_24_7
        val basis = sparkPriceBasis(market, registry.getOrNull(key.exchange))
        entriesLock.withLock {
            entries[Key(key, period)]?.let { return it.state.value }
            retained[Key(key, period)]?.takeIf { it.priceBasis == basis }?.let {
                return snapshot(Key(key, period), it.bars, it.refreshedAt, it.history, it.tradingSchedule, it.priceBasis)
            }
        }
        return snapshot(Key(key, period), load(Key(key, period), basis), 0, HistoryState.CACHED, schedule, basis)
    }

    private suspend fun load(key: Key, basis: PriceBasis): List<Candle> = try {
        candleDao.latest(
            key.market.value,
            candleCacheTimeframe(key.period.timeframe, basis),
            key.period.candles * 2,
        ).asReversed().map { it.toModel() }
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { Log.w(TAG, "candle cache unavailable", e); emptyList() }

    private suspend fun resolve(key: MarketKey): Market? = try {
        markets.getMarket(key) ?: run { markets.refreshMarkets(key.exchange).getOrThrow(); markets.getMarket(key) }
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { Log.w(TAG, "market lookup failed", e); null }

    private fun valid(c: Candle) = c.openTime >= 0 && listOf(c.open, c.high, c.low, c.close, c.volume).all { it.isFinite() } &&
        c.open > 0 && c.close > 0 && c.low > 0 && c.high >= maxOf(c.open, c.close, c.low) && c.low <= minOf(c.open, c.close) && c.volume >= 0
    private fun retryDelay(attempt: Int): Long = when (attempt) { 0 -> 5_000; 1 -> 10_000; 2 -> 20_000; 3 -> 40_000; 4 -> 60_000; else -> 900_000 }

    private companion object {
        const val TAG = "Sparkline"
        const val RETRY_MS = 60_000L
        const val PERSIST_DEBOUNCE_MS = 30_000L
        const val TRADFI_RECONNECT_JITTER_MIN_MS = 2_000L
        const val TRADFI_RECONNECT_JITTER_MAX_MS = 15_001L

        fun backgroundContext(context: CoroutineContext): CoroutineContext {
            val interceptor = context[ContinuationInterceptor]
            val safe = if (interceptor == null || interceptor is MainCoroutineDispatcher) Dispatchers.Default else interceptor
            return context.minusKey(Job) + safe
        }
    }
}
