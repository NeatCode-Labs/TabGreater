package com.neatcode.tabgreater.core.exchange.kraken

import com.neatcode.tabgreater.core.exchange.CandlePage
import com.neatcode.tabgreater.core.exchange.ChartDownload
import com.neatcode.tabgreater.core.exchange.ohlc.CandleAggregator
import com.neatcode.tabgreater.core.exchange.ohlc.parseHistoricalCandles
import com.neatcode.tabgreater.core.model.AssetClass
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.io.File

/**
 * Use the exchange's own OHLCVT records before the rolling REST window. A gap in publication
 * offers a separate window. Prefer small quarterly files to large multi-year minute histories.
 */
internal class KrakenHistory(client: OkHttpClient, base: String, directory: File? = null) {
    private val archives = KrakenArchives(client, base)
    private val disk = directory?.let(::KrakenCandleCache)
    private val lock = Mutex()
    private var cached: Pair<String, List<Candle>>? = null

    suspend fun before(
        market: Market, timeframe: Timeframe, end: Long, limit: Int, download: ChartDownload? = null,
    ): CandlePage = lock.withLock {
        if (end <= 0L || !supported(market, timeframe)) return EMPTY
        val from = when (timeframe) {
            Timeframe.MN1 -> Timeframe.D1
            Timeframe.M30 -> Timeframe.M15
            else -> timeframe
        }
        val pair = asset(market.base) + asset(market.quote)
        val name = "${pair}_${from.seconds / 60}.csv"
        val full = archives.full() ?: return EMPTY
        val all = full.members[name] ?: return EMPTY
        if (end <= full.start) return EMPTY
        if (end > full.cutoff) return EMPTY.copy(earlierEnd = full.cutoff)
        if (!all.small && disk?.contains(name, all) == true) {
            return disk.page(from, timeframe, end, limit, full.cutoff)
        }
        val quarter = if (!all.small) archives.quarterBefore(end) else null
        val edition = quarter?.takeIf { it.members[name]?.small == true } ?: full
        val entry = edition.members.getValue(name)
        if (!entry.small) {
            val cache = disk ?: return EMPTY
            // Never authorize a large download from a pan or as a side effect of changing charts.
            if (download == null) return EMPTY.copy(earlierEnd = end / Timeframe.D1.millis * Timeframe.D1.millis)
            val stored = cache.store(name, entry, download) { offset, size ->
                archives.chunk(edition, name, entry, offset, size)
            }
            if (!stored) return EMPTY
            return cache.page(from, timeframe, end, limit, full.cutoff)
        }

        val key = "$name:${entry.crc}"
        val rows = cached?.takeIf { it.first == key }?.second ?: run {
            cached = null
            val bytes = archives.small(edition, name, entry) ?: return EMPTY
            val rows = parseHistoricalCandles(bytes, from.millis, gate = false) ?: return EMPTY
            if (rows.isEmpty() || rows.first().openTime < edition.start || rows.last().openTime >= edition.cutoff) return EMPTY
            cached = key to rows
            rows
        }
        val bars = if (timeframe == from) rows else CandleAggregator.aggregate(rows, from, timeframe)
        val last = bars.binarySearchBy(end) { it.openTime }.let { if (it < 0) -it - 1 else it }
        if (last == 0) return EMPTY
        val start = (last - limit.coerceIn(1, 1_000)).coerceAtLeast(0)
        CandlePage(bars.subList(start, last).toList(), canLoadOlder = start > 0 || edition !== full)
    }

    companion object {
        const val BASE = "https://assets.kraken.com/marketing/institutions"
        private val EMPTY = CandlePage(emptyList(), canLoadOlder = false)
        private fun asset(symbol: String) = when (symbol) {
            "BTC" -> "XBT"
            "DOGE" -> "XDG"
            else -> symbol
        }

        fun supported(market: Market, timeframe: Timeframe): Boolean =
            market.assetClass == AssetClass.CRYPTO && timeframe != Timeframe.W1
    }
}
