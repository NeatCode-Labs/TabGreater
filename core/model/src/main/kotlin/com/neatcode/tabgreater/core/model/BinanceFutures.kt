package com.neatcode.tabgreater.core.model

import kotlinx.serialization.Serializable

/** Price basis for derivative charts and indicative quotes. */
@Serializable
enum class PriceBasis {
    LAST,
    MARK,
    INDEX,
}

/** Legacy 2-value alias kept compatible until Stage 1B switches `:app`/`:feature:chart` to [PriceBasis]. */
enum class BinanceFuturesPrice {
    MARK,
    INDEX;

    fun toPriceBasis(): PriceBasis = when (this) {
        MARK -> PriceBasis.MARK
        INDEX -> PriceBasis.INDEX
    }
}

/** Funding is a fraction (0.0001 is 0.01%). Times are UTC epoch milliseconds. */
data class BinanceFuturesMetrics(
    val markPrice: Double? = null,
    val indexPrice: Double? = null,
    val fundingRate: Double? = null,
    val nextFundingTime: Long? = null,
    val priceTimestamp: Long? = null,
    val openInterest: BinanceOpenInterest? = null,
)

/** Generalized alias for multi-venue derivative metrics (Binance & Gate.io Futures). */
typealias DerivativesMetrics = BinanceFuturesMetrics

/** Quantity is the exchange's reported open interest. Notional is in the quote asset, when available. */
data class BinanceOpenInterest(val timestamp: Long, val quantity: Double, val notional: Double? = null)
