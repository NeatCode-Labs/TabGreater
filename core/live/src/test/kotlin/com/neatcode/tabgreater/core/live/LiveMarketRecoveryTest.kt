package com.neatcode.tabgreater.core.live

import com.neatcode.tabgreater.core.data.db.*
import com.neatcode.tabgreater.core.data.repo.MarketRepository
import com.neatcode.tabgreater.core.exchange.*
import com.neatcode.tabgreater.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.net.UnknownHostException
import java.net.SocketTimeoutException

@OptIn(ExperimentalCoroutinesApi::class)
class LiveMarketRecoveryTest {
    private val key = MarketKey("binance:BTC/EUR")
    private val other = MarketKey("binance:ETH/EUR")
    private val instrument = Market(key, "BTCEUR", 2)
    private fun price(value: Double, time: Long = 100) = Ticker(key, value, timestamp = time)
    private class Dao : TickerSnapshotDao {
        val rows = MutableStateFlow<Map<String, TickerSnapshotEntity>>(emptyMap())
        var failWrites = false
        override fun observeByKeys(keys: List<String>) = rows.map { it.filterKeys { key -> key in keys }.values.toList() }
        override suspend fun get(key: String) = rows.value[key]
        override suspend fun getByKeys(keys: List<String>) = rows.value.filterKeys { it in keys }.values.toList()
        override suspend fun upsert(snapshot: TickerSnapshotEntity) { upsertAll(listOf(snapshot)) }
        override suspend fun upsertAll(snapshots: List<TickerSnapshotEntity>) {
            if (failWrites) error("disk full")
            rows.value = rows.value + snapshots.associateBy { it.marketKey }
        }
        override suspend fun distinctKeys() = rows.value.keys.toList()
        override suspend fun deleteByKeys(keys: List<String>) { rows.value -= keys.toSet() }
    }
    private class Adapter(override val id: ExchangeId = ExchangeId.BINANCE) : ExchangeAdapter {
        override val nativeTimeframes = Timeframe.entries.toSet()
        val stream = MutableSharedFlow<Ticker>(extraBufferCapacity = 8)
        var response: suspend (List<Market>) -> List<Ticker> = { emptyList() }
        var batchResponse: (suspend (List<Market>) -> TickerBatch)? = null
        var calls = 0
        var streamStarts = 0
        override suspend fun listMarkets() = emptyList<Market>()
        override suspend fun fetchTickers(markets: List<Market>): List<Ticker> { calls++; return response(markets) }
        override suspend fun fetchTickerBatch(markets: List<Market>): TickerBatch {
            val batch = batchResponse ?: return super.fetchTickerBatch(markets)
            calls++
            return batch(markets)
        }
        override suspend fun fetchOHLCV(market: Market, timeframe: Timeframe, endTime: Long?, limit: Int) = emptyList<Candle>()
        override fun watchTickers(markets: List<Market>) = stream.onStart { streamStarts++ }.filter { tick -> markets.any { it.key == tick.key } }
        override fun watchKlines(market: Market, timeframe: Timeframe) = emptyFlow<Candle>()
    }
    private fun TestScope.repo(
        dao: Dao,
        adapter: Adapter,
        discardIdleConnections: suspend () -> Unit = {},
    ): LiveMarketDataRepository {
        val catalogue = listOf(instrument, Market(other, "ETHEUR", 2))
        val markets = object : MarketRepository {
            override suspend fun refreshMarkets(exchange: ExchangeId, force: Boolean) = Result.success(Unit)
            override suspend fun refreshAll(force: Boolean) = Unit
            override suspend fun getMarket(key: MarketKey) = catalogue.find { it.key == key }
            override suspend fun getMarkets(keys: Collection<MarketKey>) = catalogue.filter { it.key in keys }.associateBy { it.key }
            override suspend fun searchPage(
            query: String, limit: Int, offset: Int, instrumentKind: InstrumentKind?, exchange: ExchangeId?,
            ) = catalogue
        }
        return LiveMarketDataRepository(dao, markets, ExchangeRegistry(listOf(adapter)), backgroundScope,
            elapsed = { testScheduler.currentTime }, epoch = { 1_800_000_000_000L + testScheduler.currentTime },
            discardIdleConnections = discardIdleConnections,
        )
    }

