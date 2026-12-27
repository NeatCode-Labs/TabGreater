package com.neatcode.tabgreater.core.live

import android.os.SystemClock
import android.util.Log
import com.neatcode.tabgreater.core.data.db.TickerSnapshotDao
import com.neatcode.tabgreater.core.data.db.TickerSnapshotEntity
import com.neatcode.tabgreater.core.data.repo.MarketRepository
import com.neatcode.tabgreater.core.exchange.*
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Ticker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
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
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

private val monotonicClock: () -> Long = SystemClock::elapsedRealtime
private val wallClock: () -> Long = System::currentTimeMillis

/**
 * Merges persisted `ticker_snapshots`, on-subscribe REST snapshots, and ref-counted exchange
 * WebSocket streams into one map per collector.
 */
class LiveMarketDataRepository(
    private val snapshotDao: TickerSnapshotDao,
    private val markets: MarketRepository,
    private val registry: ExchangeRegistry,
    private val scope: CoroutineScope,
    private val elapsed: () -> Long = monotonicClock,
    private val epoch: () -> Long = wallClock,
    private val discardIdleConnections: suspend () -> Unit = {},
) : MarketDataRepository {

    private val tracker = SubscriptionTracker()
    private val accepted = MutableStateFlow<Map<MarketKey, MarketState>>(emptyMap())
    private val writeLock = Mutex()
    private val versions = mutableMapOf<MarketKey, Long>()
    private val wsTimes = mutableMapOf<MarketKey, Long>()
    private val marketSchedules = ConcurrentHashMap<MarketKey, MarketHours>()
    private val restFlights = BatchSingleFlight<MarketKey, RefreshResult>()

    private class FirstRequest(val startedAt: Long)
    private val firstRequests = MutableStateFlow<Map<MarketKey, FirstRequest>>(emptyMap())
    private val lastAttempt = ConcurrentHashMap<MarketKey, Long>()
    private val retryNotBefore = ConcurrentHashMap<MarketKey, Long>()

    override fun currentState(key: MarketKey): MarketState? = accepted.value[key]?.aged(elapsed())

    override suspend fun cachedMarketStates(keys: Set<MarketKey>): Map<MarketKey, MarketState> {
        if (keys.isEmpty()) return emptyMap()
        val snapshots = keys.map { it.value }
            .chunked(SQL_CHUNK)
            .flatMap { chunk -> snapshotDao.getByKeys(chunk) }
            .mapNotNull { row -> MarketKey.parseOrNull(row.marketKey)?.let { it to row.toTicker(it) } }
            .toMap()
        val schedules = runCatching { markets.getMarkets(keys) }.getOrNull().orEmpty()
        schedules.forEach { (k, m) -> marketSchedules[k] = m.tradingSchedule }
        val acceptedNow = accepted.value
        val now = elapsed()
        return keys.associateWith { key ->
            val current = acceptedNow[key]
            val schedule = marketSchedules[key] ?: MarketHours.ALWAYS_24_7
            val state = if (current == null) {
                MarketState(snapshots[key], tradingSchedule = schedule)
            } else {
                current.copy(ticker = current.ticker ?: snapshots[key], tradingSchedule = schedule)
            }
            state.aged(now)
        }
    }

    override fun observeMarketState(keys: Set<MarketKey>): Flow<Map<MarketKey, MarketState>> = combine(
        observeTickers(keys), accepted, firstRequests,
        flow { while (true) { emit(elapsed()); delay(STATUS_TICK_MS) } },
    ) { tickers, states, requests, now ->
        keys.associateWith { key ->
            val schedule = marketSchedules[key] ?: MarketHours.ALWAYS_24_7
            val state = states[key] ?: MarketState(tradingSchedule = schedule)
            val ticker = state.ticker ?: tickers[key]
            val pending = requests[key]
            val loading = ticker == null && state.failure == null && pending != null &&
                now - pending.startedAt < FIRST_PRICE_LIMIT_MS
            state.copy(ticker = ticker, loadingFirstPrice = loading, tradingSchedule = schedule).aged(now)
        }
    }.distinctUntilChanged()

    private val live = MutableStateFlow<Map<MarketKey, Ticker>>(emptyMap())

    override val latest: StateFlow<Map<MarketKey, Ticker>> get() = live

    private val jobsMutex = Mutex()
    private val streamJobs = mutableMapOf<ExchangeId, Job>()
    private val streamKeys = mutableMapOf<ExchangeId, Set<MarketKey>>()
    private val restartJobs = ConcurrentHashMap<ExchangeId, Job>()

    private val streamStates = MutableStateFlow<Map<ExchangeId, StreamState>>(emptyMap())
    private val lastMessageAt = ConcurrentHashMap<ExchangeId, Long>()

    @OptIn(ExperimentalCoroutinesApi::class)
    override val status: StateFlow<LiveStatus> = streamStates
        .flatMapLatest { states ->
            if (states.isEmpty()) {
                flowOf(LiveStatus.OFFLINE)
            } else {
                // Evaluate freshness on the monotonic elapsed clock (immune to NTP/wall-clock jumps).
                flow {
                    while (true) {
                        emit(computeLiveStatus(states, lastMessageAt, elapsed()))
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
        launch { refreshWhileObserved(wanted) }

        try {
            combine(
                observeSnapshotsChunked(wanted),
                live,
            ) { rows, liveTickers -> mergeTickers(rows, liveTickers, wanted) }
                .collect { send(it) }
        } finally {
            scheduleRestart(tracker.release(wanted))
            scope.launch { evictExcessUnsubscribed() }
        }
    }.conflate()

    private fun observeSnapshotsChunked(wanted: Set<MarketKey>): Flow<List<TickerSnapshotEntity>> {
        val chunks = wanted.map { it.value }.chunked(SQL_CHUNK)
        if (chunks.size == 1) {
            return snapshotDao.observeByKeys(chunks.first())
                .catch { e -> Log.w(TAG, "snapshot read failed", e); emit(emptyList()) }
        }
        val flows = chunks.map { chunk ->
            snapshotDao.observeByKeys(chunk)
                .catch { e -> Log.w(TAG, "snapshot read failed", e); emit(emptyList()) }
        }
        return combine(flows) { lists -> lists.flatMap { it } }
    }

    override suspend fun refresh(keys: Collection<MarketKey>) { refreshResult(keys) }

    override suspend fun refreshAfterReconnect(keys: Set<MarketKey>, disconnectedAtMs: Long): RefreshResult {
        fun needsPrice(key: MarketKey): Boolean {
            val state = currentState(key)
            return (retryNotBefore[key] ?: 0L) <= elapsed() &&
                state?.failure !in NON_RETRYABLE_FAILURES &&
                state?.failure != ExchangeFailureKind.MARKET_PAUSED && state?.ticker?.tradingPaused != true &&
                state?.freshness != PriceFreshness.MARKET_CLOSED &&
                (state?.failure != null || state?.confirmedAfter(disconnectedAtMs) != true)
        }
        val wanted = keys.filterTo(linkedSetOf(), ::needsPrice)
        // Cancelling a multiplexed request can leave its old route in the pool. Reusing it
        // after another outage can cost a full read timeout even on a validated network.
        if (wanted.isNotEmpty()) discardIdleConnections()
        // A sleeping socket may otherwise wait up to a minute. Leave streams which already
        // resumed alone. The regular subscription tracker still owns all exchange subscriptions.
        scheduleRestart(wanted.mapTo(mutableSetOf()) { it.exchange }, disconnectedAtMs)
        // A shared request may have started on the lost network. Give only transport
        // failures one more chance on the new route, never an HTTP refusal or a TLS error.
        val first = refreshResult(wanted)
        val interrupted = first.failures.filterValues {
            it is UnknownHostException || it is SocketException || it is SocketTimeoutException
        }.keys
        if (interrupted.isEmpty()) return first
        delay(RECONNECT_RETRY_MS)
        val resumed = interrupted.filter { key ->
            currentState(key)?.let { it.failure == null && it.confirmedAfter(disconnectedAtMs) } == true
        }
        val pending = interrupted.filter { key ->
            currentState(key)?.failure == ExchangeFailureKind.TRANSIENT && needsPrice(key)
        }
        val retry = refreshResult(pending)
        return RefreshResult(
            successful = first.successful + resumed + retry.successful,
            missing = first.missing + retry.missing,
            failures = first.failures - resumed - pending + retry.failures,
        )
    }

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
        RefreshResult(
            results.flatMap { it.successful }.toSet(),
            results.flatMap { it.missing }.toSet(),
            results.flatMap { it.failures.entries }.associate { it.key to it.value },
        )
    }

    private suspend fun fetchBatch(exchange: ExchangeId, requested: Set<MarketKey>): RefreshResult {
        val adapter = registry.getOrNull(exchange) ?: return RefreshResult(missing = requested)
        val started = writeLock.withLock { requested.associateWith { versions[it] ?: 0L } }
        val request = FirstRequest(elapsed())
        requested.forEach { lastAttempt[it] = request.startedAt }
        val cold = requested.filter { it !in accepted.value }
        if (cold.isNotEmpty()) firstRequests.update { it + cold.associateWith { request } }
        return try {
            val resolved = resolveMarkets(exchange, requested)
            val batch = adapter.fetchTickerBatch(resolved)
            val missing = requested - batch.values.keys - batch.failures.keys
            batch.failures.forEach { (key, error) -> rememberRetryDeadline(key, error) }
            writeLock.withLock {
                for ((key, ticker) in batch.values) {
                    if ((versions[key] ?: 0L) == started[key]) acceptLocked(ticker, true)
                }
                for (key in missing) {
                    if ((versions[key] ?: 0L) != started[key]) continue
                    if (exchange == ExchangeId.HYPERLIQUID && key in batch.missing) {
                        accepted.update { states ->
                            states + (key to (states[key] ?: MarketState(tradingSchedule = marketSchedules[key] ?: MarketHours.ALWAYS_24_7))
                                .copy(failure = null, retryAfterMs = 0, requestProblem = null))
                        }
                    } else {
                        markFailure(key, ExchangeFailureKind.INVALID_MARKET)
                    }
                }
                for ((key, error) in batch.failures) {
                    if ((versions[key] ?: 0L) == started[key])
                        markFailure(key, error.exchangeFailureKind(), error)
                }
            }
            persist(batch.values.values.toList())
            RefreshResult(batch.values.keys, missing, batch.failures)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            requested.forEach { rememberRetryDeadline(it, e) }
            writeLock.withLock {
                requested.filter { (versions[it] ?: 0L) == started[it] }
                    .forEach { markFailure(it, e.exchangeFailureKind(), e) }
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

    private suspend fun refreshWhileObserved(keys: Set<MarketKey>) {
        val now = elapsed()
        val attempts = keys.associateWith { 0 }.toMutableMap()
        val initial = keys.filterTo(mutableSetOf()) { needsRestSnapshot(it) }
        val next = keys.associateWith { key ->
            when {
                needsRestSnapshot(key) -> now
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
                // A reconnect snapshot or live confirmation can resolve a scheduled retry.
                val retry = attempts.getValue(key) > 0 && (state?.failure != null ||
                    (state?.confirmedAtElapsedMs ?: Long.MIN_VALUE) < (lastAttempt[key] ?: current))
                (key in initial || state?.failure !in NON_RETRYABLE_FAILURES) &&
                    (retry || needsRestSnapshot(key))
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

    private fun markFailure(key: MarketKey, failure: ExchangeFailureKind, error: Throwable? = null) {
        val schedule = marketSchedules[key] ?: MarketHours.ALWAYS_24_7
        accepted.update { values ->
            val previous = values[key] ?: MarketState(tradingSchedule = schedule)
            values + (key to previous.copy(
                failure = failure,
                retryAfterMs = error?.retryDelayMs() ?: 0L,
                requestProblem = error?.priceRequestProblem(),
            ))
        }
    }

    /** Caller holds writeLock. Pure in-memory state transition — no SQLite I/O here. */
    private fun acceptLocked(ticker: Ticker, rest: Boolean) {
        if (!ticker.last.isFinite() || ticker.last <= 0) return
        val previous = accepted.value[ticker.key]
        if (ticker.key.exchange == ExchangeId.HYPERLIQUID && previous?.ticker != null &&
            ticker.timestamp < previous.ticker.timestamp) return
        val value = if (!ticker.confirmsPrice && !ticker.tradingPaused && previous?.ticker != null) {
            previous.ticker.copy(
                bid = ticker.bid ?: previous.ticker.bid,
                ask = ticker.ask ?: previous.ticker.ask,
                indexPrice = ticker.indexPrice ?: previous.ticker.indexPrice,
                markPrice = ticker.markPrice ?: previous.ticker.markPrice,
            )
        } else {
            ticker
        }
        if (!rest && ticker.confirmsPrice) {
            val previousTime = wsTimes[ticker.key]
            if (previousTime != null && ticker.timestamp > 0 && ticker.timestamp < previousTime) return
            wsTimes[ticker.key] = ticker.timestamp
        }
        if (ticker.confirmsPrice || rest) versions[ticker.key] = (versions[ticker.key] ?: 0L) + 1
        live.update { it + (ticker.key to value) }
        val schedule = marketSchedules[ticker.key] ?: previous?.tradingSchedule ?: MarketHours.ALWAYS_24_7
        accepted.update {
            it + (ticker.key to MarketState(
                ticker = value,
                confirmedAtElapsedMs = if (ticker.confirmsPrice || rest) elapsed() else previous?.confirmedAtElapsedMs,
                confirmedAtEpochMs = if (ticker.confirmsPrice || rest) epoch() else previous?.confirmedAtEpochMs,
                failure = when {
                    ticker.tradingPaused -> ExchangeFailureKind.MARKET_PAUSED
                    ticker.confirmsPrice || rest -> null
                    else -> previous?.failure
                },
                requestProblem = if (ticker.tradingPaused || ticker.confirmsPrice || rest) null else previous?.requestProblem,
                tradingSchedule = schedule,
            ).aged(elapsed()))
        }
    }

    private fun needsRestSnapshot(key: MarketKey): Boolean {
        val now = elapsed()
        val rest = lastAttempt[key]
        if (rest != null && now - rest < REST_COOLDOWN_MS) return false
        val liveAt = accepted.value[key]?.confirmedAtElapsedMs
        return liveAt == null || now - liveAt >= REST_COOLDOWN_MS
    }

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

    /** Atomic debounced restart: concurrent calls cancel the superseded job cleanly. */
    private fun scheduleRestart(exchanges: Set<ExchangeId>, disconnectedAtMs: Long? = null) {
        for (exchange in exchanges) {
            restartJobs.compute(exchange) { _, previous ->
                previous?.cancel()
                scope.launch {
                    delay(RESTART_DEBOUNCE_MS)
                    withContext(NonCancellable) { restartExchange(exchange, disconnectedAtMs) }
                }
            }
        }
    }

    private suspend fun restartExchange(exchange: ExchangeId, disconnectedAtMs: Long?) {
        jobsMutex.withLock {
            val keys = tracker.keysOf(exchange)
            val running = streamJobs[exchange]
            val stalled = disconnectedAtMs != null && (lastMessageAt[exchange] ?: Long.MIN_VALUE) <= disconnectedAtMs
            if (!stalled && running?.isActive == true && keys.isNotEmpty() && streamKeys[exchange] == keys) {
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
                    Log.w(TAG, "no known active markets for ${exchange.id}, stopping stream loop")
                    setState(exchange, StreamState.FAILED)
                    return
                }
                setState(exchange, StreamState.CONNECTING)
                var lastPersist = 0L
                adapter.watchTickers(resolved).collect { ticker ->
                    backoff = RETRY_MIN_MS
                    val now = elapsed()
                    lastMessageAt[exchange] = now
                    setState(exchange, StreamState.ACTIVE)
                    writeLock.withLock { acceptLocked(ticker, false) }
                    pending[ticker.key] = ticker
                    if (lastPersist == 0L || now - lastPersist >= PERSIST_INTERVAL_MS) {
                        lastPersist = now
                        persist(pending.values.toList())
                        pending.clear()
                    }
                }
                setState(exchange, StreamState.FAILED)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "ticker stream failed for ${exchange.id}", e)
                setState(exchange, StreamState.FAILED)
                if (!e.canRetryAutomatically()) return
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
        found.forEach { (k, m) -> marketSchedules[k] = m.tradingSchedule }
        return keys.mapNotNull { found[it]?.takeIf(Market::active) }
    }

    /** Captures the latest accepted rows under [writeLock], then writes to Room OUTSIDE the lock. */
    private suspend fun persist(tickers: List<Ticker>) {
        if (tickers.isEmpty()) return
        val rows = writeLock.withLock {
            tickers.mapNotNull { live.value[it.key] }.distinctBy { it.key }.map { it.toSnapshotEntity() }
        }
        if (rows.isEmpty()) return
        try {
            snapshotDao.upsertAll(rows)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "snapshot persist failed", e)
        }
    }

    /** Keeps per-key in-memory maps bounded by evicting old unsubscribed entries past [MAX_CACHED_KEYS]. */
    private suspend fun evictExcessUnsubscribed() {
        val now = elapsed()
        writeLock.withLock {
            val currentLive = live.value
            if (currentLive.size <= MAX_CACHED_KEYS && wsTimes.size <= MAX_CACHED_KEYS) return@withLock
            val candidates = currentLive.keys
                .filter { tracker.countOf(it) == 0 && (retryNotBefore[it] ?: 0L) <= now }
            val excess = (currentLive.size - MAX_CACHED_KEYS).coerceAtLeast(0)
            val toDrop = candidates
                .sortedBy { accepted.value[it]?.confirmedAtElapsedMs ?: Long.MIN_VALUE }
                .take(excess)
                .toSet()
            if (toDrop.isEmpty()) return@withLock
            live.update { it - toDrop }
            accepted.update { it - toDrop }
            for (k in toDrop) {
                versions.remove(k)
                wsTimes.remove(k)
                lastAttempt.remove(k)
                retryNotBefore.remove(k)
                marketSchedules.remove(k)
            }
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
        const val SQL_CHUNK = 500
        const val MAX_CACHED_KEYS = 512

        const val RESTART_DEBOUNCE_MS = 300L
        const val RECONNECT_RETRY_MS = 2_000L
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

        const val PERSIST_INTERVAL_MS = 5_000L
        const val RETRY_MIN_MS = 5_000L
        const val RETRY_MAX_MS = 60_000L
        const val FIRST_PRICE_LIMIT_MS = 30_000L
        const val STATUS_TICK_MS = 5_000L
        const val STATUS_STOP_TIMEOUT_MS = 5_000L
    }
}
