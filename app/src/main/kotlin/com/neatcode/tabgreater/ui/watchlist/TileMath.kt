package com.neatcode.tabgreater.ui.watchlist

import com.neatcode.tabgreater.core.data.repo.HistoryState
import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Ticker
import kotlin.math.abs

/**
 * The raw numbers one tile shows, before formatting. Pure Kotlin so the whole per-tile maths is
 * unit-testable without a view model (`TileMathTest`).
 *
 * @property price last traded price (or indicative index price for TradFi sessions); `null` while
 *   neither the ticker nor the history has arrived.
 * @property changePct signed percentage over the watchlist's period.
 * @property absChange the same change in quote units (`last - open`).
 * @property high highest price of the period, [low] the lowest, [volume] the base volume.
 */
internal data class TileNumbers(
    val price: Double? = null,
    val changePct: Double? = null,
    val absChange: Double? = null,
    val high: Double? = null,
    val low: Double? = null,
    val volume: Double? = null,
)

/**
 * Whether [spark] is a verified index-price window matching [period], so an indicative TradFi tile
 * can derive its percentage, absolute change, high and low from the same index basis as its price.
 */
internal fun usesIndexSparkline(
    indicativeIndex: Boolean,
    period: SparkPeriod,
    chartPeriod: SparkPeriod,
    spark: Sparkline?,
): Boolean =
    indicativeIndex &&
        chartPeriod == period &&
        spark != null &&
        spark.history == HistoryState.VERIFIED &&
        spark.priceBasis == PriceBasis.INDEX &&
        !spark.isEmpty

/**
 * Assembles everything a tile needs from the live ticker and the cached sparkline window.
 *
 * The selected period drives all the statistics. A longer daily index chart can supply
 * the latest price, but its first close must never become an hourly or 24 h comparison.
 *
 * When [indicativeIndex] is `true`:
 * - A verified [PriceBasis.INDEX] sparkline matching [period] supplies `changePct`, `absChange`,
 *   `high` and `low` (while 24 h `volume` stays on the contract ticker, since indices have no
 *   traded volume).
 * - Without a verified index sparkline (for example on Hyperliquid, or before index candles load),
 *   stats stay strictly on the contract's `LAST` basis so `absChange`, `changePct` and tile
 *   direction never mix an index price with a `LAST` open or candle window.
 */
internal fun tileNumbers(
    period: SparkPeriod,
    ticker: Ticker?,
    spark: Sparkline?,
    chartPeriod: SparkPeriod = period,
    priceOverride: Double? = null,
    indicativeIndex: Boolean = false,
): TileNumbers {
    val price = priceOverride ?: ticker?.last ?: spark?.lastClose
    val verifiedSpark = spark?.takeIf { chartPeriod == period && it.history == HistoryState.VERIFIED }
    val daily = period == SparkPeriod.HOURS_24
    if (usesIndexSparkline(indicativeIndex, period, chartPeriod, verifiedSpark)) {
        val indexSpark = checkNotNull(verifiedSpark)
        val current = price ?: indexSpark.lastClose
        val finiteCurrent = current?.takeIf { it.isFinite() }
        return TileNumbers(
            price = price,
            changePct = windowChange(indexSpark, current),
            absChange = windowAbsChange(indexSpark, current),
            high = indexSpark.high?.let { if (finiteCurrent != null) it.coerceAtLeast(finiteCurrent) else it },
            low = indexSpark.low?.let { if (finiteCurrent != null) it.coerceAtMost(finiteCurrent) else it },
            volume = if (daily) ticker?.volumeBase24h else null,
        )
    }
    val changePct = changePct(period, ticker, verifiedSpark, priceOverride, indicativeIndex)
    return TileNumbers(
        price = price,
        changePct = changePct,
        absChange = absChange(daily, ticker, verifiedSpark),
        high = if (daily) ticker?.high24h ?: verifiedSpark?.high else verifiedSpark?.high,
        low = if (daily) ticker?.low24h ?: verifiedSpark?.low else verifiedSpark?.low,
        volume = if (daily) ticker?.volumeBase24h ?: verifiedSpark?.volume else verifiedSpark?.volume,
    )
}

/**
 * `+1.10 (0.04%)` — the signed absolute change followed by the **unsigned** percentage with two
 * decimals. `null` when either half is unknown.
 */
internal fun absChangeText(absChange: Double?, changePct: Double?, precision: Int): String? {
    if (absChange == null || changePct == null || !changePct.isFinite()) return null
    val signed = PriceFormat.formatSignedAbs(absChange, precision)
    // A rounded zero has no direction, even when the source can report a signed percentage.
    // Leave the change row to the percentage alone in that case.
    if (!signed.startsWith('+') && !signed.startsWith('-')) return null
    return "$signed (${PriceFormat.formatPrice(abs(changePct), CHANGE_DECIMALS)}%)"
}

