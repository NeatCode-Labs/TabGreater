package com.neatcode.tabgreater.core.exchange.gate

import com.neatcode.tabgreater.core.model.AssetClass
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.DerivativesMetrics
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.TradFiGroup
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.util.Locale

internal val Market.isGateFuture: Boolean
    get() = instrumentKind == InstrumentKind.PERPETUAL || key.base.startsWith("PERP_")

internal fun gateFuturesContractParam(nativeSymbol: String, source: PriceBasis): String = when (source) {
    PriceBasis.LAST -> nativeSymbol
    PriceBasis.MARK -> "mark_$nativeSymbol"
    PriceBasis.INDEX -> "index_$nativeSymbol"
}

@Serializable
internal data class GateFuturesContractDto(
    val name: String = "",
    @SerialName("in_delisting") val inDelisting: Boolean = false,
    @SerialName("order_price_round") val orderPriceRound: String? = null,
    @SerialName("quanto_multiplier") val quantoMultiplier: String? = null,
    @SerialName("contract_type") val contractType: String? = null,
    @SerialName("is_pre_market") val isPreMarket: Boolean = false,
    val type: String? = null,
)

@Serializable
internal data class GateFuturesTickerDto(
    val contract: String = "",
    val last: String = "",
    @SerialName("change_percentage") val changePercentage: String? = null,
    @SerialName("high_24h") val high24h: String? = null,
    @SerialName("low_24h") val low24h: String? = null,
    @SerialName("volume_24h") val volume24h: String? = null,
    @SerialName("volume_24h_base") val volume24hBase: String? = null,
    @SerialName("volume_24h_settle") val volume24hSettle: String? = null,
    @SerialName("volume_24h_quote") val volume24hQuote: String? = null,
    @SerialName("mark_price") val markPrice: String? = null,
    @SerialName("index_price") val indexPrice: String? = null,
    @SerialName("highest_bid") val highestBid: String? = null,
    @SerialName("lowest_ask") val lowestAsk: String? = null,
    @SerialName("funding_rate") val fundingRate: String? = null,
    @SerialName("funding_rate_indicative") val fundingRateIndicative: String? = null,
    @SerialName("total_size") val totalSize: String? = null,
)

@Serializable
internal data class GateFuturesCandleDto(
    val t: Long = 0L,
    val v: Double = 0.0,
    val c: String = "",
    val h: String = "",
    val l: String = "",
    val o: String = "",
    val sum: String? = null,
)

private val GATE_SYMBOL_PART = Regex("[A-Za-z0-9]+")
private val GATE_LEVERAGED_SUFFIX = Regex(".*([235][LS])$")
private val GATE_CRYPTO_NAMESAKES = setOf("DIA_USDT", "SPX_USDT", "USDC_USDT")

internal fun GateFuturesContractDto.toMarketOrNull(): Pair<Market, Double>? {
    if (inDelisting) return null
    val parts = name.split('_')
    if (parts.size != 2) return null
    val base = parts[0]
    val quote = parts[1]
    if (quote != "USDT" || !GATE_SYMBOL_PART.matches(base)) return null

    val tick = orderPriceRound?.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }
    val precision = tick?.stripTrailingZeros()?.scale()?.coerceAtLeast(0) ?: 2
    val quanto = quantoMultiplier?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0

    val excludedFromTradFi = name in GATE_CRYPTO_NAMESAKES || GATE_LEVERAGED_SUFFIX.matches(base)
    val rawType = contractType?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val group = if (excludedFromTradFi) null else when (rawType) {
        "stocks", "stock", "equity", "equities" -> TradFiGroup.STOCKS
        "etf", "etfs" -> TradFiGroup.ETFS
        "indices", "index" -> TradFiGroup.INDICES
        "forex", "fx" -> TradFiGroup.FOREX
        "metals", "metal", "commodities", "commodity" -> TradFiGroup.COMMODITIES
        "bonds", "bond", "rates" -> TradFiGroup.BONDS
        else -> null
    }
    val assetClass = when (group) {
        TradFiGroup.STOCKS, TradFiGroup.ETFS -> AssetClass.STOCK
        else -> AssetClass.CRYPTO
    }
    val schedule = if (group != null) MarketHours.TRADFI_SESSION else MarketHours.ALWAYS_24_7
    val description = listOfNotNull(
        group?.label,
        if (isPreMarket) "Pre-market" else null,
        "USDT Perpetual",
    ).joinToString(" · ")

    val market = Market(
        key = MarketKey.of(ExchangeId.GATE, "PERP_$base", quote),
        nativeSymbol = name,
        pricePrecision = precision,
        tickSize = tick?.toDouble(),
        active = true,
        assetClass = assetClass,
        underlying = base,
        instrumentKind = InstrumentKind.PERPETUAL,
        displayName = "$base/$quote.P",
        description = description,
        tradingSchedule = schedule,
        tradFiGroup = group,
    )
    return market to quanto
}

