package com.neatcode.tabgreater.core.model

import kotlinx.serialization.Serializable

/** TabGreater's own daily USD market-cap basket, distinct from tradable contracts. */
enum class MarketIndex(val symbol: String, val title: String, val dominance: Boolean = false) {
    BTC_D("BTC.D", "Bitcoin dominance", true),
    ETH_D("ETH.D", "Ethereum dominance", true),
    USDT_D("USDT.D", "Tether dominance", true),
    TOTAL("TOTAL", "Top 125 market cap"),
    TOTAL2("TOTAL2", "Market cap excluding Bitcoin"),
    TOTAL3("TOTAL3", "Market cap excluding Bitcoin and Ethereum"),
    OTHERS("OTHERS", "Market cap outside the top 10"),
    OTHERS_D("OTHERS.D", "Dominance outside the top 10", true);

    val key: MarketKey get() = MarketKey.of(ExchangeId.INDICES, symbol, if (dominance) "PCT" else "USD")

    fun value(caps: IndexCaps): Double = with(caps) {
        when (this@MarketIndex) {
            BTC_D -> bitcoin / total * 100
            ETH_D -> ethereum / total * 100
            USDT_D -> tether / total * 100
            TOTAL -> total
            TOTAL2 -> total - bitcoin
            TOTAL3 -> total - bitcoin - ethereum
            OTHERS -> total - topTen
            OTHERS_D -> (total - topTen) / total * 100
        }
    }

    fun format(value: Double): String = when {
        !value.isFinite() -> PriceFormat.NO_VALUE
        dominance -> PriceFormat.formatPrice(value, 2) + "%"
        value >= 1e12 -> "$" + PriceFormat.formatPrice(value / 1e12, 3) + "T"
        value >= 1e9 -> "$" + PriceFormat.formatPrice(value / 1e9, 2) + "B"
        else -> "$" + PriceFormat.formatVolume(value)
    }

    companion object {
        const val DAY_MS = 86_400_000L

        /** Only the drawing uses this window. A daily series cannot show intraday movement. */
        fun chartPeriod(key: MarketKey, selected: SparkPeriod): SparkPeriod = when {
            key.exchange != ExchangeId.INDICES -> selected
            selected == SparkPeriod.HOUR_1 || selected == SparkPeriod.HOURS_24 -> SparkPeriod.DAYS_30
            else -> selected
        }

        /** Consecutive UTC days include both endpoints. Two readings give only a diagonal. */
        fun chartDays(pointCount: Int): Int? = if (pointCount >= 3) pointCount - 1 else null

        fun from(key: MarketKey): MarketIndex? =
            if (key.exchange != ExchangeId.INDICES) null else entries.firstOrNull { it.key == key }
    }
}

/** Only the sums needed for the eight indices are retained. Individual asset lists stay off disk. */
@Serializable
data class IndexCaps(val total: Double, val bitcoin: Double, val ethereum: Double, val tether: Double, val topTen: Double) {
    val valid: Boolean get() = total.isFinite() && topTen < total && topTen >= bitcoin + ethereum + tether &&
        bitcoin > 0 && ethereum > 0 && tether > 0
}

@Serializable
data class IndexSample(val fetchedAtMs: Long, val caps: IndexCaps, val sourceTimeMs: Long? = null) {
    /** Use the same calendar day for filtering, deduplication and gaps in every time zone. */
    val utcDay: Long get() = fetchedAtMs / MarketIndex.DAY_MS
}
