package com.neatcode.tabgreater.core.exchange.gate

import com.neatcode.tabgreater.core.exchange.CandlePage
import com.neatcode.tabgreater.core.exchange.ohlc.ArchiveClient
import com.neatcode.tabgreater.core.exchange.ohlc.CandleAggregator
import com.neatcode.tabgreater.core.exchange.ohlc.parseHistoricalCandles
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Older Gate spot and USDT-futures trade candles are monthly gzipped CSVs, one file per pair/contract
 * and resolution (`spot/` or `futures_usdt/`). Only `PriceBasis.LAST` uses this archive.
 */
internal class GateHistory(client: OkHttpClient, private val base: String) {
    private val files = ArchiveClient(ExchangeId.GATE, client)
    private val lock = Mutex()
    private var cached: Pair<String, List<Candle>>? = null

    suspend fun before(
        market: Market,
        timeframe: Timeframe,
        end: Long,
        limit: Int,
        quantoMultiplier: Double = 1.0,
    ): CandlePage = lock.withLock {
        if (!supported(timeframe) || end <= 0L || !PAIR.matches(market.nativeSymbol)) return EMPTY
        val isFutures = market.instrumentKind == InstrumentKind.PERPETUAL || market.key.base.startsWith("PERP_")
        val from = when (timeframe) {
            Timeframe.M15, Timeframe.M30 -> Timeframe.M5
            else -> timeframe
        }
        val month = MONTH.format(Instant.ofEpochMilli(end - 1))
        val rows = candles(market, isFutures, from, timeframe, month, if (isFutures) quantoMultiplier else 1.0)
        if (rows == null) {
            // Gate's minute snapshot fallback applies ONLY to spot, never to futures_usdt.
            if (isFutures || from.millis >= Timeframe.H1.millis) return EMPTY
            val previousMonth = MINUTE_SNAPSHOTS.firstOrNull { it < month } ?: return EMPTY
            val previous = candles(market, false, from, timeframe, previousMonth, 1.0) ?: return EMPTY
            val last = previous.lastOrNull()?.openTime ?: return EMPTY
            val cutoff = (last / Timeframe.D1.millis + 1) * Timeframe.D1.millis
            return CandlePage(emptyList(), canLoadOlder = false, earlierEnd = cutoff.takeIf { it < end })
        }
        val last = rows.binarySearchBy(end) { it.openTime }.let { if (it < 0) -it - 1 else it }
        if (last == 0) return EMPTY
        val start = (last - limit.coerceIn(1, 1_000)).coerceAtLeast(0)
        CandlePage(rows.subList(start, last).toList())
    }

    private suspend fun candles(
        market: Market,
        isFutures: Boolean,
        from: Timeframe,
        timeframe: Timeframe,
        month: String,
        volumeMultiplier: Double,
    ): List<Candle>? {
        val segment = if (isFutures) "futures_usdt" else "spot"
        val url = "${base.trimEnd('/')}/$segment/candlesticks_${from.id}/$month/${market.nativeSymbol}-$month.csv.gz"
        val key = "$url#${timeframe.id}#$volumeMultiplier"
        cached?.takeIf { it.first == key }?.let { return it.second }
        val packedLimit = when (from) {
            Timeframe.M1 -> 2 * 1024 * 1024
            Timeframe.M5 -> 512 * 1024
            else -> 128 * 1024
        }
        val packed = files.read(url, packedLimit) ?: return null
        val bytes = GZIPInputStream(packed.inputStream()).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val block = ByteArray(8192)
            while (true) {
                val count = input.read(block)
                if (count < 0) break
                if (out.size() + count > packedLimit * 4) return emptyList()
                out.write(block, 0, count)
            }
            out.toByteArray()
        }
        val raw = parseHistoricalCandles(bytes, from.millis, gate = true) ?: return emptyList()
        if (raw.isEmpty() || MONTH.format(Instant.ofEpochMilli(raw.first().openTime)) != month ||
            MONTH.format(Instant.ofEpochMilli(raw.last().openTime)) != month
        ) return emptyList()
        val rows = if (volumeMultiplier == 1.0) raw else raw.map { it.copy(volume = it.volume * volumeMultiplier) }
        val bars = if (from == timeframe) rows else CandleAggregator.aggregate(rows, from, timeframe)
        cached = key to bars
        return bars
    }

    companion object {
        const val BASE = "https://download.gatedata.org"
        private val PAIR = Regex("[A-Za-z0-9]+_[A-Za-z0-9]+")
        private val MONTH = DateTimeFormatter.ofPattern("uuuuMM", Locale.ROOT).withZone(ZoneOffset.UTC)
        private val MINUTE_SNAPSHOTS = listOf("202405", "202403")
        private val EMPTY = CandlePage(emptyList(), canLoadOlder = false)

        fun supported(timeframe: Timeframe): Boolean = timeframe.millis <= Timeframe.H4.millis
    }
}