internal fun GateFuturesTickerDto.toTicker(key: MarketKey, timestamp: Long, quantoMultiplier: Double): Ticker? {
    val lastVal = last.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val changePct = changePercentage?.toDoubleOrNull()?.takeIf(Double::isFinite)
    val open = gateOpenFromChange(lastVal, changePct)
    val baseVol = volume24hBase?.toDoubleOrNull()?.takeIf(Double::isFinite)
        ?: volume24h?.toDoubleOrNull()?.takeIf(Double::isFinite)?.let { it * quantoMultiplier }
    val quoteVol = (volume24hSettle ?: volume24hQuote)?.toDoubleOrNull()?.takeIf(Double::isFinite)
    val mark = markPrice?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    val index = indexPrice?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    return Ticker(
        key = key,
        last = lastVal,
        open24h = open,
        high24h = high24h?.toDoubleOrNull()?.takeIf(Double::isFinite),
        low24h = low24h?.toDoubleOrNull()?.takeIf(Double::isFinite),
        volumeBase24h = baseVol,
        volumeQuote24h = quoteVol,
        changePct24h = open?.let { changePct },
        bid = highestBid?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 },
        ask = lowestAsk?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 },
        timestamp = timestamp,
        indexPrice = index,
        markPrice = mark,
    )
}

internal fun GateFuturesTickerDto.toMetrics(timestamp: Long, quantoMultiplier: Double): DerivativesMetrics? {
    val mark = markPrice?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    val index = indexPrice?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    val funding = (fundingRate ?: fundingRateIndicative)?.toDoubleOrNull()?.takeIf(Double::isFinite)
    val oi = totalSize?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let { contracts ->
        val qty = contracts * quantoMultiplier
        BinanceOpenInterest(timestamp, qty, mark?.let { qty * it })
    }
    if (mark == null && index == null && oi == null) return null
    return DerivativesMetrics(
        markPrice = mark,
        indexPrice = index,
        fundingRate = funding,
        priceTimestamp = timestamp,
        openInterest = oi,
    )
}

internal fun GateFuturesCandleDto.toCandle(
    source: PriceBasis,
    quantoMultiplier: Double,
    intervalMs: Long,
    now: Long,
): Candle? {
    if (t <= 0L) return null
    val open = o.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val high = h.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val low = l.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val close = c.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val vol = if (source == PriceBasis.LAST) (v * quantoMultiplier).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0 else 0.0
    val openMs = t * 1000L
    return Candle(
        openTime = openMs,
        open = open,
        high = high,
        low = low,
        close = close,
        volume = vol,
        closed = openMs + intervalMs <= now,
    )
}

/**
 * Live `futures.candlesticks` WS element: unlike Spot WS, `v` is contracts and `a` is quote volume!
 * Normalize base volume as `v * quantoMultiplier` (or `0.0` for `mark_`/`index_`).
 */
internal fun gateFuturesWsCandle(
    obj: JsonObject,
    source: PriceBasis,
    quantoMultiplier: Double,
): Candle? {
    val seconds = (obj["t"] as? JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it > 0L } ?: return null
    val open = (obj["o"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val high = (obj["h"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val low = (obj["l"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val close = (obj["c"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val contracts = (obj["v"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
    val vol = if (source == PriceBasis.LAST) contracts * quantoMultiplier else 0.0
    val closed = (obj["w"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
    return Candle(
        openTime = seconds * 1000L,
        open = open,
        high = high,
        low = low,
        close = close,
        volume = vol,
        closed = closed,
    )
}

internal fun gateOpenFromChange(last: Double, changePct: Double?): Double? {
    if (changePct == null || last == 0.0) return null
    val factor = 1.0 + changePct / 100.0
    return if (factor <= 0.0) null else last / factor
}
