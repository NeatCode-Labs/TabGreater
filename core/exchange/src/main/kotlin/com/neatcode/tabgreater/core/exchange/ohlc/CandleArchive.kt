package com.neatcode.tabgreater.core.exchange.ohlc

import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.exchange.awaitResponse
import com.neatcode.tabgreater.core.exchange.parseRetryAfter
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Small, explicitly bounded, on-demand reads of exchange-published files. No background sync. */
internal class ArchiveClient(private val exchange: ExchangeId, client: OkHttpClient) {
    private val http = client.newBuilder().callTimeout(12, TimeUnit.SECONDS).followRedirects(false).build()

    // A throttle on the archive host must not stop prices on the live host.
    @Volatile
    private var retryAt = 0L

    suspend fun read(url: String, maxBytes: Int, range: String? = null): ByteArray? {
        require(maxBytes in 1..MAX_REQUEST)
        if (retryAt > System.currentTimeMillis()) {
            throw ExchangeHttpException(exchange, 429, "Historical data temporarily unavailable")
        }
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
            if (range != null) header("Range", "bytes=$range")
        }.build()
        return http.newCall(request).awaitResponse { response ->
            if (response.code == 404 || response.code == 416) return@awaitResponse null
            if (response.code == 429 || response.code == 418) {
                val now = System.currentTimeMillis()
                retryAt = now + (parseRetryAfter(response.header("Retry-After"), now) ?: 60_000).coerceIn(1_000, 86_400_000)
            }
            if (!response.isSuccessful) throw ExchangeHttpException(exchange, response.code, "Historical data unavailable")
            // If a CDN starts ignoring byte ranges, close the body without consuming the file.
            if (range != null && (response.code != 206 ||
                    !validRange(response.header("Content-Range"), range, maxBytes))) return@awaitResponse null
            val body = response.body
            if (body.contentLength() > maxBytes || body.source().request(maxBytes + 1L)) {
                throw ExchangeHttpException(exchange, response.code, "Oversized archive response", ExchangeFailureKind.INVALID_RESPONSE)
            }
            val bytes = body.source().readByteArray()
            bytes.takeIf { range == null || it.size == maxBytes }
        }
    }

    private fun validRange(header: String?, range: String, size: Int): Boolean {
        val fields = header?.let { CONTENT_RANGE.matchEntire(it) }?.groupValues ?: return false
        val first = fields[1].toLongOrNull() ?: return false
        val last = fields[2].toLongOrNull() ?: return false
        val total = fields[3].toLongOrNull() ?: return false
        if (last >= total || last - first != size - 1L) return false
        return if (range.startsWith('-')) last == total - 1 else range == "$first-$last"
    }

    private companion object {
        const val MAX_REQUEST = 3 * 1024 * 1024
        val CONTENT_RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
    }
}

/** Reject a broken archive member as a whole instead of silently turning bad rows into gaps. */
internal fun parseHistoricalCandles(data: ByteArray, interval: Long, gate: Boolean): List<Candle>? {
    val result = ArrayList<Candle>()
    val lines = data.inputStream().bufferedReader(Charsets.US_ASCII)
    lines.use {
        while (true) {
            val line = it.readLine() ?: break
            if (line.isBlank()) continue
            val fields = line.split(',')
            if (fields.size != (if (gate) 6 else 7)) return null
            val seconds = fields[0].toLongOrNull() ?: return null
            if (seconds !in 1..Long.MAX_VALUE / 1_000) return null
            val at = seconds * 1_000
            if (at % interval != 0L || (!gate && at <= (result.lastOrNull()?.openTime ?: 0L))) return null
            val open = fields[if (gate) 5 else 1].toDoubleOrNull() ?: return null
            val high = fields[if (gate) 3 else 2].toDoubleOrNull() ?: return null
            val low = fields[if (gate) 4 else 3].toDoubleOrNull() ?: return null
            val close = fields[if (gate) 2 else 4].toDoubleOrNull() ?: return null
            val volume = fields[if (gate) 1 else 5].toDoubleOrNull() ?: return null
            if (!high.isFinite() || low <= 0.0 || open !in low..high || close !in low..high ||
                !volume.isFinite() || volume < 0.0) return null
            result += Candle(at, open, high, low, close, volume)
        }
    }
    if (gate) {
        // Gate monthly files can contain several out-of-order blocks, even within a day.
        // Sort the validated rows, but never guess between records with the same timestamp.
        result.sortBy(Candle::openTime)
        for (i in 1 until result.size) if (result[i - 1].openTime == result[i].openTime) return null
    }
    return result
}
