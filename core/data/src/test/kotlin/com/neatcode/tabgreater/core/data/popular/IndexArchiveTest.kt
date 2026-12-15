package com.neatcode.tabgreater.core.data.popular

import com.neatcode.tabgreater.core.model.IndexCaps
import com.neatcode.tabgreater.core.model.IndexSample
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.SparkPeriod
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class IndexArchiveTest {
    private val interval = MarketIndex.DAY_MS
    private val caps = IndexCaps(1_000.0, 410.0, 200.0, 140.0, 900.0)
    private val pairs = listOf("BTC/USDT")

    private fun sample(day: Int, btc: Double = 410.0, hour: Int = 12) =
        IndexSample(day * interval + hour * 3_600_000L, caps.copy(bitcoin = btc))

    private class Cache(var value: CachedPopularPairs? = null) : PopularPairsCache {
        override suspend fun read() = value
        override suspend fun write(ranking: CachedPopularPairs) { value = ranking }
    }

    private fun bytes(vararg rows: IndexSample): ByteArray = ByteArrayOutputStream().apply {
        DataOutputStream(this).use { out ->
            out.writeBytes("TGI1")
            out.writeShort(rows.size)
            for (row in rows) {
                out.writeLong(row.fetchedAtMs)
                with(row.caps) {
                    listOf(total, bitcoin, ethereum, tether, topTen).forEach(out::writeDouble)
                }
            }
        }
    }.toByteArray()

    @Test fun `a versioned snapshot archive is decoded completely or ignored`() {
        val rows = listOf(sample(1), sample(3, 440.0), sample(6))
        val valid = bytes(*rows.toTypedArray())
        assertEquals(rows, IndexArchive.decode(valid.inputStream()))
        val rejected = listOf(
            valid.copyOf(valid.size - 1), valid + 1.toByte(), valid.clone().apply { set(3, 0) },
            bytes(), bytes(sample(2), sample(1)), bytes(sample(1), sample(1, hour = 17)),
            bytes(sample(1, btc = Double.NaN)), bytes(sample(1, btc = -1.0)),
            bytes(sample(1, btc = 800.0)), bytes(sample(0, hour = 0)),
            valid.clone().apply { set(4, -1); set(5, -1) }, // truncated, large declared count
        )
        for (invalid in rejected) assertTrue(IndexArchive.decode(invalid.inputStream()).isEmpty())
    }

    @Test fun `local observation takes precedence and future dates are excluded without filling holes`() {
        val local = sample(6, 455.0, hour = 2)
        val cache = CachedPopularPairs(pairs, local.fetchedAtMs, listOf(local, sample(9)))
        val readings = indexReadings(cache, listOf(sample(3), sample(6), sample(8)), sample(7).fetchedAtMs)
        assertEquals(listOf(sample(3), local), readings.samples)
        assertFalse(readings.latestFromArchive)
        assertEquals(listOf(local, sample(9)), cache.history)
        assertTrue(indexReadings(cache, listOf(sample(7)), sample(8).fetchedAtMs).latestFromArchive)
    }

    @Test fun `a decade of daily observations survives decoding and a local overlap`() {
        val history = (1..3_653).map { sample(it) }
        val archive = IndexArchive.decode(bytes(*history.toTypedArray()).inputStream())
        assertEquals(history, archive)
        val local = (3_600..3_660).map { sample(it, 420.0) }
        val cache = CachedPopularPairs(pairs, local.last().fetchedAtMs, local)
        val readings = indexReadings(cache, archive, sample(3_661).fetchedAtMs)
        assertEquals(history.take(3_599) + local, readings.samples)
        assertFalse(readings.latestFromArchive)
    }

    @Test fun `offline chart works before first ranking and never claims a current quote`() = runTest {
        val archive = listOf(sample(1), sample(2))
        val cache = Cache()
        var calls = 0
        val repo = PopularPairsRepository(cache, { calls++; null }, archive = { archive }) { sample(10).fetchedAtMs }
        val first = repo.observeIndices().first()
        assertTrue(first.latestFromArchive)
        assertNull(first.rankingFetchedAtMs)
        assertEquals(archive, first.samples)
        assertEquals(0, calls)
        assertEquals(archive, repo.samples())
        assertEquals(1, calls)
        assertEquals(DEFAULT_POPULAR_PAIRS, repo.pairs())
        assertNull(cache.value)
        val adapter = MarketIndexAdapter(repo)
        assertEquals(sample(2).fetchedAtMs, adapter.fetchTickers(adapter.listMarkets()).first().timestamp)
        assertEquals(1, calls)
    }

    @Test fun `a pending refresh cannot block preview or persist the archive`() = runTest {
        val gate = CompletableDeferred<MarketRanking?>()
        val called = CompletableDeferred<Unit>()
        var count = 0
        val cache = Cache()
        val previous = listOf(sample(1), sample(2), sample(3))
        val local = sample(4)
        val repo = PopularPairsRepository(cache, {
            count++
            called.complete(Unit)
            gate.await()
        }, archive = { previous }) { local.fetchedAtMs }
        val request = async { repo.pairs() }
        called.await()
        assertEquals(previous, repo.observeIndices().first().samples)
        assertEquals(previous, repo.savedSamples())
        val history = async { repo.observeIndices().take(2).toList() }
        gate.complete(MarketRanking(pairs, caps))
        assertEquals(pairs, request.await())
        val result = history.await()
        assertEquals(previous, result.first().samples)
        assertEquals(previous + local, result.last().samples)
        assertFalse(result.last().latestFromArchive)
        assertEquals(listOf(local), cache.value!!.history)
        assertEquals(1, count)
    }

    @Test fun `different local capture times give real monthly trends and only comparable day changes`() = runTest {
        val key = MarketIndex.TOTAL3.key
        for ((minutes, comparable) in listOf(
            19 * 60 + 52 to false, 23 * 60 + 59 to false, 24 * 60 to true,
            25 * 60 to true, 25 * 60 + 1 to false, 34 * 60 + 36 to false,
        )) {
            val previous = sample(40, hour = 11)
            val latest = IndexSample(previous.fetchedAtMs + minutes * 60_000L, caps.copy(bitcoin = 420.0))
            val local = CachedPopularPairs(pairs, latest.fetchedAtMs, listOf(latest))
            val archive = (1..39).map { sample(it, btc = 400.0 + it % 8) } + previous
            val repo = PopularPairsRepository(Cache(local), { error("No extra ranking") }, archive = { archive }) {
                latest.fetchedAtMs
            }
            val adapter = MarketIndexAdapter(repo)
            val ticker = adapter.fetchTickers(adapter.listMarkets()).single { it.key == key }
            val day = adapter.cachedSpark(key, SparkPeriod.HOURS_24)
            assertEquals("gap $minutes", comparable, ticker.changePct24h != null)
            assertEquals(ticker.open24h, day.firstClose)
            assertEquals(comparable, !day.isEmpty)
            val period = MarketIndex.chartPeriod(key, SparkPeriod.HOURS_24)
            val chart = adapter.cachedSpark(key, period)
            assertEquals(31, chart.points.size)
            assertEquals(380.0, chart.lastClose!!, 0.0)
            assertTrue(chart.points.contentEquals(adapter.observeSpark(key, period).first().points))
            assertEquals(8, adapter.cachedSpark(key, SparkPeriod.DAYS_7).points.size)
        }
    }

    @Test fun `short clock separation across a skipped UTC day remains a gap`() = runTest {
        val last = sample(3, hour = 0)
        val rows = listOf(sample(1, hour = 23), last)
        val adapter = MarketIndexAdapter(PopularPairsRepository(Cache(), { null }, archive = { rows }) {
            last.fetchedAtMs
        })
        assertTrue(adapter.cachedSpark(MarketIndex.BTC_D.key, SparkPeriod.DAYS_7).isEmpty)
        assertNull(adapter.fetchTickers(adapter.listMarkets()).first().changePct24h)
    }
}