/**
 * 24 h uses the exchange's own statistic (falling back to the open price, then to the window);
 * every other period is measured across the sparkline window itself. When [indicativeIndex] is
 * `true` and [spark] is a verified [PriceBasis.INDEX] window, the index window drives all periods.
 */
internal fun changePct(
    period: SparkPeriod,
    ticker: Ticker?,
    spark: Sparkline?,
    priceOverride: Double? = null,
    indicativeIndex: Boolean = false,
): Double? {
    if (usesIndexSparkline(indicativeIndex, period, period, spark)) {
        val current = priceOverride ?: ticker?.indexPrice ?: spark?.lastClose
        return windowChange(spark, current)
    }
    return if (period == SparkPeriod.HOURS_24) {
        ticker?.changePct24h ?: openChange(ticker) ?: windowChange(spark)
    } else {
        windowChange(spark)
    }
}

/**
 * The change in quote units. Over 24 h the open price is preferred (always measured against
 * `ticker.last`, never against an indicative index price); when the exchange only publishes the
 * percentage the open is reconstructed from `ticker.last` (`last / (1 + pct/100)`), and as a last
 * resort the sparkline window's close minus first close is used — the same order as [changePct],
 * so the two lines on a tile always describe the same move.
 */
private fun absChange(daily: Boolean, ticker: Ticker?, spark: Sparkline?): Double? {
    if (daily && ticker != null) {
        val open = ticker.open24h
        if (open != null) return ticker.last - open
        val pct = ticker.changePct24h
        if (pct != null) {
            val factor = 1.0 + pct / 100.0
            if (factor == 0.0) return null
            val reconstructed = ticker.last - ticker.last / factor
            return reconstructed.takeIf { it.isFinite() }
        }
    }
    return windowAbsChange(spark)
}

private fun openChange(ticker: Ticker?): Double? {
    val open = ticker?.open24h ?: return null
    if (open == 0.0) return null
    return (ticker.last - open) / open * 100.0
}

private fun windowChange(spark: Sparkline?, current: Double? = spark?.lastClose): Double? {
    val first = spark?.firstClose ?: return null
    val last = current ?: return null
    if (first == 0.0 || !first.isFinite() || !last.isFinite()) return null
    return (last - first) / first * 100.0
}

private fun windowAbsChange(spark: Sparkline?, current: Double? = spark?.lastClose): Double? {
    val first = spark?.firstClose ?: return null
    val last = current ?: return null
    if (!first.isFinite() || !last.isFinite()) return null
    return last - first
}

/**
 * The window with its newest close pulled up to [price], the live quote matching this sparkline's
 * price basis.
 *
 * The bar at the right-hand edge is still forming — its close *is* the live quote — but it only
 * moves when the exchange pushes a kline, which on Kraken waits for the pair's next trade and on
 * MEXC for the next 60 s poll, so the mini-chart can sit frozen next to a price that is moving.
 * [Sparkline.high] and [Sparkline.low] are widened with it, so a tile can never print a price
 * outside its own range; [Sparkline.firstClose] and [Sparkline.volume] belong to the closed bars
 * and are left alone.
 */
internal fun Sparkline.withLast(price: Double?): Sparkline {
    if (price == null || !forming || isEmpty || lastClose == price) return this
    val moved = points.copyOf()
    moved[moved.lastIndex] = price.toFloat()
    return copy(
        points = moved,
        lastClose = price,
        high = high?.coerceAtLeast(price),
        low = low?.coerceAtMost(price),
    )
}

/**
 * Whether a new quote would draw a different tile: every field [tileNumbers] reads, and no other.
 *
 * Data-class equality cannot stand in for it — it also counts the exchange timestamp, the bid, the
 * ask and the quote volume, and a Binance ticker stream pushes an update about once a second
 * whether or not a trade happened, so most ticks change none of the seven numbers below.
 */
internal fun redrawsTile(shown: Ticker, next: Ticker): Boolean =
    shown.last != next.last ||
        shown.indexPrice != next.indexPrice ||
        shown.changePct24h != next.changePct24h ||
        shown.open24h != next.open24h ||
        shown.high24h != next.high24h ||
        shown.low24h != next.low24h ||
        shown.volumeBase24h != next.volumeBase24h

/**
 * Whether a new candle window would draw a different tile: the drawn points, price basis and the
 * numbers taken from them. `Sparkline` equality also counts `updatedAt`, which every REST refresh
 * moves even when it rewrites the very same candles.
 */
internal fun redrawsTile(shown: Sparkline, next: Sparkline): Boolean =
    shown.forming != next.forming ||
        shown.priceBasis != next.priceBasis ||
        !shown.points.contentEquals(next.points) ||
        shown.firstClose != next.firstClose ||
        shown.lastClose != next.lastClose ||
        shown.high != next.high ||
        shown.low != next.low ||
        shown.volume != next.volume

/** Percentages always print with two decimals, whatever the market's precision is. */
private const val CHANGE_DECIMALS = 2
