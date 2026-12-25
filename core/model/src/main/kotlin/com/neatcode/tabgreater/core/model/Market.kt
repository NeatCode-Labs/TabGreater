package com.neatcode.tabgreater.core.model

import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.jvm.JvmInline

/** Trading-hours regime for freshness and sparkline window anchoring. */
@Serializable
enum class MarketHours(val id: String) {
    ALWAYS_24_7("ALWAYS_24_7"),
    TRADFI_SESSION("TRADFI_SESSION");

    companion object {
        private val byId = entries.associateBy { it.id }
        fun fromId(id: String?): MarketHours = id?.let(byId::get) ?: ALWAYS_24_7
    }
}

/** Shared TradFi search facet for both `:app` and `:widget`, independent of venue or spot/perp type. */
@Serializable
enum class TradFiGroup(val id: String, val label: String) {
    ALL("all", "All TradFi"),
    STOCKS("stocks", "Stocks"),
    ETFS("etfs", "ETFs"),
    INDICES("indices", "Indices"),
    FOREX("forex", "Forex"),
    COMMODITIES("commodities", "Commodities"),
    BONDS("bonds", "Bonds");

    companion object {
        private val byId = entries.associateBy { it.id }
        fun fromId(id: String?): TradFiGroup? = id?.let(byId::get)
    }
}

/**
 * Canonical market key: `"exchange:BASE/QUOTE"`, e.g. `"binance:BTC/EUR"`.
 *
 * This is the only identity used across the app (database, watchlists, widgets, navigation).
 * Native exchange symbols (`BTC-USDT`, `BTCEUR`) never leak out of the exchange adapters.
 */
@Serializable
@JvmInline
value class MarketKey(val value: String) {
    init {
        require(isValid(value)) { "Invalid market key: $value" }
    }

    val exchange: ExchangeId get() = ExchangeId.fromId(value.substringBefore(':'))
    val base: String get() = value.substringAfter(':').substringBefore('/')
    val quote: String get() = value.substringAfter('/')

    /** `BTC/EUR` — the display pair without the exchange prefix. */
    val pair: String get() = value.substringAfter(':')

    /** A human label while the full catalogue record is loading. Keep [pair] for protocol identity. */
    val fallbackLabel: String get() = when {
        (exchange == ExchangeId.BINANCE || exchange == ExchangeId.GATE) && base.startsWith("PERP_") -> "${base.removePrefix("PERP_")}/$quote.P"
        exchange == ExchangeId.INDICES -> base
        else -> pair
    }

    override fun toString(): String = value

    companion object {
        fun of(exchange: ExchangeId, base: String, quote: String): MarketKey =
            MarketKey("${exchange.id}:${base.uppercase(Locale.ROOT)}/${quote.uppercase(Locale.ROOT)}")

        fun parseOrNull(value: String): MarketKey? = if (isValid(value)) MarketKey(value) else null

        private fun isValid(v: String): Boolean {
            val colon = v.indexOf(':')
            val slash = v.indexOf('/')
            if (colon <= 0 || slash <= colon + 1 || slash == v.lastIndex) return false
            if (v.indexOf('/', slash + 1) >= 0) return false
            if (ExchangeId.fromIdOrNull(v.substring(0, colon)) == null) return false
            val base = v.substring(colon + 1, slash)
            val quote = v.substring(slash + 1)
            return isValidPart(base) && isValidPart(quote)
        }

        private fun isValidPart(part: String): Boolean =
            part.isNotEmpty() && part.none { ch ->
                ch == ':' || ch == '/' || ch.isWhitespace() || ch.isISOControl() || ch.isLowerCase()
            }
    }
}

/**
 * One market exposed by an exchange or protocol.
 *
 * @property nativeSymbol the symbol string the exchange itself uses (REST + WS).
 * @property pricePrecision number of decimals to show for prices (derived from tick size).
 * @property tickSize price increment; `null` if the exchange does not expose it.
 * @property assetClass Asset classification (crypto vs. TradFi/stock/etc.) used for routing, search and display.
 * @property underlying ticker, index, or other underlying used for search and display when known.
 * @property displayName human-readable instrument or event-side label, when it adds context.
 * @property unit display unit for derivative price quotes, for example "USD per share".
 * @property eventId parent outcome question id, when applicable.
 * @property outcomeId protocol outcome id, when applicable.
 * @property outcomeSide outcome side name such as "Yes" or "No".
 * @property expiresAt scheduled expiry or settlement time in epoch milliseconds, when known.
 */
@Serializable
data class Market(
    val key: MarketKey,
    val nativeSymbol: String,
    val pricePrecision: Int,
    val tickSize: Double? = null,
    val active: Boolean = true,
    val assetClass: AssetClass = AssetClass.CRYPTO,
    val underlying: String? = null,
    val instrumentKind: InstrumentKind = InstrumentKind.SPOT,
    val displayName: String? = null,
    val description: String? = null,
    val unit: String? = null,
    val venue: String? = null,
    val eventId: String? = null,
    val outcomeId: String? = null,
    val outcomeSide: String? = null,
    val expiresAt: Long? = null,
    /** Stable family id for renewable contracts; market keys and history remain contract-specific. */
    val rolloverSeriesId: String? = null,
    val tradingSchedule: MarketHours = MarketHours.ALWAYS_24_7,
    val tradFiGroup: TradFiGroup? = null,
) {
    val exchange: ExchangeId get() = key.exchange
    val base: String get() = key.base
    val quote: String get() = key.quote
}
