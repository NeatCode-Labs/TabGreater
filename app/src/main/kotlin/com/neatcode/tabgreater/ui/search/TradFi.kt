package com.neatcode.tabgreater.ui.search

import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey

/** A search facet, independent of how each venue trades a market (spot or perpetual). */
enum class TradFiGroup(val label: String) {
    ALL("All TradFi"), INDICES("Indices"), FOREX("Forex"), COMMODITIES("Commodities"), BONDS("Bonds"),
}

internal data class TradFiEntry(val group: TradFiGroup, val name: String, val aliases: String = "")

/**
 * Explicit market identities prevent token lookalikes and closed contracts entering the filter.
 * A label never creates a market. The active source catalogue always has the final say.
 */
internal object TradFi {
    private val instruments = buildMap {
        fun contract(group: TradFiGroup, key: String, name: String, aliases: String = "") {
            put(MarketKey(key), TradFiEntry(group, name, aliases))
        }
        fun index(key: String, name: String, aliases: String = "") = contract(TradFiGroup.INDICES, key, name, aliases)
        index("bingx:PERP_DXY/USDT", "US Dollar Index", "DXY USDX")
        index("hyperliquid:HIP3_XYZ_SP500/USD", "S&P 500", "SPX US500 SP500")
        index("hyperliquid:HIP3_XYZ_XYZ100/USD", "XYZ100", "Nasdaq 100 NDX NAS100")
        index("bingx:PERP_DJI/USDT", "Dow Jones Industrial Average", "DJIA US30 Dow")
        index("bingx:PERP_SP500/USDT", "S&P 500", "SPX US500 SP500")
        index("bingx:PERP_NASDAQ100/USDT", "Nasdaq 100", "NDX NAS100")
        index("bingx:PERP_RUSSELL2000/USDT", "Russell 2000", "RUT US2000")
        index("hyperliquid:HIP3_XYZ_JP225/USD", "Japan 225", "Nikkei")
        index("hyperliquid:HIP3_XYZ_KR200/USD", "Korea 200", "KOSPI")
        index("hyperliquid:HIP3_XYZ_NIFTY/USD", "Nifty 50", "India")

        listOf("EUR/USD", "GBP/USD", "USD/JPY", "USD/CAD", "USD/CHF", "AUD/USD", "AUD/JPY",
            "EUR/GBP", "EUR/JPY", "EUR/CHF", "EUR/AUD", "EUR/CAD").forEach { pair ->
            contract(TradFiGroup.FOREX, "kraken:$pair", pair)
        }
        mapOf("EUR" to "EUR/USD", "JPY" to "USD/JPY", "GBP" to "GBP/USD").forEach { (base, pair) ->
            contract(TradFiGroup.FOREX, "hyperliquid:HIP3_XYZ_$base/USD", pair)
        }
        contract(TradFiGroup.FOREX, "binance:PERP_USDBRL/USDT", "USD/BRL")

        fun commodity(name: String, xyz: String, binance: String? = null, aliases: String = "") {
            val terms = "$xyz ${binance.orEmpty()} $aliases"
            contract(TradFiGroup.COMMODITIES, "hyperliquid:HIP3_XYZ_$xyz/USD", name, terms)
            if (binance != null) contract(TradFiGroup.COMMODITIES, "binance:PERP_$binance/USDT", name, terms)
        }
        commodity("Gold", "GOLD", "XAU", "XAUUSD")
        commodity("Silver", "SILVER", "XAG", "XAGUSD")
        commodity("WTI crude oil", "CL", "CL", "USOIL")
        commodity("Brent crude oil", "BRENTOIL", "BZ", "UKOIL")
        commodity("Natural gas", "NATGAS", "NATGAS")
        commodity("Copper", "COPPER", "COPPER")
        commodity("Platinum", "PLATINUM", "XPT")
        commodity("Palladium", "PALLADIUM", "XPD")
        commodity("Heating oil", "HO")

        for (years in listOf(2, 10, 30)) {
            contract(TradFiGroup.BONDS, "hyperliquid:HIP3_PARA_${years}Y/USD",
                "US ${years}-year Treasury yield", "US${years}Y ${years}Y bonds")
        }
    }

    fun entry(key: MarketKey): TradFiEntry? = instruments[key]

    fun keys(group: TradFiGroup, source: ExchangeId?): List<MarketKey> = instruments.filter { (key, entry) ->
        (source == null || key.exchange == source) && (group == TradFiGroup.ALL || entry.group == group)
    }.keys.toList()

    fun filter(
        keys: List<MarketKey>, available: Map<MarketKey, Market>, query: String, kind: InstrumentKind?,
    ): List<Market> {
        val text = query.trim().uppercase()
        val perp = text.endsWith(".P") || text.endsWith(" PERP") || text.endsWith(" PERPETUAL")
        val needle = text.removeSuffix(".P").removeSuffix(" PERP").removeSuffix(" PERPETUAL").compact()
        return keys.mapNotNull { key ->
            val market = available[key] ?: return@mapNotNull null
            val entry = instruments[key] ?: return@mapNotNull null
            if (!market.active || (kind != null && market.instrumentKind != kind) ||
                (perp && market.instrumentKind != InstrumentKind.PERPETUAL)
            ) return@mapNotNull null
            market.takeIf {
                needle.isEmpty() || listOfNotNull(
                    market.displayName, market.underlying, key.fallbackLabel, market.unit,
                    entry.name, entry.aliases, market.description, market.exchange.displayName,
                ).any { value -> needle in value.uppercase().compact() }
            }
        }
    }

    private fun String.compact() = filter(Char::isLetterOrDigit)
}
