package com.neatcode.tabgreater.core.data.popular

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CoinGeckoPopularPairsSourceTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private var now = 1_800_000_000_000L
    private val preferences = object : DataStore<Preferences> {
        private val mutex = Mutex()
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            mutex.withLock { transform(data.value).also { data.value = it } }
    }
    private var window = PopularPairsStore(preferences)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient()
    }

    @After
    fun tearDown() {
        server.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun `a ranking answer becomes pairs`() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body(RANKING).build())

        assertEquals(listOf("BTC/USDT", "ETH/USDT"), source().fetch()?.pairs)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a rate limit survives a new source and allows one new request after 24 hours`() = runTest {
        server.enqueue(MockResponse.Builder().code(429).body("rate limited").build())
        server.enqueue(MockResponse.Builder().body(RANKING).build())

        assertNull(source().fetch())
        window = PopularPairsStore(preferences)
        now += PopularPairsRepository.REFRESH_INTERVAL_MS - 1
        assertNull(source().fetch())
        assertEquals(1, server.requestCount)
        now++
        assertEquals(listOf("BTC/USDT", "ETH/USDT"), source().fetch()?.pairs)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `concurrent consumers can only reserve one request`() = runTest {
        server.enqueue(MockResponse.Builder().body(RANKING).build())
        val answers = List(4) { async { source().fetch() } }.awaitAll()
        assertEquals(1, answers.count { it != null })
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a 503 with immediate retry does not send an extra request`() = runTest {
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
        server.enqueue(MockResponse.Builder().body(RANKING).build())
        assertNull(source().fetch())
        assertNull(source().fetch())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a redirect is never followed`() = runTest {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/elsewhere").build())
        server.enqueue(MockResponse.Builder().body(RANKING).build())
        assertNull(source().fetch())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `existing cache before migration protects the rest of the day`() = runTest {
        window.write(CachedPopularPairs(listOf("BTC/USDT"), now))
        assertNull(source().fetch())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a server error answers null`() = runTest {
        server.enqueue(MockResponse.Builder().code(500).body("boom").build())

        assertNull(source().fetch())
    }

    @Test
    fun `a body with nothing chartable answers null rather than an empty row`() = runTest {
        server.enqueue(
            MockResponse.Builder().code(200)
                .body("""[{"id":"tether","symbol":"usdt","name":"Tether","market_cap":1}]""")
                .build(),
        )

        assertNull(source().fetch())
    }

    @Test
    fun `an unreachable endpoint answers null`() = runTest {
        val url = server.url("/markets").toString()
        server.close()

        assertNull(CoinGeckoPopularPairsSource(client, window, endpoint = url, clock = { now }).fetch())
        assertTrue(window.reserve(now))
    }

    private fun source() =
        CoinGeckoPopularPairsSource(client, window, endpoint = server.url("/markets").toString(), clock = { now })

    private companion object {
        val RANKING = """
            [
              {"id":"bitcoin","symbol":"btc","name":"Bitcoin","market_cap":1300000000000},
              {"id":"tether","symbol":"usdt","name":"Tether","market_cap":120000000000},
              {"id":"ethereum","symbol":"eth","name":"Ethereum","market_cap":400000000000}
            ]
        """.trimIndent()
    }
}
