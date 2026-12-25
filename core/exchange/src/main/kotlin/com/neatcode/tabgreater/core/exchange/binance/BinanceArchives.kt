package com.neatcode.tabgreater.core.exchange.binance

import com.neatcode.tabgreater.core.exchange.CandlePage
import com.neatcode.tabgreater.core.exchange.ohlc.ArchiveClient
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * On-demand reader for official Binance Vision USDⓈ-M futures kline ZIP archives:
 * `data.binance.vision/data/futures/um/{monthly,daily}/{klines,indexPriceKlines}/`.
 *
 * 404 responses return `null` from [ArchiveClient.read] so callers fall back gracefully to REST.
 */
internal class BinanceArchives(
    client: OkHttpClient,
    private val base: String = BASE,
) {
    private val files = ArchiveClient(ExchangeId.BINANCE, client)
    private val lock = Mutex()
    private var cached: Pair<String, List<Candle>>? = null

    suspend fun before(
        market: Market,
        source: PriceBasis,
        timeframe: Timeframe,
        end: Long,
        limit: Int,
    ): CandlePage? = withContext(Dispatchers.IO) {
        if (source == PriceBasis.MARK || end <= 0L || !SYMBOL.matches(market.nativeSymbol)) {
            return@withContext null
        }
        val kind = if (source == PriceBasis.INDEX) "indexPriceKlines" else "klines"
        val day = Instant.ofEpochMilli(end - 1L).atZone(ZoneOffset.UTC).toLocalDate()
        val month = YearMonth.from(day)
        lock.withLock {
            val rows = loadMonthly(market.nativeSymbol, kind, timeframe, month, source)
                ?: loadDaily(market.nativeSymbol, kind, timeframe, day, source)
                ?: return@withLock null
            val last = rows.binarySearchBy(end) { it.openTime }.let { if (it < 0) -it - 1 else it }
            if (last <= 0) return@withLock null
            val start = (last - limit.coerceIn(1, 1_500)).coerceAtLeast(0)
            CandlePage(rows.subList(start, last).toList(), canLoadOlder = true)
        }
    }

    private suspend fun loadMonthly(
        symbol: String,
        kind: String,
        timeframe: Timeframe,
        month: YearMonth,
        source: PriceBasis,
    ): List<Candle>? {
        val stamp = MONTH_FMT.format(month)
        val stem = "$symbol-${timeframe.id}-$stamp"
        val url = "${base.trimEnd('/')}/monthly/$kind/$symbol/${timeframe.id}/$stem.zip"
        return loadZip(url, "$stem.csv", source)
    }

    private suspend fun loadDaily(
        symbol: String,
        kind: String,
        timeframe: Timeframe,
        day: LocalDate,
        source: PriceBasis,
    ): List<Candle>? {
        val stamp = DAY_FMT.format(day)
        val stem = "$symbol-${timeframe.id}-$stamp"
        val url = "${base.trimEnd('/')}/daily/$kind/$symbol/${timeframe.id}/$stem.zip"
        return loadZip(url, "$stem.csv", source)
    }

    private suspend fun loadZip(url: String, expectedEntry: String, source: PriceBasis): List<Candle>? {
        cached?.takeIf { it.first == url }?.let { return it.second }
        val packed = files.read(url, MAX_ZIP_BYTES) ?: return null
        val csv = ZipInputStream(packed.inputStream()).use { zip ->
            val entry = zip.nextEntry ?: return null
            if (entry.name != expectedEntry) return null
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = zip.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_CSV_BYTES) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        val parsed = parseBinanceArchiveCsv(csv, includeVolume = source == PriceBasis.LAST) ?: return null
        cached = url to parsed
        return parsed
    }

    companion object {
        const val BASE = "https://data.binance.vision/data/futures/um"
        private const val MAX_ZIP_BYTES = 2 * 1024 * 1024
        private const val MAX_CSV_BYTES = 8 * 1024 * 1024
        private val SYMBOL = Regex("[A-Za-z0-9_]{1,60}")
        private val MONTH_FMT = DateTimeFormatter.ofPattern("uuuu-MM", Locale.ROOT)
        private val DAY_FMT = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)
    }
}

internal fun parseBinanceArchiveCsv(bytes: ByteArray, includeVolume: Boolean): List<Candle>? {
    val result = ArrayList<Candle>()
    bytes.inputStream().bufferedReader(Charsets.UTF_8).use { reader ->
        var firstLine = true
        while (true) {
            val raw = reader.readLine() ?: break
            val line = if (firstLine) raw.removePrefix("\uFEFF") else raw
            firstLine = false
            if (line.isBlank()) continue
            val fields = line.split(',')
            // Skip optional header row (`open_time,open,high,low,close,volume,...`)
            val openTime = fields[0].trim().toLongOrNull()
            if (openTime == null) {
                if (result.isEmpty() && fields[0].trim().equals("open_time", ignoreCase = true)) continue
                return null
            }
            if (fields.size < 6 || openTime <= 0L) return null
            val open = fields[1].trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val high = fields[2].trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val low = fields[3].trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val close = fields[4].trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val volume = if (includeVolume) {
                fields[5].trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
            } else 0.0
            if (low > high || open !in low..high || close !in low..high) return null
            result += Candle(openTime, open, high, low, close, volume, closed = true)
        }
    }
    if (result.isEmpty()) return null
    result.sortBy(Candle::openTime)
    return result
}
