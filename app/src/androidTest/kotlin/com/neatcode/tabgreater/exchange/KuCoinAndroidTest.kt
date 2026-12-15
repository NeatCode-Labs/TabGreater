package com.neatcode.tabgreater.exchange

import com.neatcode.tabgreater.core.exchange.kucoin.KuCoinAdapter
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Exercise the platform encoder on Android, including API 26–32 where the Charset overload is absent. */
class KuCoinAndroidTest {
    @Test
    fun socketPreservesEndpointQueryAndEncodesTokenOnDevice() = runBlocking {
        val upgrade = CompletableDeferred<HttpUrl>()
        val token = "a+b/c=d&x=%# ž"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.encodedPath == "/api/v1/bullet-public") {
                val body = """
                    {"code":"200000","data":{"token":"$token","instanceServers":[
                      {"endpoint":"wss://socket.invalid/feed?region=one"}]}}
                """.trimIndent()
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(body.toResponseBody()).build()
            } else {
                upgrade.complete(request.url)
                throw IOException("Stop before any network access")
            }
        }.build()
        val adapter = KuCoinAdapter(client, this, restBase = "https://rest.invalid/")
        val market = Market(MarketKey.of(ExchangeId.KUCOIN, "BTC", "USDT"), "BTC-USDT", 1)
        val collector = launch { adapter.watchTickers(listOf(market)).collect() }
        try {
            val url = withTimeout(10_000) { upgrade.await() }
            assertEquals("socket.invalid", url.host)
            assertEquals("one", url.queryParameter("region"))
            assertEquals(listOf(token), url.queryParameterValues("token"))
            assertTrue(!url.queryParameter("connectId").isNullOrEmpty())
        } finally {
            collector.cancelAndJoin()
            client.dispatcher.executorService.shutdown()
        }
    }
}
