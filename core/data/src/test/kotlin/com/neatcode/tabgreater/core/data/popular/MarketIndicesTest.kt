package com.neatcode.tabgreater.core.data.popular

import com.neatcode.tabgreater.core.model.IndexCaps
import com.neatcode.tabgreater.core.model.IndexSample
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketIndicesTest {
    private val caps = IndexCaps(1_000.0, 400.0, 160.0, 100.0, 830.0)
    private val time = 1_798_000_000_000L
    private val pairs = listOf("BTC/USDT", "ETH/USDT")

    @Test fun `all eight indices use a single unfiltered top 125 basket`() {
        val expected = listOf(40.0, 16.0, 10.0, 1_000.0, 600.0, 440.0, 170.0, 17.0)
        MarketIndex.entries.zip(expected).forEach { (index, value) ->
            assertEquals(index, MarketIndex.from(index.key))
            assertEquals(value, index.value(caps), 1e-10)
            assertEquals(index.symbol, index.key.fallbackLabel)
        }
        assertEquals("40.00%", MarketIndex.BTC_D.format(40.0))
        assertEquals("$1.785T", MarketIndex.TOTAL.format(1_785_000_000_000.0))
    }

    private fun data(count: Int = 125, badId: String? = null, badCap: Boolean = false): String =
        (0 until count).reversed().joinToString(prefix = "[", postfix = "]") { i ->
            val id = when (i) {
                0 -> "bitcoin"
                1 -> "ethereum"
                2 -> badId ?: "tether"
                else -> "coin$i"
            }
            val symbol = when (i) { 0 -> "btc"; 1 -> "eth"; 2 -> "usdt"; else -> "x$i" }
            val cap = if (badCap && i == 30) "null" else (125 - i).toString()
            """{"id":"$id","symbol":"$symbol","market_cap":$cap,"last_updated":"2026-10-01T12:34:56Z"}"""
        }

    @Test fun `stablecoin excluded from shortcuts remains in index denominator`() {
        val ranking = PopularPairParser().ranking(data())!!
        assertEquals(pairs, ranking.pairs.take(2))
        assertTrue("USDT/USDT" !in ranking.pairs)
        val actual = ranking.caps!!
        assertEquals(125.0, actual.bitcoin, 0.0)
        assertEquals(123.0, actual.tether, 0.0)
        assertEquals(7875.0, actual.total, 0.0)
        assertEquals(1205.0, actual.topTen, 0.0)
        assertEquals(1790858096000L, ranking.sourceTimeMs)
    }

    @Test fun `partial missing core constituents or under-100 valid coins never create daily samples`() {
        for (body in listOf(data(99), data(badId = "bitcoin"), data(badId = "other"), data(count = 100, badCap = true))) {
            assertNull(PopularPairParser().ranking(body)!!.caps)
        }
        // Tolerates a few trailing omitted or null-cap rows as long as >=100 valid positive caps exist.
        assertTrue(PopularPairParser().ranking(data(100))!!.caps != null)
        assertTrue(PopularPairParser().ranking(data(125, badCap = true))!!.caps != null)
    }

    @Test fun `parallel charts watchlist and search reuse a single ranking across restarts`() = runTest {
        val cache = Cache()
        var now = time
        var calls = 0
        val source = PopularPairsSource { calls++; MarketRanking(pairs, caps) }
        val repo = PopularPairsRepository(cache, source) { now }
        val adapter = MarketIndexAdapter(repo)
        val markets = adapter.listMarkets()
        assertEquals(0, calls)
        val readings = List(8) { async { adapter.fetchTickers(markets) } }
        assertEquals(pairs, repo.pairs())
        assertEquals(8, readings.awaitAll().first().size)
        assertEquals(time, adapter.watchTickers(markets).first().timestamp)
        assertEquals(1, calls)
        val fresh = PopularPairsRepository(cache, source) { now }
        assertEquals(1, fresh.samples().size)
        assertEquals(1, calls)
        now += MarketIndex.DAY_MS
        assertEquals(2, fresh.samples().size)
        assertEquals(2, calls)
    }

    @Test fun `old shortcut-only cache respects refresh gate and first reading has no invented change`() = runTest {
        val cache = Cache(CachedPopularPairs(pairs, time))
        var now = time + 1
        val repo = PopularPairsRepository(cache, { MarketRanking(pairs, caps) }) { now }
        val adapter = MarketIndexAdapter(repo)
        val markets = adapter.listMarkets()
        assertTrue(adapter.fetchTickers(markets).isEmpty())
        now += MarketIndex.DAY_MS
        assertTrue(adapter.fetchTickers(markets).all { it.changePct24h == null && it.open24h == null })
        assertTrue(adapter.fetchOHLCV(markets.first(), Timeframe.H1, null, 100).isEmpty())
        assertTrue(adapter.cachedSpark(markets.first().key, SparkPeriod.HOURS_24).isEmpty)
    }

    @Test fun `a missed day and incomplete body cannot be treated as a 24h change`() = runTest {
        val cache = Cache(CachedPopularPairs(pairs, time, listOf(IndexSample(time, caps))))
        var now = time + MarketIndex.DAY_MS
        var ranking = MarketRanking(pairs)
        val repo = PopularPairsRepository(cache, { ranking }) { now }
        assertEquals(listOf(IndexSample(time, caps)), repo.samples())
        now += MarketIndex.DAY_MS
        ranking = MarketRanking(pairs, caps.copy(bitcoin = 440.0))
        val adapter = MarketIndexAdapter(repo)
        val markets = adapter.listMarkets()
        assertNull(adapter.fetchTickers(markets).first().changePct24h)
        assertEquals(2, repo.samples().size)
        assertTrue(adapter.cachedSpark(markets.first().key, SparkPeriod.DAYS_7).isEmpty)
        now += MarketIndex.DAY_MS
        ranking = MarketRanking(pairs, caps)
        assertEquals((400.0 / 440 - 1) * 100, adapter.fetchTickers(markets).first().changePct24h!!, 1e-8)
        assertEquals(2, adapter.cachedSpark(markets.first().key, SparkPeriod.HOURS_24).points.size)
        assertEquals(2, adapter.cachedSpark(markets.first().key, SparkPeriod.DAYS_7).points.size)
        assertNull(adapter.cachedSpark(markets.first().key, SparkPeriod.DAYS_7).firstClose)
    }

    private class Cache(var saved: CachedPopularPairs? = null) : PopularPairsCache {
        override suspend fun read() = saved
        override suspend fun write(ranking: CachedPopularPairs) { saved = ranking }
    }
}
