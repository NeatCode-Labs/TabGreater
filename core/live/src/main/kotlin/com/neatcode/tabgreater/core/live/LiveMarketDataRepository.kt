package com.neatcode.tabgreater.core.live

import android.util.Log
import android.os.SystemClock
import com.neatcode.tabgreater.core.exchange.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import com.neatcode.tabgreater.core.data.db.TickerSnapshotDao
import com.neatcode.tabgreater.core.data.db.TickerSnapshotEntity
import com.neatcode.tabgreater.core.data.repo.MarketRepository
import com.neatcode.tabgreater.core.exchange.ExchangeAdapter
import com.neatcode.tabgreater.core.exchange.ExchangeRegistry
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Ticker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private val monotonicClock: () -> Long = SystemClock::elapsedRealtime
private val wallClock: () -> Long = System::currentTimeMillis

/**
 * Merges three sources of prices into one map per collector:
 *
 * 1. the persisted snapshot in `ticker_snapshots` (so the grid renders instantly on cold start),
 * 2. a REST round fired on subscribe,
 * 3. the exchange WebSocket streams while the flow is collected.
 *
 * Streams are reference counted per market ([SubscriptionTracker]): one stream per exchange,
 * restarted 300 ms after the subscribed set changes, torn down when nothing is left. Live updates
 * are written back to Room at most once per 5 s per exchange, batched.
 */
