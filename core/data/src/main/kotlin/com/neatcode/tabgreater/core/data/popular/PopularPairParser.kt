package com.neatcode.tabgreater.core.data.popular

import com.neatcode.tabgreater.core.model.IndexCaps
import java.time.Instant

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * Turns one CoinGecko `/coins/markets` body into the quick-add pairs of the "+ Ticker" screen.
 *
 * Pure Kotlin on purpose: no Android, no OkHttp, no clock — the network lives in
 * [CoinGeckoPopularPairsSource], the caching in [PopularPairsRepository], so this class can be
 * tested with a JSON fixture. Unknown keys are ignored (the endpoint returns ~25 fields per coin
 * and adds new ones over time), and a body that cannot be decoded yields an empty list rather
 * than an exception: the caller treats "empty" as "keep the cache".
 *
 * @property quote quote asset appended to every ranked base, `USDT` by default.
 */
class PopularPairParser(private val quote: String = POPULAR_QUOTE) {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The first [limit] chartable bases of [body], highest market cap first, as `BASE/[quote]`.
     * Stablecoins and wrapped / staked receipts are dropped by [PopularPairRules].
     */
    fun parse(body: String, limit: Int = DEFAULT_LIMIT): List<String> = ranking(body, limit)?.pairs.orEmpty()

    fun ranking(body: String, limit: Int = DEFAULT_LIMIT): MarketRanking? {
        if (limit <= 0) return null
        val coins = try {
            json.decodeFromString<List<CoinDto>>(body)
        } catch (e: SerializationException) {
            return null
        }
        val ordered = coins.sortedByDescending { it.marketCap ?: 0.0 }
        val pairs = ordered.asSequence()
            // The endpoint is already ordered by market cap; re-sorting keeps this correct even
            // if a caller ever passes an unordered body. sortedByDescending is stable, so rows
            // without a market cap keep the feed's own order.
            .filterNot { PopularPairRules.isExcluded(it.id, it.symbol, it.name) }
            .map { it.symbol.trim().uppercase(Locale.ROOT) }
            .filter { SYMBOL.matches(it) }
            .distinct()
            .take(limit)
            .map { "$it/$quote" }
            .toList()
        if (pairs.isEmpty()) return null
        val updated = ordered.mapNotNull { coin ->
            coin.lastUpdated?.let { raw -> runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull() }
        }.maxOrNull()
        return MarketRanking(pairs, caps(ordered), updated)
    }

    /**
     * A response with at least [MIN_INDEX_COINS] distinct valid positive-cap coins (including
     * bitcoin, ethereum and tether) can compute the daily crypto market indices cleanly even if
     * CoinGecko temporarily omits or nulls a few trailing coins out of the requested 125.
     */
    private fun caps(ordered: List<CoinDto>): IndexCaps? {
        val valid = ordered.asSequence()
            .filter { it.id.isNotBlank() && (it.marketCap ?: 0.0).let { cap -> cap.isFinite() && cap > 0.0 } }
            .distinctBy { it.id }
            .toList()
        if (valid.size < MIN_INDEX_COINS) return null
        val amounts = valid.associate { it.id to requireNotNull(it.marketCap) }
        return IndexCaps(
            total = amounts.values.sum(),
            bitcoin = amounts["bitcoin"] ?: return null,
            ethereum = amounts["ethereum"] ?: return null,
            tether = amounts["tether"] ?: return null,
            topTen = valid.take(10).sumOf { requireNotNull(it.marketCap) },
        ).takeIf { it.valid }
    }

    /** The fields of a `/coins/markets` row this app reads; everything else is ignored. */
    @Serializable
    private data class CoinDto(
        val id: String = "",
        val symbol: String = "",
        val name: String = "",
        @SerialName("market_cap") val marketCap: Double? = null,
        @SerialName("last_updated") val lastUpdated: String? = null,
    )

    private companion object {
        const val DEFAULT_LIMIT = 5
        const val MIN_INDEX_COINS = 100

        /** Guards against a junk ticker becoming a search query. */
        val SYMBOL = Regex("^[A-Z0-9]{2,15}$")
    }
}
