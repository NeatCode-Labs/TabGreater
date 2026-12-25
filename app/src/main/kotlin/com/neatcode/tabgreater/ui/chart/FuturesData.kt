package com.neatcode.tabgreater.ui.chart

import com.neatcode.tabgreater.core.exchange.DerivativesData
import com.neatcode.tabgreater.core.exchange.binance.BinanceFuturesData
import com.neatcode.tabgreater.core.exchange.retryDelayMs
import com.neatcode.tabgreater.core.model.DerivativesMetrics
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen

internal val Market.isBinancePerpetual: Boolean
    get() = active && exchange == ExchangeId.BINANCE && instrumentKind == InstrumentKind.PERPETUAL

internal val Market.supportsDerivatives: Boolean
    get() = active && instrumentKind == InstrumentKind.PERPETUAL &&
        (exchange == ExchangeId.BINANCE || exchange == ExchangeId.GATE)

/** Collected only for the visible perpetual. A diagnostic failure cannot take down trade candles. */
internal fun observeFuturesMetrics(source: DerivativesData?, market: Market): Flow<DerivativesMetrics> = flow {
    if (source != null && market.supportsDerivatives) emitAll(source.watchMetrics(market))
}.retryWhen { failure, _ ->
    if (failure !is Exception || failure is CancellationException) return@retryWhen false
    delay(maxOf(30_000L, failure.retryDelayMs()))
    true
}

/** Load older OI only as candles are requested, stopping at the venue's rolling 30-day limit. */
internal fun observeInterestHistory(
    source: DerivativesData?,
    market: Market,
    timeframe: Timeframe,
    oldest: Flow<Long?>,
    before: Long? = null,
    clock: () -> Long = System::currentTimeMillis,
): Flow<List<BinanceOpenInterest>> = flow {
    if (source == null || !market.supportsDerivatives) return@flow
    val day = Timeframe.D1.millis
    if (before != null && before <= clock() - 29 * day) {
        // Older files hold a day each. Do not fetch a file for every day on the chart.
        val past = try {
            (source as? BinanceFuturesData)?.fetchInterestDay(market, timeframe, before).orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        emit(past)
        return@flow
    }

    var samples = emptyList<BinanceOpenInterest>()
    var refreshAfter = 0L
    var retryAfter = 0L
    val period = timeframe.millis.coerceIn(Timeframe.M5.millis, day)
    val tick = flow {
        emit(clock())
        while (before == null) {
            delay(60_000L)
            emit(clock())
        }
    }
    combine(oldest, tick) { start, now -> start to now }.collect { (start, now) ->
        if (start == null || now < retryAfter) return@collect
        val earliest = now - 30 * day
        val wanted = maxOf(start - maxOf(0L, period - timeframe.millis), earliest + period)
        try {
            if (refreshAfter <= now) {
                val newest = source.fetchOpenInterestHistory(market, timeframe, before, 500)
                if (newest.isNotEmpty()) {
                    samples = samples.takeWhile { it.timestamp < newest.first().timestamp } + newest
                    samples = samples.dropWhile { it.timestamp < earliest }
                    refreshAfter = if (before == null) now + 300_000L else Long.MAX_VALUE
                }
                emit(samples)
            }
            // Even the longest 5-minute history fits in 18 extra requests. A non-advancing
            // cursor or a short page is terminal for this fetch, never spin on an empty page.
            var requests = 0
            while (samples.isNotEmpty() && samples.first().timestamp > wanted && requests++ < 18) {
                val cursor = samples.first().timestamp
                val older = source.fetchOpenInterestHistory(market, timeframe, cursor, 500)
                    .filter { it.timestamp in earliest until cursor }
                if (older.isEmpty()) break
                samples = older + samples
                emit(samples)
                if (older.size < 500) break
            }
        } catch (e: CancellationException) {
            throw e
        } catch (failure: Exception) {
            retryAfter = now + maxOf(60_000L, failure.retryDelayMs())
            emit(samples)
        }
    }
}.distinctUntilChanged()

internal fun interestSeries(
    history: List<BinanceOpenInterest>?,
    latest: BinanceOpenInterest?,
): List<BinanceOpenInterest> {
    if (history.isNullOrEmpty() || latest == null) return history.orEmpty()
    val end = history.last().timestamp
    return when {
        latest.timestamp > end -> history + latest
        latest.timestamp == end -> history.dropLast(1) + latest
        else -> history
    }
}

internal fun DerivativesMetrics.freshAt(now: Long): DerivativesMetrics {
    val priceFresh = priceTimestamp != null && now - (priceTimestamp ?: 0L) in -60_000L..30_000L
    val current = openInterest?.takeIf { now - it.timestamp in -60_000L..90_000L }
    return if (priceFresh) copy(openInterest = current) else DerivativesMetrics(openInterest = current)
}

internal fun fundingTime(next: Long?, now: Long): String {
    if (next == null || next <= now) return PriceFormat.NO_VALUE
    val seconds = (next - now + 999L) / 1000L
    return listOf(seconds / 3600, seconds / 60 % 60, seconds % 60).joinToString(":") { it.toString().padStart(2, '0') }
}

internal fun fundingPercent(rate: Double?): String {
    if (rate == null || !rate.isFinite()) return PriceFormat.NO_VALUE
    return PriceFormat.formatSignedAbs(rate * 100, 6).trimEnd('0').trimEnd('.') + "%"
}

/** More precision than a tile's volume so small moves in large OI values remain visible. */
internal fun compactInterest(value: Double): String = when {
    value >= 1e12 -> PriceFormat.formatPriceCompact(value / 1e12, 3) + "T"
    value >= 1e9 -> PriceFormat.formatPriceCompact(value / 1e9, 3) + "B"
    value >= 1e6 -> PriceFormat.formatPriceCompact(value / 1e6, 3) + "M"
    value >= 1e4 -> PriceFormat.formatPriceCompact(value / 1e3, 3) + "K"
    else -> PriceFormat.formatPriceCompact(value, 3)
}
