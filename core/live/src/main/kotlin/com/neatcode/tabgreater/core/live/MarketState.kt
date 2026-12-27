package com.neatcode.tabgreater.core.live

import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Ticker

enum class PriceFreshness { MISSING, CACHED, CURRENT, OLD, MARKET_CLOSED }

data class MarketState(
    val ticker: Ticker? = null,
    val confirmedAtElapsedMs: Long? = null,
    val confirmedAtEpochMs: Long? = null,
    val freshness: PriceFreshness = if (ticker == null) PriceFreshness.MISSING else PriceFreshness.CACHED,
    val failure: ExchangeFailureKind? = null,
    val retryAfterMs: Long = 0,
    /** An observed, empty tile is still waiting for its first in-flight snapshot. */
    val loadingFirstPrice: Boolean = false,
    val tradingSchedule: MarketHours = MarketHours.ALWAYS_24_7,
    val requestProblem: PriceRequestProblem? = null,
) {
    /** Uses the same monotonic clock as the network transition, even for an unchanged price. */
    fun confirmedAfter(elapsedMs: Long): Boolean = confirmedAtElapsedMs != null && confirmedAtElapsedMs > elapsedMs

    fun aged(now: Long): MarketState = copy(freshness = when {
        ticker == null -> PriceFreshness.MISSING
        confirmedAtElapsedMs == null -> when {
            ticker.tradingPaused || failure == ExchangeFailureKind.MARKET_PAUSED -> PriceFreshness.OLD
            else -> PriceFreshness.CACHED
        }
        tradingSchedule == MarketHours.TRADFI_SESSION && now - confirmedAtElapsedMs < STALE_AFTER_MS &&
            (ticker.tradingPaused || failure == ExchangeFailureKind.MARKET_PAUSED ||
                tradeAgeAtReceipt() >= STALE_AFTER_MS) -> PriceFreshness.MARKET_CLOSED
        ticker.tradingPaused || failure == ExchangeFailureKind.MARKET_PAUSED -> PriceFreshness.OLD
        ticker.key.exchange == ExchangeId.INDICES -> {
            val rawSkew = (confirmedAtEpochMs ?: ticker.timestamp) - ticker.timestamp
            // Minor backward NTP/clock skew must not mark a fresh daily index snapshot as OLD.
            val oldAtReceipt = if (rawSkew in -CLOCK_SKEW_TOLERANCE_MS..0L) 0L else rawSkew
            if (oldAtReceipt !in 0 until MarketIndex.DAY_MS ||
                now - confirmedAtElapsedMs >= MarketIndex.DAY_MS - oldAtReceipt
            ) PriceFreshness.OLD
            else PriceFreshness.CURRENT
        }
        now - confirmedAtElapsedMs >= STALE_AFTER_MS - tradeAgeAtReceipt() -> PriceFreshness.OLD
        else -> PriceFreshness.CURRENT
    })

    // Hyperliquid and TradFi venues can report the last execution timestamp from before a closure;
    // re-fetching yesterday's trade does not make it an active execution.
    private fun tradeAgeAtReceipt(): Long {
        if (ticker == null || ticker.timestamp <= 0L) return 0L
        if (ticker.key.exchange != ExchangeId.HYPERLIQUID && tradingSchedule != MarketHours.TRADFI_SESSION) return 0L
        val receivedAt = confirmedAtEpochMs ?: return 0L
        return (receivedAt - ticker.timestamp).coerceIn(0L, STALE_AFTER_MS)
    }

    companion object {
        const val STALE_AFTER_MS = 10 * 60_000L
        const val CLOCK_SKEW_TOLERANCE_MS = 15 * 60_000L
    }
}

data class RefreshResult(
    val successful: Set<MarketKey> = emptySet(),
    val missing: Set<MarketKey> = emptySet(),
    val failures: Map<MarketKey, Throwable> = emptyMap(),
) {
    val complete: Boolean get() = failures.isEmpty() && missing.isEmpty()
}
