package com.neatcode.tabgreater.core.data.popular

import com.neatcode.tabgreater.core.model.IndexCaps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class MarketRanking(val pairs: List<String>, val caps: IndexCaps? = null, val sourceTimeMs: Long? = null)

/** The quick-add pairs and the unfiltered market cap basket from the same response. */
fun interface PopularPairsSource {
    /** One attempt at a fresh ranking, or `null` when it failed. Never retries. */
    suspend fun fetch(): MarketRanking?
}

/** Share one request budget across process restarts, including HTTP errors and invalid bodies. */
interface RankingRequestWindow {
    suspend fun reserve(atMs: Long): Boolean
    suspend fun releaseUnsent(atMs: Long)
}

/**
 * Reads the top coins by market cap from CoinGecko's keyless public endpoint.
 *
 * The call is a single GET with no key, no retry and a hard call timeout: CoinGecko's public tier
 * asks callers to cache instead of hammering, so a failure — including a `429` — simply returns
 * `null` and [PopularPairsRepository] keeps serving the cached list until the next 24 h window.
 * Request and decode both run on [Dispatchers.IO]; callers may be on the main thread.
 *
 * @param client the app-wide OkHttp client. The connection pool and dispatcher stay shared.
 */
class CoinGeckoPopularPairsSource(
    private val client: OkHttpClient,
    private val requestWindow: RankingRequestWindow,
    private val parser: PopularPairParser = PopularPairParser(),
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val clock: () -> Long = System::currentTimeMillis,
) : PopularPairsSource {

    override suspend fun fetch(): MarketRanking? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/json")
            .get()
            .build()
        val now = clock()
        if (!requestWindow.reserve(now)) return@withContext null
        var sent = false
        try {
            val singleAttempt = client.newBuilder()
                .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .addNetworkInterceptor { chain ->
                    // A 503 with Retry-After: 0 can trigger an automatic HTTP follow-up.
                    if (sent) throw IOException("Ranking request already sent")
                    sent = true
                    chain.proceed(chain.request())
                }
                .build()
            singleAttempt.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                parser.ranking(response.body.string())
            }
        } catch (e: IOException) {
            null
        } finally {
            // Offline startup or a DNS failure need not cost the user a full day.
            if (!sent) requestWindow.releaseUnsent(now)
        }
    }

    companion object {
        /** Keyless, no attribution header required beyond the visible "Powered by CoinGecko". */
        const val DEFAULT_ENDPOINT: String =
            "https://api.coingecko.com/api/v3/coins/markets" +
                "?vs_currency=usd&order=market_cap_desc&per_page=125&page=1"

        private const val TIMEOUT_SECONDS = 10L
    }
}
