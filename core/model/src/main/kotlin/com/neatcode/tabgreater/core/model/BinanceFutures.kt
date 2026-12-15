package com.neatcode.tabgreater.core.model

enum class BinanceFuturesPrice { MARK, INDEX }

/** Funding is a fraction (0.0001 is 0.01%). Times are UTC epoch milliseconds. */
data class BinanceFuturesMetrics(
    val markPrice: Double? = null,
    val indexPrice: Double? = null,
    val fundingRate: Double? = null,
    val nextFundingTime: Long? = null,
    val priceTimestamp: Long? = null,
    val openInterest: BinanceOpenInterest? = null,
)

/** Quantity is the exchange's reported open interest. Notional is in the quote asset, when available. */
data class BinanceOpenInterest(val timestamp: Long, val quantity: Double, val notional: Double? = null)
