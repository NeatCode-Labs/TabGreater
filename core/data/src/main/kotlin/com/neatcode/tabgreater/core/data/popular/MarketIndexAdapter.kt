package com.neatcode.tabgreater.core.data.popular

import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.exchange.ExchangeAdapter
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.IndexSample
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform

/** A local catalogue over a shared daily ranking. No trade stream or synthetic OHLCV. */
class MarketIndexAdapter(private val repository: PopularPairsRepository) : ExchangeAdapter {
    override val id = ExchangeId.INDICES
    override val nativeTimeframes = emptySet<Timeframe>()

    override suspend fun listMarkets(): List<Market> = MarketIndex.entries.map { index ->
        Market(
            key = index.key,
            nativeSymbol = index.symbol,
            pricePrecision = if (index.dominance) 2 else 0,
            instrumentKind = InstrumentKind.INDEX,
            displayName = index.symbol,
            description = index.title,
            venue = "Daily · Top 125",
        )
    }

    override suspend fun fetchTickers(markets: List<Market>): List<Ticker> = tickers(markets, repository.samples())

    override fun watchTickers(markets: List<Market>): Flow<Ticker> = repository.observeIndices().transform { readings ->
        tickers(markets, readings.samples).forEach { emit(it) }
    }

    /**
     * Accept the adjacent prior UTC day within 18h..36h (covering Doze/clock drift), or fall back
     * to the nearest prior UTC day sample so 24 h change is not dropped on a slightly early/late fetch.
     */
    private fun dayAnchor(samples: List<IndexSample>, latest: IndexSample): IndexSample? {
        val priorDay = samples.lastOrNull { it.utcDay == latest.utcDay - 1L } ?: return null
        val delta = latest.fetchedAtMs - priorDay.fetchedAtMs
        return priorDay.takeIf { delta in MIN_DAY_ANCHOR_MS..MAX_DAY_ANCHOR_MS } ?: priorDay
    }

    private fun tickers(markets: List<Market>, samples: List<IndexSample>): List<Ticker> {
        val latest = samples.lastOrNull() ?: return emptyList()
        val previous = dayAnchor(samples, latest)
        return markets.mapNotNull { market ->
            val index = MarketIndex.from(market.key) ?: return@mapNotNull null
            val last = index.value(latest.caps)
            val open = previous?.let { index.value(it.caps) }
            Ticker(
                key = market.key, last = last, open24h = open,
                changePct24h = open?.let { (last / it - 1) * 100 },
                timestamp = latest.fetchedAtMs,
            )
        }
    }

    internal fun observeSpark(key: MarketKey, period: SparkPeriod): Flow<Sparkline> =
        repository.observeIndices().map { spark(key, period, it.samples) }

    internal suspend fun cachedSpark(key: MarketKey, period: SparkPeriod): Sparkline =
        spark(key, period, repository.savedSamples())

    private fun spark(key: MarketKey, period: SparkPeriod, samples: List<IndexSample>): Sparkline {
        val index = MarketIndex.from(key) ?: return Sparkline.EMPTY
        val last = samples.lastOrNull() ?: return Sparkline.EMPTY
        val days = when (period) {
            SparkPeriod.HOUR_1 -> return Sparkline.EMPTY
            SparkPeriod.HOURS_24 -> 1
            SparkPeriod.DAYS_7 -> 7
            SparkPeriod.DAYS_30 -> 30
        }
        val periodSamples = if (period == SparkPeriod.HOURS_24) {
            listOf(dayAnchor(samples, last) ?: return Sparkline.EMPTY, last)
        } else {
            samples.takeLastWhile { it.utcDay >= last.utcDay - days }
        }
        // A sparkline is evenly spaced and cannot draw a break. Keep only the contiguous
        // suffix so an offline week does not become a line between two unrelated dates.
        val start = periodSamples.indices.lastOrNull { i ->
            i > 0 && periodSamples[i].utcDay - periodSamples[i - 1].utcDay > 1
        } ?: 0
        val window = periodSamples.drop(start)
        if (window.size < 2) return Sparkline.EMPTY
        val values = window.map { index.value(it.caps) }
        // A shorter recording must not be presented as the full requested period's change.
        val full = window.first().utcDay == last.utcDay - days
        return Sparkline(
            points = FloatArray(values.size) { values[it].toFloat() },
            firstClose = values.first().takeIf { full }, lastClose = values.last(),
            high = null, low = null, volume = null, updatedAt = last.fetchedAtMs, forming = false,
        )
    }

    override suspend fun fetchOHLCV(market: Market, timeframe: Timeframe, endTime: Long?, limit: Int) = emptyList<Candle>()
    override fun watchKlines(market: Market, timeframe: Timeframe) = emptyFlow<Candle>()

    private companion object {
        const val MIN_DAY_ANCHOR_MS = 18L * 3_600_000L
        const val MAX_DAY_ANCHOR_MS = 36L * 3_600_000L
    }
}
