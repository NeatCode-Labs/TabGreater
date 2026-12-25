package com.neatcode.tabgreater.core.exchange.binance

import com.neatcode.tabgreater.core.exchange.ohlc.ArchiveClient
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream

/** One daily file, only for an explicitly selected historical day with the OI pane enabled. */
internal class BinanceInterestArchive(client: OkHttpClient, private val base: String) {
    private val files = ArchiveClient(ExchangeId.BINANCE, client)

    suspend fun day(market: Market, timeframe: Timeframe, before: Long): List<BinanceOpenInterest> =
        withContext(Dispatchers.IO) {
            val symbol = market.nativeSymbol
            val span = Timeframe.D1.millis
            if (before < span || before % span != 0L || timeframe.millis >= span ||
                !SYMBOL.matches(symbol)) return@withContext emptyList()
            val date = Instant.ofEpochMilli(before - span).atZone(ZoneOffset.UTC).toLocalDate()
            val stem = "$symbol-metrics-$date"
            val body = files.read("${base.trimEnd('/')}/$symbol/$stem.zip", 128 * 1024) ?: return@withContext emptyList()
            val lines = ZipInputStream(body.inputStream()).use { zip ->
                val item = zip.nextEntry ?: return@withContext emptyList()
                if (item.name != "$stem.csv") return@withContext emptyList()
                val output = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(4096)
                while (true) {
                    val count = zip.read(chunk)
                    if (count < 0) break
                    if (output.size() + count > 256 * 1024) return@withContext emptyList()
                    output.write(chunk, 0, count)
                }
                output.toByteArray().toString(Charsets.UTF_8).removePrefix("\uFEFF").lines()
            }
            if (!lines.first().startsWith("create_time,symbol,sum_open_interest,sum_open_interest_value,")) {
                return@withContext emptyList()
            }
            // Files are not always in timestamp order. Do not shift a sample into another bar.
            val step = maxOf(timeframe.millis, Timeframe.M5.millis)
            val samples = mutableMapOf<Long, BinanceOpenInterest>()
            for (line in lines.drop(1)) {
                if (line.isBlank()) continue
                val fields = line.split(',', limit = 5)
                if (fields.size != 5 || fields[1] != symbol) return@withContext emptyList()
                val at = runCatching { LocalDateTime.parse(fields[0], FORMAT).toInstant(ZoneOffset.UTC).toEpochMilli() }
                    .getOrNull() ?: return@withContext emptyList()
                if (at !in before - span until before || at % Timeframe.M5.millis != 0L) return@withContext emptyList()
                if (at % step != 0L) continue
                val value = openInterest(at, fields[2], fields[3]) ?: continue
                val previous = samples.put(at, value)
                if (previous != null && previous != value) return@withContext emptyList()
            }
            samples.values.sortedBy { it.timestamp }
        }

    companion object {
        const val BASE = "https://data.binance.vision/data/futures/um/daily/metrics"
        private val SYMBOL = Regex("[A-Za-z0-9_]{1,60}")
        private val FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", java.util.Locale.ROOT)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT)
    }
}