    @Test fun `REST accepted without an observer supersedes a future-dated disk snapshot`() = runTest {
        val dao = Dao()
        dao.upsert(price(1.0, Long.MAX_VALUE).toSnapshotEntity())
        val adapter = Adapter().apply { response = { listOf(price(2.0, 1)) } }
        val repo = repo(dao, adapter)
        assertTrue(repo.refreshResult(listOf(key)).complete)
        assertEquals(2.0, repo.latest.value.getValue(key).last, 0.0)
        assertEquals(2.0, dao.get(key.value)!!.last, 0.0)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
    }

    @Test fun `cached market state reads Room without starting a market subscription`() = runTest {
        val dao = Dao()
        dao.upsert(price(12.0).toSnapshotEntity())
        val adapter = Adapter()
        val repo = repo(dao, adapter)

        val cached = repo.cachedMarketStates(setOf(key)).getValue(key)

        assertEquals(12.0, cached.ticker!!.last, 0.0)
        assertEquals(PriceFreshness.CACHED, cached.freshness)
        assertEquals(0, adapter.calls)
        assertNull(repo.currentState(key))
    }
    @Test fun `late REST cannot overwrite a newer stream value in memory or Room`() = runTest {
        val dao = Dao()
        val adapter = Adapter().apply { response = { listOf(price(10.0)) } }
        val repo = repo(dao, adapter)
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.observeTickers(setOf(key)).collect() }
        runCurrent(); advanceTimeBy(301); runCurrent()
        val release = CompletableDeferred<Unit>()
        adapter.response = { release.await(); listOf(price(20.0, 500)) }
        val request = async { repo.refreshResult(listOf(key)) }
        runCurrent()
        adapter.stream.emit(price(30.0, 200)); runCurrent()
        release.complete(Unit); request.await(); runCurrent()
        assertEquals(30.0, repo.latest.value.getValue(key).last, 0.0)
        assertEquals(30.0, dao.get(key.value)!!.last, 0.0)
        job.cancelAndJoin()
    }
    @Test fun `quote-only traffic does not renew an old price but same-price snapshot does`() = runTest {
        val adapter = Adapter().apply { response = { listOf(price(10.0)) } }
        val repo = repo(Dao(), adapter)
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.observeTickers(setOf(key)).collect() }
        runCurrent(); advanceTimeBy(600_001); runCurrent()
        adapter.stream.emit(price(999.0).copy(bid = 11.0, confirmsPrice = false)); runCurrent()
        assertEquals(10.0, repo.currentState(key)!!.ticker!!.last, 0.0)
        assertEquals(PriceFreshness.OLD, repo.currentState(key)!!.freshness)
        adapter.stream.emit(price(10.0, 101)); runCurrent()
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
        job.cancelAndJoin()
    }
    @Test fun `cache failure does not hide accepted data and an unrelated pair does not become fresh`() = runTest {
        val dao = Dao().apply { failWrites = true }
        val adapter = Adapter().apply { response = { listOf(price(10.0)) } }
        val repo = repo(dao, adapter)
        val result = repo.refreshResult(listOf(key, other))
        assertEquals(setOf(key), result.successful)
        assertEquals(setOf(other), result.missing)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
        assertEquals(PriceFreshness.MISSING, repo.currentState(other)!!.freshness)
    }

    @Test fun `slow initial load is bounded per missing key and does not mask cached prices`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val adapter = Adapter().apply {
            response = { gate.await(); listOf(price(20.0), Ticker(other, 25.0, timestamp = 150L)) }
        }
        val dao = Dao()
        dao.upsert(Ticker(other, 19.0, timestamp = 100L).toSnapshotEntity())
        val repo = repo(dao, adapter)
        var states = emptyMap<MarketKey, MarketState>()
        val observer = backgroundScope.launch { repo.observeMarketState(setOf(key, other)).collect { states = it } }
        runCurrent()
        advanceTimeBy(16_000)
        runCurrent()
        assertTrue(states.getValue(key).loadingFirstPrice)
        assertEquals(PriceFreshness.MISSING, states.getValue(key).freshness)
        assertEquals(PriceFreshness.CACHED, states.getValue(other).freshness)
        assertFalse(states.getValue(other).loadingFirstPrice)
        advanceTimeBy(14_000)
        runCurrent()
        assertFalse(states.getValue(key).loadingFirstPrice)
        assertEquals(1, adapter.calls)
        gate.complete(Unit)
        runCurrent()
        assertTrue(states.values.all { it.freshness == PriceFreshness.CURRENT && !it.loadingFirstPrice })
        observer.cancelAndJoin()
    }

    @Test fun `websocket or failure ends first load even before a slow batch is persisted`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val adapter = Adapter().apply {
            response = { gate.await(); throw IllegalStateException("temporary") }
        }
        val repo = repo(Dao(), adapter)
        var states = emptyMap<MarketKey, MarketState>()
        val observer = backgroundScope.launch { repo.observeMarketState(setOf(key, other)).collect { states = it } }
        runCurrent()
        advanceTimeBy(600)
        runCurrent()
        assertTrue(states.values.all { it.loadingFirstPrice })
        adapter.stream.emit(price(11.0))
        runCurrent()
        assertFalse(states.getValue(key).loadingFirstPrice)
        assertTrue(states.getValue(other).loadingFirstPrice)
        gate.complete(Unit)
        runCurrent()
        assertEquals(ExchangeFailureKind.TRANSIENT, states.getValue(other).failure)
        assertFalse(states.getValue(other).loadingFirstPrice)
        assertEquals(PriceFreshness.CURRENT, states.getValue(key).freshness)
        observer.cancelAndJoin()
    }

    @Test fun `cancelled request retries at cooldown while observed and confirms only actual response`() = runTest {
        val adapter = Adapter()
        val gate = CompletableDeferred<Unit>()
        adapter.response = { gate.await(); listOf(price(10.0)) }
        val repo = repo(Dao(), adapter)
        var observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        assertEquals(1, adapter.calls)
        observer.cancelAndJoin()
        adapter.response = { listOf(price(20.0)) }
        observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        advanceTimeBy(59_999); runCurrent()
        assertEquals(1, adapter.calls)
        assertNull(repo.currentState(key))
        advanceTimeBy(1); runCurrent()
        assertEquals(2, adapter.calls)
        assertEquals(20.0, repo.currentState(key)!!.ticker!!.last, 0.0)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
        observer.cancelAndJoin()
    }

    @Test fun `price failure detail survives an unconfirmed tick and clears on a confirmed price`() = runTest {
        val adapter = Adapter().apply {
            batchResponse = { TickerBatch(failures = mapOf(key to UnknownHostException())) }
        }
        val repo = repo(Dao(), adapter)
        val observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        assertEquals(PriceRequestProblem.DNS, repo.currentState(key)?.requestProblem)
        withTimeout(2_000L) { adapter.stream.subscriptionCount.first { it > 0 } }
        adapter.stream.emit(price(11.0).copy(confirmsPrice = false))
        runCurrent()
        assertEquals(PriceRequestProblem.DNS, repo.currentState(key)?.requestProblem)
        adapter.stream.emit(price(12.0))
        runCurrent()
        assertNull(repo.currentState(key)?.failure)
        assertNull(repo.currentState(key)?.requestProblem)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)?.freshness)
        observer.cancelAndJoin()
    }

    @Test fun `a batch exception is diagnosed and a later server reply replaces its detail`() = runTest {
        val adapter = Adapter().apply { batchResponse = { throw SocketTimeoutException() } }
        val repo = repo(Dao(), adapter)
        repo.refreshResult(listOf(key))
        assertEquals(PriceRequestProblem.TIMEOUT, repo.currentState(key)?.requestProblem)
        adapter.batchResponse = { TickerBatch(missing = setOf(key)) }
        repo.refreshResult(listOf(key))
        assertEquals(ExchangeFailureKind.INVALID_MARKET, repo.currentState(key)?.failure)
        assertNull(repo.currentState(key)?.requestProblem)
    }

    @Test fun `cancelled retry delay is resumed after cooldown`() = runTest {
        val adapter = Adapter().apply { response = { error("temporary") } }
        val repo = repo(Dao(), adapter)
        var observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        assertEquals(ExchangeFailureKind.TRANSIENT, repo.currentState(key)!!.failure)
        observer.cancelAndJoin()
        adapter.response = { listOf(price(11.0)) }
        observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        advanceTimeBy(59_999); runCurrent()
        assertEquals(1, adapter.calls)
        advanceTimeBy(1); runCurrent()
        assertEquals(2, adapter.calls)
        assertNull(repo.currentState(key)!!.failure)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
        observer.cancelAndJoin()
    }

    @Test fun `another cancelled refresh extends pending cooldown without losing recovery`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val adapter = Adapter().apply { response = { gate.await(); listOf(price(10.0)) } }
        val repo = repo(Dao(), adapter)
        var observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        observer.cancelAndJoin()
        observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        advanceTimeBy(59_000); runCurrent()
        val external = backgroundScope.launch { repo.refreshResult(listOf(key)) }
        runCurrent()
        assertEquals(2, adapter.calls)
        external.cancelAndJoin()
        adapter.response = { listOf(price(20.0)) }
        advanceTimeBy(1_000); runCurrent()
        advanceTimeBy(58_999); runCurrent()
        assertEquals(2, adapter.calls)
        advanceTimeBy(1); runCurrent()
        assertEquals(3, adapter.calls)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
        observer.cancelAndJoin()
    }

    @Test fun `resubscribe retains server retry deadline even beyond cooldown`() = runTest {
        val adapter = Adapter().apply {
            response = { throw ExchangeHttpException(id, 429, "limited", retryAfterMs = 120_000) }
        }
        val repo = repo(Dao(), adapter)
        var observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        observer.cancelAndJoin()
        adapter.response = { listOf(price(12.0)) }
        observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        advanceTimeBy(119_999); runCurrent()
        assertEquals(1, adapter.calls)
        assertEquals(ExchangeFailureKind.RATE_LIMITED, repo.currentState(key)!!.failure)
        advanceTimeBy(1); runCurrent()
        assertEquals(2, adapter.calls)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
        observer.cancelAndJoin()
    }

    @Test fun `successful snapshot suppresses repeat at cooldown`() = runTest {
        val adapter = Adapter().apply { response = { listOf(price(10.0)) } }
        val repo = repo(Dao(), adapter)
        var observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        observer.cancelAndJoin()
        observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        advanceTimeBy(60_001); runCurrent()
        assertEquals(1, adapter.calls)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
        observer.cancelAndJoin()
    }

    @Test fun `stream confirmation during cancelled request cooldown avoids redundant REST`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val adapter = Adapter().apply { response = { gate.await(); listOf(price(10.0)) } }
        val repo = repo(Dao(), adapter)
        var observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        observer.cancelAndJoin()
        observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        runCurrent()
        advanceTimeBy(301); runCurrent()
        adapter.stream.emit(price(15.0)); runCurrent()
        advanceTimeBy(59_699); runCurrent()
        assertEquals(1, adapter.calls)
        assertEquals(15.0, repo.currentState(key)!!.ticker!!.last, 0.0)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
        observer.cancelAndJoin()
    }

    @Test fun `overlapping observers share in flight request and one cancellation keeps it alive`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val adapter = Adapter().apply { response = { gate.await(); listOf(price(10.0)) } }
        val repo = repo(Dao(), adapter)
        val first = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        val second = backgroundScope.launch { repo.refreshResult(listOf(key)) }
        runCurrent()
        assertEquals(1, adapter.calls)
        first.cancelAndJoin()
        gate.complete(Unit)
        second.join()
        assertEquals(1, adapter.calls)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
    }

    @Test fun `discard idle routes once before a reconnect batch and keep them for normal refreshes`() = runTest {
        val calls = mutableListOf<String>()
        val adapter = Adapter().apply {
            response = { markets ->
                calls += "request"
                markets.map { Ticker(it.key, 10.0, timestamp = 100) }
            }
        }
        val repo = repo(Dao(), adapter) { calls += "discard" }
        val keys = setOf(key, other)
        repo.refreshResult(keys)
        advanceTimeBy(100)
        val loss = testScheduler.currentTime
        advanceTimeBy(100)
        repo.refreshAfterReconnect(keys, loss)
        repo.refreshAfterReconnect(keys, loss)
        repo.refreshAfterReconnect(emptySet(), loss)
        repo.refreshResult(keys)
        assertEquals(listOf("request", "discard", "request", "request"), calls)
    }

    @Test fun `reconnect checks the unconfirmed part of the list and keeps a resumed stream`() = runTest {
        val batches = mutableListOf<Set<MarketKey>>()
        val adapter = Adapter().apply {
            response = { markets ->
                batches += markets.mapTo(mutableSetOf()) { it.key }
                markets.map { Ticker(it.key, 10.0, timestamp = 100) }
            }
        }
        val repo = repo(Dao(), adapter)
        val keys = setOf(key, other)
        val observer = backgroundScope.launch { repo.observeTickers(keys).collect() }
        advanceTimeBy(1_000)
        assertEquals(1, adapter.streamStarts)
        val loss = testScheduler.currentTime
        advanceTimeBy(500)
        adapter.stream.emit(price(11.0))
        runCurrent()
        repo.refreshAfterReconnect(keys, loss)
        advanceTimeBy(1_000)
        assertEquals(listOf(keys, setOf(other)), batches)
        assertEquals(1, adapter.streamStarts)
        assertEquals(11.0, repo.currentState(key)!!.ticker!!.last, 0.0)
        assertTrue(repo.currentState(other)!!.confirmedAtElapsedMs!! > loss)
        observer.cancelAndJoin()
    }

    @Test fun `reconnect wakes a stalled subscription and cancels redundant scheduled retries`() = runTest {
        val adapter = Adapter().apply {
            response = { throw UnknownHostException() }
        }
        val repo = repo(Dao(), adapter)
        val observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        advanceTimeBy(1_000)
        assertEquals(PriceRequestProblem.DNS, repo.currentState(key)?.requestProblem)
        assertEquals(1, adapter.streamStarts)
        adapter.response = { listOf(price(10.0)) }
        repo.refreshAfterReconnect(setOf(key), 500)
        runCurrent()
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)?.freshness)
        assertNull(repo.currentState(key)?.failure)
        advanceTimeBy(61_000)
        assertEquals(2, adapter.calls)
        assertEquals(2, adapter.streamStarts)
        assertEquals(1, adapter.stream.subscriptionCount.value)
        observer.cancelAndJoin()
    }

    @Test fun `reconnect retries a failed network lookup once and only for the unconfirmed price`() = runTest {
        val adapter = Adapter().apply {
            batchResponse = { markets ->
                if (calls == 1) {
                    TickerBatch(mapOf(key to price(10.0)), mapOf(other to UnknownHostException()))
                } else {
                    assertEquals(listOf(other), markets.map { it.key })
                    TickerBatch(mapOf(other to Ticker(other, 20.0, timestamp = 100)), emptyMap())
                }
            }
        }
        val repo = repo(Dao(), adapter)
        advanceTimeBy(100)
        val keys = setOf(key, other)
        val result = async { repo.refreshAfterReconnect(keys, 50) }
        runCurrent()
        assertEquals(1, adapter.calls)
        assertEquals(PriceRequestProblem.DNS, repo.currentState(other)?.requestProblem)
        assertEquals(keys, result.await().successful)
        assertEquals(2, adapter.calls)
        assertTrue(testScheduler.currentTime in 1_100..5_100)
        assertNull(repo.currentState(other)?.failure)
    }

    @Test fun `live confirmation during a reconnect retry delay avoids another request`() = runTest {
        val adapter = Adapter().apply {
            response = { if (calls == 1) listOf(price(10.0)) else throw UnknownHostException() }
        }
        val repo = repo(Dao(), adapter)
        val observer = backgroundScope.launch { repo.observeTickers(setOf(key)).collect() }
        advanceTimeBy(500)
        val reconnect = async { repo.refreshAfterReconnect(setOf(key), 400) }
        runCurrent()
        assertEquals(2, adapter.calls)
        advanceTimeBy(600)
        adapter.stream.emit(price(11.0))
        runCurrent()
        assertTrue(reconnect.await().complete)
        assertEquals(2, adapter.calls)
        assertEquals(11.0, repo.currentState(key)!!.ticker!!.last, 0.0)
        observer.cancelAndJoin()
    }

    @Test fun `reconnect bounds transport retries and never retries a server refusal`() = runTest {
        val adapter = Adapter().apply { response = { throw java.net.ConnectException() } }
        val repo = repo(Dao(), adapter)
        advanceTimeBy(100)
        val result = repo.refreshAfterReconnect(setOf(key), 50)
        assertEquals(2, adapter.calls)
        assertTrue(result.failures[key] is java.net.ConnectException)
        adapter.response = { throw ExchangeHttpException(adapter.id, 503, "not available", retryAfterMs = 30_000) }
        repo.refreshAfterReconnect(setOf(key), 50)
        assertEquals(3, adapter.calls)
        assertEquals(PriceRequestProblem.SERVER, repo.currentState(key)?.requestProblem)
        repo.refreshAfterReconnect(setOf(key), 50)
        assertEquals(3, adapter.calls)
    }

    @Test fun `reconnect respects server deadlines permanent refusals and pauses`() = runTest {
        val adapter = Adapter().apply {
            batchResponse = {
                TickerBatch(emptyMap(), mapOf(
                    key to ExchangeHttpException(id, 429, "slow down", retryAfterMs = 120_000),
                    other to ExchangeHttpException(id, 451, "unavailable"),
                ))
            }
        }
        var discards = 0
        val repo = repo(Dao(), adapter) { discards++ }
        val keys = setOf(key, other)
        repo.refreshResult(keys)
        advanceTimeBy(60_000)
        repo.refreshAfterReconnect(keys, 1_000)
        assertEquals(0, discards)
        assertEquals(1, adapter.calls)
        assertEquals(ExchangeFailureKind.RATE_LIMITED, repo.currentState(key)?.failure)
        assertEquals(ExchangeFailureKind.REGION_RESTRICTED, repo.currentState(other)?.failure)
        advanceTimeBy(60_001)
        adapter.batchResponse = { requested ->
            assertEquals(listOf(key), requested.map { it.key })
            TickerBatch(mapOf(key to price(10.0).copy(tradingPaused = true)), emptyMap())
        }
        repo.refreshAfterReconnect(keys, 61_000)
        assertEquals(2, adapter.calls)
        assertEquals(ExchangeFailureKind.MARKET_PAUSED, repo.currentState(key)?.failure)
        repo.refreshAfterReconnect(keys, 120_001)
        assertEquals(1, discards)
        assertEquals(2, adapter.calls)
    }

    @Test fun `partial batch retries failed pair without re-fetching successful pair`() = runTest {
        val adapter = Adapter().apply {
            batchResponse = { markets ->
                if (calls == 1) TickerBatch(mapOf(key to price(10.0)), mapOf(other to IllegalStateException("temporary")))
                else TickerBatch(markets.associate { it.key to Ticker(it.key, 20.0, timestamp = 100) }, emptyMap())
            }
        }
        val repo = repo(Dao(), adapter)
        val observer = backgroundScope.launch { repo.observeTickers(setOf(key, other)).collect() }
        runCurrent()
        assertEquals(1, adapter.calls)
        assertEquals(PriceFreshness.CURRENT, repo.currentState(key)!!.freshness)
        assertEquals(ExchangeFailureKind.TRANSIENT, repo.currentState(other)!!.failure)
        advanceTimeBy(6_001); runCurrent()
        assertEquals(2, adapter.calls)
        assertEquals(10.0, repo.currentState(key)!!.ticker!!.last, 0.0)
        assertEquals(20.0, repo.currentState(other)!!.ticker!!.last, 0.0)
        observer.cancelAndJoin()
    }
}
