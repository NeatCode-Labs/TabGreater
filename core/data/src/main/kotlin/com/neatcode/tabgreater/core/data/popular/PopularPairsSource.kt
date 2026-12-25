package com.neatcode.tabgreater.core.data.popular

import com.neatcode.tabgreater.core.model.IndexCaps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
 * Uses a cancellable async OkHttp call with a bounded body limit and releases an unsent
 * daily reservation inside `NonCancellable` so coroutine cancellation never burns a 24 h window.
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
            singleAttempt.newCall(request).awaitBoundedBody { response, body ->
                if (!response.isSuccessful) null else parser.ranking(body)
            }
        } catch (e: IOException) {
            null
        } finally {
            // Offline startup, DNS failure, or cancellation before network send must not cost a full day.
            if (!sent) withContext(NonCancellable) { requestWindow.releaseUnsent(now) }
        }
    }

    private suspend fun <T> Call.awaitBoundedBody(decode: (Response, String) -> T): T =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use { res ->
                            val body = res.body
                            if (body.contentLength() > MAX_BODY_BYTES || body.source().request(MAX_BODY_BYTES + 1L)) {
                                throw IOException("CoinGecko response exceeded ${MAX_BODY_BYTES / (1024 * 1024)} MB limit")
                            }
                            decode(res, body.string())
                        }
                        if (continuation.isActive) continuation.resume(result)
                    } catch (e: Throwable) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            })
        }

    companion object {
        /** Keyless, no attribution header required beyond the visible clickable "Powered by CoinGecko". */
        const val DEFAULT_ENDPOINT: String =
            "https://api.coingecko.com/api/v3/coins/markets" +
                "?vs_currency=usd&order=market_cap_desc&per_page=125&page=1"

        private const val TIMEOUT_SECONDS = 10L
        private const val MAX_BODY_BYTES = 4L * 1024L * 1024L
    }
}