class LiveMarketDataRepository(
    private val snapshotDao: TickerSnapshotDao,
    private val markets: MarketRepository,
    private val registry: ExchangeRegistry,
    private val scope: CoroutineScope,
    private val elapsed: () -> Long = monotonicClock,
    private val epoch: () -> Long = wallClock,
) : MarketDataRepository {

    private val tracker = SubscriptionTracker()
    private val accepted = MutableStateFlow<Map<MarketKey, MarketState>>(emptyMap())
    private val writeLock = Mutex()
    private val versions = mutableMapOf<MarketKey, Long>()
    private val wsTimes = mutableMapOf<MarketKey, Long>()
    private val restFlights = BatchSingleFlight<MarketKey, RefreshResult>()
    // A cancelled batch may finish its finally block after the next owner has started.
    private class FirstRequest(val startedAt: Long)
    private val firstRequests = MutableStateFlow<Map<MarketKey, FirstRequest>>(emptyMap())
    private val lastAttempt = ConcurrentHashMap<MarketKey, Long>()
    private val retryNotBefore = ConcurrentHashMap<MarketKey, Long>()

    override fun currentState(key: MarketKey): MarketState? = accepted.value[key]?.aged(elapsed())

    override suspend fun cachedMarketStates(keys: Set<MarketKey>): Map<MarketKey, MarketState> {
        if (keys.isEmpty()) return emptyMap()
        val snapshots = snapshotDao.getByKeys(keys.map { it.value })
            .mapNotNull { row -> MarketKey.parseOrNull(row.marketKey)?.let { it to row.toTicker(it) } }
            .toMap()
        val acceptedNow = accepted.value
        val now = elapsed()
        return keys.associateWith { key ->
            val current = acceptedNow[key]
            val state = if (current == null) {
                MarketState(snapshots[key])
            } else {
                current.copy(ticker = current.ticker ?: snapshots[key])
            }
            state.aged(now)
        }
    }

    override fun observeMarketState(keys: Set<MarketKey>): Flow<Map<MarketKey, MarketState>> = combine(
        observeTickers(keys), accepted, firstRequests,
        flow { while (true) { emit(elapsed()); delay(STATUS_TICK_MS) } },
    ) { tickers, states, requests, now ->
        keys.associateWith { key ->
            val state = states[key] ?: MarketState()
            val ticker = state.ticker ?: tickers[key]
            val pending = requests[key]
            val loading = ticker == null && state.failure == null && pending != null &&
                now - pending.startedAt < FIRST_PRICE_LIMIT_MS
            state.copy(ticker = ticker, loadingFirstPrice = loading).aged(now)
        }
    }.distinctUntilChanged()

    private val live = MutableStateFlow<Map<MarketKey, Ticker>>(emptyMap())

    override val latest: StateFlow<Map<MarketKey, Ticker>> get() = live

    private val jobsMutex = Mutex()
    private val streamJobs = mutableMapOf<ExchangeId, Job>()

    /** What each running stream is subscribed to, so an unchanged set is never re-handshaked. */
    private val streamKeys = mutableMapOf<ExchangeId, Set<MarketKey>>()
    private val restartJobs = ConcurrentHashMap<ExchangeId, Job>()

    private val streamStates = MutableStateFlow<Map<ExchangeId, StreamState>>(emptyMap())
    private val lastMessageAt = ConcurrentHashMap<ExchangeId, Long>()
    private val lastRestAt = ConcurrentHashMap<MarketKey, Long>()

    @OptIn(ExperimentalCoroutinesApi::class)
    override val status: StateFlow<LiveStatus> = streamStates
        .flatMapLatest { states ->
            if (states.isEmpty()) {
                flowOf(LiveStatus.OFFLINE)
            } else {
                // The "seen a message in the last 60 s" part of the rule is time based, so the
                // status has to be re-evaluated while nothing else changes.
                flow {
                    while (true) {
                        emit(computeLiveStatus(states, lastMessageAt, System.currentTimeMillis()))
                        delay(STATUS_TICK_MS)
                    }
                }
            }
        }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(STATUS_STOP_TIMEOUT_MS), LiveStatus.OFFLINE)

    override fun observeTickers(keys: Set<MarketKey>): Flow<Map<MarketKey, Ticker>> = channelFlow {
        val wanted = keys.filterTo(LinkedHashSet()) { registry.getOrNull(it.exchange) != null }
        if (wanted.isEmpty()) {
            send(emptyMap())
            return@channelFlow
        }

        scheduleRestart(tracker.acquire(wanted))
        // Only markets without a recent REST answer are fetched: the watchlist re-subscribes on
        // every tab switch and on every added ticker, and a full round per event (KuCoin: one
        // request per market for small sets) is exactly the kind of burst that gets an IP
        // rate-limited.
        launch { refreshWhileObserved(wanted) }

        try {
            combine(
                snapshotDao.observeByKeys(wanted.map { it.value })
                    .catch { e -> Log.w(TAG, "snapshot read failed", e); emit(emptyList()) },
                live,
            ) { rows, liveTickers -> mergeTickers(rows, liveTickers, wanted) }
                .collect { send(it) }
        } finally {
            scheduleRestart(tracker.release(wanted))
        }
    }.conflate()

    override suspend fun refresh(keys: Collection<MarketKey>) { refreshResult(keys) }

    override suspend fun refreshResult(keys: Collection<MarketKey>): RefreshResult = coroutineScope {
        val results = keys.distinct().groupBy { it.exchange }.map { (exchange, requested) -> async {
            restFlights.run(requested.toSet()) { owned ->
                val result = fetchBatch(exchange, owned)
                owned.associateWith { key -> RefreshResult(
                    successful = result.successful.intersect(setOf(key)),
                    missing = result.missing.intersect(setOf(key)),
                    failures = result.failures.filterKeys { it == key },
                ) }
            }.values
        } }.awaitAll().flatten()
        RefreshResult(results.flatMap { it.successful }.toSet(), results.flatMap { it.missing }.toSet(),
            results.flatMap { it.failures.entries }.associate { it.key to it.value })
    }

    private suspend fun fetchBatch(exchange: ExchangeId, requested: Set<MarketKey>): RefreshResult {
        val adapter = registry.getOrNull(exchange) ?: return RefreshResult(missing = requested)
        val started = writeLock.withLock { requested.associateWith { versions[it] ?: 0L } }
        val request = FirstRequest(elapsed())
        requested.forEach { lastAttempt[it] = request.startedAt }
        val cold = requested.filter { it !in accepted.value }
        if (cold.isNotEmpty()) firstRequests.update { it + cold.associateWith { request } }
        return try {
            val batch = adapter.fetchTickerBatch(resolveMarkets(exchange, requested))
            val missing = requested - batch.values.keys - batch.failures.keys
            // Retain the server deadline even if the consumer is cancelled waiting for writeLock.
            batch.failures.forEach { (key, error) -> rememberRetryDeadline(key, error) }
            writeLock.withLock {
                for ((key, ticker) in batch.values) {
                    // A response cannot displace a price confirmed since its request started.
                    if ((versions[key] ?: 0L) == started[key]) acceptLocked(ticker, true)
                    lastRestAt[key] = elapsed()
                }
                for (key in missing) {
                    if ((versions[key] ?: 0L) != started[key]) continue
                    // A newly listed outcome or spot pair may have a valid, empty trade tape.
                    if (exchange == ExchangeId.HYPERLIQUID && key in batch.missing) {
                        accepted.update { states ->
                            states + (key to (states[key] ?: MarketState()).copy(failure = null, retryAfterMs = 0))
                        }
                    } else {
                        markFailure(key, ExchangeFailureKind.INVALID_MARKET)
                    }
                }
                for ((key, error) in batch.failures) {
                    if ((versions[key] ?: 0L) == started[key])
                        markFailure(key, error.exchangeFailureKind(), error.retryDelayMs())
                }
            }
            persist(batch.values.values.toList())
            RefreshResult(batch.values.keys, missing, batch.failures)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            requested.forEach { rememberRetryDeadline(it, e) }
            writeLock.withLock {
                requested.filter { (versions[it] ?: 0L) == started[it] }
                    .forEach { markFailure(it, e.exchangeFailureKind(), e.retryDelayMs()) }
            }
            RefreshResult(failures = requested.associateWith { e })
        } finally {
            if (cold.isNotEmpty()) firstRequests.update { requests -> requests.filterValues { it !== request } }
        }
    }

    private fun rememberRetryDeadline(key: MarketKey, error: Throwable) {
        val duration = error.retryDelayMs().coerceIn(0, Long.MAX_VALUE / 2)
        if (duration > 0) retryNotBefore.merge(key, elapsed() + duration) { old, new -> maxOf(old, new) }
    }

    private fun pendingCooldownAt(key: MarketKey, now: Long): Long? {
        val last = lastAttempt[key] ?: return null
        val state = accepted.value[key]
        val incomplete = state?.failure in RETRYABLE_FAILURES || state?.ticker == null ||
            (state.confirmedAtElapsedMs ?: Long.MIN_VALUE) < last
        return (last + REST_COOLDOWN_MS).takeIf { incomplete && it > now }
    }

    /** Active consumers own recovery; a worker's one-shot refresh never waits through cooldowns. */
    private suspend fun refreshWhileObserved(keys: Set<MarketKey>) {
        val now = elapsed()
        val attempts = keys.associateWith { 0 }.toMutableMap()
        // Preserve a fresh subscription's explicit chance to recover a previous permanent error.
        val initial = keys.filterTo(mutableSetOf()) { needsRestSnapshot(it) }
        val next = keys.associateWith { key ->
            when {
                needsRestSnapshot(key) -> now
                // An incomplete attempt needs another chance when its cooldown ends, unless a
                // live or REST price has already been confirmed during the cooldown.
                else -> pendingCooldownAt(key, now) ?: (now + PERIODIC_REFRESH_MS)
            }.coerceAtLeast(retryNotBefore[key] ?: 0L)
        }.toMutableMap()

        while (currentCoroutineContext().isActive) {
            val wait = (next.values.minOrNull() ?: return) - elapsed()
            if (wait > 0) delay(wait)
            val current = elapsed()
            val due = next.filter { (key, time) -> time <= current && (retryNotBefore[key] ?: 0L) <= current }.keys
            if (due.isEmpty()) {
                next.keys.forEach { key -> next[key] = maxOf(next.getValue(key), retryNotBefore[key] ?: 0L) }
                continue
            }
            val wanted = due.filter { key ->
                val state = currentState(key)
                (key in initial || state?.failure !in NON_RETRYABLE_FAILURES) &&
                    (attempts.getValue(key) > 0 || needsRestSnapshot(key))
            }
            initial.removeAll(due)
            val result = refreshResult(wanted)
            val finished = elapsed()
            for (key in due) {
                val error = result.failures[key]
                val attempt = attempts.getValue(key)
                if (error != null && error.canRetryAutomatically() && attempt < RETRY_DELAYS_MS.size) {
                    val pause = RETRY_DELAYS_MS[attempt]
                    attempts[key] = attempt + 1
                    next[key] = maxOf(finished + pause + kotlin.random.Random.nextLong(pause / 5 + 1), retryNotBefore[key] ?: 0L)
                } else {
                    attempts[key] = 0
                    val nextCheck = if (key !in wanted) pendingCooldownAt(key, finished) else null
                    next[key] = maxOf(nextCheck ?: (finished + PERIODIC_REFRESH_MS), retryNotBefore[key] ?: 0L)
                }
            }
        }
    }

    private fun markFailure(key: MarketKey, failure: ExchangeFailureKind, retry: Long = 0) {
        accepted.update { values -> values + (key to (values[key] ?: MarketState()).copy(failure = failure, retryAfterMs = retry)) }
    }

    /** Caller holds writeLock, shared with disk writes so pending batches cannot regress Room. */
    private fun acceptLocked(ticker: Ticker, rest: Boolean) {
        if (!ticker.last.isFinite() || ticker.last <= 0) return
        val previous = accepted.value[ticker.key]
        if (ticker.key.exchange == ExchangeId.HYPERLIQUID && previous?.ticker != null &&
            ticker.timestamp < previous.ticker.timestamp) return
        val value = if (!ticker.confirmsPrice && !ticker.tradingPaused && previous?.ticker != null)
            previous.ticker.copy(bid = ticker.bid, ask = ticker.ask) else ticker
        if (!rest && ticker.confirmsPrice) {
            val previousTime = wsTimes[ticker.key]
            if (previousTime != null && ticker.timestamp > 0 && ticker.timestamp < previousTime) return
            wsTimes[ticker.key] = ticker.timestamp
        }
        if (ticker.confirmsPrice || rest) versions[ticker.key] = (versions[ticker.key] ?: 0L) + 1
        live.update { it + (ticker.key to value) }
        accepted.update { it + (ticker.key to MarketState(
            ticker = value,
            confirmedAtElapsedMs = if (ticker.confirmsPrice || rest) elapsed() else previous?.confirmedAtElapsedMs,
            confirmedAtEpochMs = if (ticker.confirmsPrice || rest) epoch() else previous?.confirmedAtEpochMs,
            failure = when {
                ticker.tradingPaused -> ExchangeFailureKind.MARKET_PAUSED
                ticker.confirmsPrice || rest -> null
                else -> previous?.failure
            },
        ).aged(elapsed())) }
    }

    /**
     * A market whose REST snapshot (or live tick) is younger than [REST_COOLDOWN_MS] does not
     * need another request on re-subscribe — the socket is already keeping it current.
     */
    private fun needsRestSnapshot(key: MarketKey): Boolean {
        val now = elapsed()
        val rest = lastAttempt[key]
        if (rest != null && now - rest < REST_COOLDOWN_MS) return false
        val liveAt = accepted.value[key]?.confirmedAtElapsedMs
        return liveAt == null || now - liveAt >= REST_COOLDOWN_MS
    }

    /** Accepted in-process values win over disk, regardless of the provider timestamp convention. */
    private fun mergeTickers(
        rows: List<TickerSnapshotEntity>,
        liveTickers: Map<MarketKey, Ticker>,
        wanted: Set<MarketKey>,
    ): Map<MarketKey, Ticker> {
        val merged = LinkedHashMap<MarketKey, Ticker>(wanted.size)
        for (row in rows) {
            val key = MarketKey.parseOrNull(row.marketKey) ?: continue
            if (key in wanted) merged[key] = row.toTicker(key)
        }
        for (key in wanted) {
            val update = liveTickers[key] ?: continue
            val current = merged[key]
            if (accepted.value[key]?.ticker != null || current == null || update.timestamp >= current.timestamp) merged[key] = update
        }
        return merged
    }

    /** Debounced restart, so a screen that subscribes tile by tile opens a single socket. */
    private fun scheduleRestart(exchanges: Set<ExchangeId>) {
        for (exchange in exchanges) {
            restartJobs.remove(exchange)?.cancel()
            restartJobs[exchange] = scope.launch {
                delay(RESTART_DEBOUNCE_MS)
                withContext(NonCancellable) { restartExchange(exchange) }
            }
        }
    }

    private suspend fun restartExchange(exchange: ExchangeId) {
        jobsMutex.withLock {
            val keys = tracker.keysOf(exchange)
            // A subscriber that leaves and comes straight back (a tab switch, or the live service
            // re-running its session because the charger was plugged in) drops the refcount to 0
            // and takes it back to 1, which marks the exchange "changed". Restarting a healthy
            // stream on the same key set would cost a full TLS handshake plus the market lookup —
            // and KuCoin another bullet-public round-trip — for no change at all.
            val running = streamJobs[exchange]
            if (running?.isActive == true && keys.isNotEmpty() && streamKeys[exchange] == keys) {
                return@withLock
            }
            streamJobs.remove(exchange)?.cancelAndJoin()
            val adapter = registry.getOrNull(exchange)
            if (keys.isEmpty() || adapter == null) {
                streamKeys.remove(exchange)
                clearState(exchange)
                return@withLock
            }
            setState(exchange, StreamState.CONNECTING)
            streamKeys[exchange] = keys
            streamJobs[exchange] = scope.launch { runStream(adapter, keys) }
        }
    }

    private suspend fun runStream(adapter: ExchangeAdapter, keys: Set<MarketKey>) {
        val exchange = adapter.id
        var backoff = RETRY_MIN_MS
        while (currentCoroutineContext().isActive) {
            val pending = LinkedHashMap<MarketKey, Ticker>()
            try {
                val resolved = resolveMarkets(exchange, keys)
                if (resolved.isEmpty()) {
                    Log.w(TAG, "no known markets for ${exchange.id}, not subscribing")
                    setState(exchange, StreamState.FAILED)
                } else {
                    setState(exchange, StreamState.CONNECTING)
                    var lastPersist = 0L
                    adapter.watchTickers(resolved).collect { ticker ->
                        backoff = RETRY_MIN_MS
                        val now = System.currentTimeMillis()
                        lastMessageAt[exchange] = now
                        setState(exchange, StreamState.ACTIVE)
                        writeLock.withLock { acceptLocked(ticker, false) }
                        pending[ticker.key] = ticker
                        if (now - lastPersist >= PERSIST_INTERVAL_MS) {
                            lastPersist = now
                            persist(pending.values.toList())
                            pending.clear()
                        }
                    }
                    // The adapter closed the stream on its own; treat it like a drop.
                    setState(exchange, StreamState.FAILED)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "ticker stream failed for ${exchange.id}", e)
                setState(exchange, StreamState.FAILED)
            } finally {
                if (pending.isNotEmpty()) {
                    withContext(NonCancellable) { persist(pending.values.toList()) }
                }
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(RETRY_MAX_MS)
        }
    }

    private suspend fun resolveMarkets(exchange: ExchangeId, keys: Set<MarketKey>): List<Market> {
        var found = markets.getMarkets(keys)
        if (found.size < keys.size) {
            markets.refreshMarkets(exchange).getOrThrow()
            found = markets.getMarkets(keys)
        }
        return keys.mapNotNull { found[it]?.takeIf(Market::active) }
    }

    private suspend fun persist(tickers: List<Ticker>) {
        if (tickers.isEmpty()) return
        try {
            writeLock.withLock {
                val newest = tickers.filterNot { it.key.exchange == ExchangeId.BINGX }
                    .mapNotNull { live.value[it.key] }.distinctBy { it.key }
                if (newest.isEmpty()) return@withLock
                snapshotDao.upsertAll(newest.map { it.toSnapshotEntity() })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "snapshot persist failed", e)
        }
    }

    private fun setState(exchange: ExchangeId, state: StreamState) {
        streamStates.update { current ->
            if (current[exchange] == state) current else current + (exchange to state)
        }
    }

    private fun clearState(exchange: ExchangeId) {
        lastMessageAt.remove(exchange)
        streamStates.update { current -> if (exchange in current) current - exchange else current }
    }

    private companion object {
        const val TAG = "LiveData"

        /** Coalesces the burst of subscriptions a screen fires while it is being composed. */
        const val RESTART_DEBOUNCE_MS = 300L

        /** Re-subscribing within this window (tab switch, added ticker) skips the REST round for markets that are already fresh. */
        const val REST_COOLDOWN_MS = 60_000L
        const val PERIODIC_REFRESH_MS = 900_000L
        val RETRY_DELAYS_MS = longArrayOf(5_000, 10_000, 20_000, 40_000, 60_000)
        val NON_RETRYABLE_FAILURES = setOf(
            ExchangeFailureKind.FORBIDDEN, ExchangeFailureKind.REGION_RESTRICTED,
            ExchangeFailureKind.INVALID_MARKET, ExchangeFailureKind.INVALID_RESPONSE,
        )
        val RETRYABLE_FAILURES = setOf(
            ExchangeFailureKind.TRANSIENT, ExchangeFailureKind.RATE_LIMITED, ExchangeFailureKind.DEFERRED,
        )

        /** Live updates hit Room at most this often, per exchange, batched. */
        const val PERSIST_INTERVAL_MS = 5_000L

        const val RETRY_MIN_MS = 5_000L
        const val RETRY_MAX_MS = 60_000L

        // A stalled catalogue cannot leave an empty watchlist spinning without a way to retry.
        const val FIRST_PRICE_LIMIT_MS = 30_000L
        const val STATUS_TICK_MS = 5_000L
        const val STATUS_STOP_TIMEOUT_MS = 5_000L
    }
}
