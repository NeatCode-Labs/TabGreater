package com.neatcode.tabgreater.ui.search

import com.neatcode.tabgreater.core.exchange.reference.Reference
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.TradFiGroup
import java.util.Locale

internal data class TradFiEntry(
    val group: TradFiGroup,
    val name: String,
    val aliases: String = "",
    val reference: Reference? = null,
)

/**
 * Unified TradFi discovery combining explicit official-archive mappings (ECB FX, Fed H.10/H.15,
 * U.S. Treasury yields, U.S. EIA weekly petroleum) with dynamic discovery of every active market
 * classified with `market.tradFiGroup != null` across Gate.io Futures, Binance TradFi and
 * Hyperliquid HIP-3.
 *
 * A label never creates a market: the active source catalogue always has the final say.
 */
internal object TradFi {
    private val instruments = buildMap {
        fun contract(group: TradFiGroup, key: String, name: String, aliases: String = "", reference: Reference? = null) {
            put(MarketKey(key), TradFiEntry(group, name, aliases, reference))
        }
        fun forex(key: String, pair: String) {
            val (base, quote) = pair.split('/')
            contract(TradFiGroup.FOREX, key, pair, reference = Reference.Fx(base, quote))
        }
        fun index(key: String, name: String, aliases: String, reference: Reference? = null) =
            contract(TradFiGroup.INDICES, key, name, aliases, reference)
        index("hyperliquid:HIP3_XYZ_SP500/USD", "S&P 500", "SPX SPX500 US500 SP500")
        index("hyperliquid:HIP3_XYZ_XYZ100/USD", "XYZ100", "Nasdaq 100 NDX NAS100")
        index("hyperliquid:HIP3_XYZ_JP225/USD", "Japan 225", "Nikkei")
        index("hyperliquid:HIP3_XYZ_KR200/USD", "Korea 200", "KOSPI 200 KS200")
        index("hyperliquid:HIP3_XYZ_NIFTY/USD", "Nifty 50", "India")

        mapOf("EUR" to "EUR/USD", "JPY" to "USD/JPY", "GBP" to "GBP/USD").forEach { (base, pair) ->
            forex("hyperliquid:HIP3_XYZ_$base/USD", pair)
        }
        forex("binance:PERP_USDBRL/USDT", "USD/BRL")
        forex("gate:PERP_EURUSD/USDT", "EUR/USD")
        forex("gate:PERP_GBPUSD/USDT", "GBP/USD")
        forex("gate:PERP_USDBRL/USDT", "USD/BRL")

        fun commodity(
            name: String,
            xyz: String,
            binance: String? = null,
            gate: String? = null,
            aliases: String = "",
        ) {
            val terms = "$xyz ${binance.orEmpty()} ${gate.orEmpty()} $aliases"
            val reference = when (xyz) {
                "CL" -> Reference.Weekly(Reference.Energy.WTI)
                "BRENTOIL" -> Reference.Weekly(Reference.Energy.BRENT)
                "HO" -> Reference.Weekly(Reference.Energy.HEATING)
                else -> null
            }
            contract(TradFiGroup.COMMODITIES, "hyperliquid:HIP3_XYZ_$xyz/USD", name, terms, reference)
            if (binance != null) contract(TradFiGroup.COMMODITIES, "binance:PERP_$binance/USDT", name, terms, reference)
            if (gate != null) contract(TradFiGroup.COMMODITIES, "gate:PERP_$gate/USDT", name, terms, reference)
        }
        commodity("Gold", "GOLD", "XAU", "XAU", "XAUUSD")
        commodity("Silver", "SILVER", "XAG", "XAG", "XAGUSD")
        commodity("WTI crude oil", "CL", "CL", "CL", "USOIL")
        commodity("Brent crude oil", "BRENTOIL", "BZ", "BZ", "UKOIL")
        commodity("Natural gas", "NATGAS", "NATGAS", "NG")
        commodity("Copper", "COPPER", "COPPER", "XCU")
        commodity("Platinum", "PLATINUM", "XPT", "XPT")
        commodity("Palladium", "PALLADIUM", "XPD", "XPD")
        commodity("Heating oil", "HO")

        for (years in listOf(2, 10, 30)) {
            contract(TradFiGroup.BONDS, "hyperliquid:HIP3_PARA_${years}Y/USD",
                "US ${years}-year Treasury yield", "US${years}Y ${years}Y bonds", Reference.Yield(years))
        }
    }

    /** Helpful search aliases for dynamically discovered TradFi stocks, ETFs, indices, FX, commodities and bonds. */
    private val symbolAliases: Map<String, String> = mapOf(
        "AAPL" to "Apple",
        "TSLA" to "Tesla",
        "NVDA" to "Nvidia",
        "MSFT" to "Microsoft",
        "AMZN" to "Amazon",
        "GOOGL" to "Google Alphabet",
        "META" to "Meta Platforms",
        "NFLX" to "Netflix",
        "AMD" to "Advanced Micro Devices",
        "INTC" to "Intel",
        "COIN" to "Coinbase",
        "MSTR" to "MicroStrategy Strategy",
        "PLTR" to "Palantir",
        "ANTH" to "Anthropic",
        "OPENAI" to "OpenAI",
        "SPY" to "S&P 500 ETF SPDR",
        "QQQ" to "Nasdaq 100 ETF Invesco",
        "IWM" to "Russell 2000 ETF",
        "DIA" to "Dow Jones ETF",
        "GLD" to "Gold ETF",
        "SLV" to "Silver ETF",
        "TLT" to "20+ Year Treasury Bond ETF",
        "SP500" to "S&P 500 SPX SPX500 US500",
        "SPX500" to "S&P 500 SPX SP500 US500",
        "NAS100" to "Nasdaq 100 NDX XYZ100",
        "XYZ100" to "Nasdaq 100 NDX NAS100",
        "US30" to "Dow Jones DJI",
        "US2000" to "Russell 2000 RUT",
        "JP225" to "Japan 225 Nikkei",
        "KR200" to "Korea 200 KOSPI 200 KS200",
        "NIFTY" to "Nifty 50 India",
        "XAU" to "Gold XAUUSD",
        "GOLD" to "Gold XAU XAUUSD",
        "XAG" to "Silver XAGUSD",
        "SILVER" to "Silver XAG XAGUSD",
        "CL" to "WTI crude oil USOIL",
        "BRENTOIL" to "Brent crude oil UKOIL BZ",
        "BZ" to "Brent crude oil UKOIL BRENTOIL",
        "HO" to "Heating oil",
        "NATGAS" to "Natural gas",
        "EUR" to "EUR/USD Euro",
        "EURUSD" to "EUR/USD Euro",
        "GBP" to "GBP/USD Pound",
        "GBPUSD" to "GBP/USD Pound",
        "JPY" to "USD/JPY Yen",
        "USDJPY" to "USD/JPY Yen",
        "USDBRL" to "USD/BRL Real",
        "2Y" to "US 2-year Treasury yield US2Y bonds",
        "10Y" to "US 10-year Treasury yield US10Y bonds",
        "30Y" to "US 30-year Treasury yield US30Y bonds",
        "US10Y" to "US 10-year Treasury yield 10Y bonds",
    )

    fun entry(key: MarketKey): TradFiEntry? = instruments[key]

    fun keys(group: TradFiGroup, source: ExchangeId?): List<MarketKey> = instruments.filter { (key, entry) ->
        (source == null || key.exchange == source) && (group == TradFiGroup.ALL || entry.group == group)
    }.keys.toList()

    fun filter(
        keys: List<MarketKey>, available: Map<MarketKey, Market>, query: String, kind: InstrumentKind?,
    ): List<Market> {
        val text = query.trim().uppercase(Locale.ROOT)
        val perp = text.endsWith(".P") || text.endsWith(" PERP") || text.endsWith(" PERPETUAL")
        val needle = text.removeSuffix(".P").removeSuffix(" PERP").removeSuffix(" PERPETUAL").compact()
        return keys.mapNotNull { key ->
            val market = available[key] ?: return@mapNotNull null
            val entry = instruments[key] ?: return@mapNotNull null
            if (!matchesMarket(market, entry, needle, kind, perp)) return@mapNotNull null
            market
        }
    }

    /**
     * Combines explicit archive-backed TradFi entries with dynamically classified markets
     * (`market.tradFiGroup != null`), deduplicated by [MarketKey] and filtered by [group], [source],
     * [kind] and [query] (including aliases).
     */
    fun discover(
        group: TradFiGroup,
        source: ExchangeId?,
        kind: InstrumentKind?,
        query: String,
        explicitAvailable: Map<MarketKey, Market>,
        dynamicMarkets: Collection<Market>,
    ): List<Market> {
        val text = query.trim().uppercase(Locale.ROOT)
        val perp = text.endsWith(".P") || text.endsWith(" PERP") || text.endsWith(" PERPETUAL")
        val needle = text.removeSuffix(".P").removeSuffix(" PERP").removeSuffix(" PERPETUAL").compact()

        val ordered = LinkedHashMap<MarketKey, Market>()
        for (key in keys(group, source)) {
            val market = explicitAvailable[key] ?: continue
            val entry = instruments[key] ?: continue
            if (matchesMarket(market, entry, needle, kind, perp)) {
                ordered[key] = market
            }
        }
        for (market in dynamicMarkets) {
            if (market.key in ordered) continue
            val marketGroup = market.tradFiGroup ?: continue
            if (source != null && market.exchange != source) continue
            if (group != TradFiGroup.ALL && marketGroup != group) continue
            val entry = instruments[market.key]
            if (matchesMarket(market, entry, needle, kind, perp)) {
                ordered[market.key] = market
            }
        }
        return ordered.values.toList()
    }

    private fun matchesMarket(
        market: Market,
        entry: TradFiEntry?,
        needle: String,
        kind: InstrumentKind?,
        perp: Boolean,
    ): Boolean {
        if (!market.active || (kind != null && market.instrumentKind != kind) ||
            (perp && market.instrumentKind != InstrumentKind.PERPETUAL)
        ) return false
        if (needle.isEmpty()) return true
        val alias = aliasFor(market)
        return listOfNotNull(
            market.displayName,
            market.underlying,
            market.key.fallbackLabel,
            market.unit,
            entry?.name,
            entry?.aliases,
            alias,
            market.description,
            market.exchange.displayName,
            market.tradFiGroup?.label,
        ).any { value -> needle in value.uppercase(Locale.ROOT).compact() }
    }

    private fun aliasFor(market: Market): String? {
        val normalizedBase = market.base
            .removePrefix("PERP_")
            .removePrefix("HIP3_XYZ_")
            .removePrefix("HIP3_PARA_")
            .removePrefix("HIP3_IO_")
            .removePrefix("HIP3_MKTS_")
        return symbolAliases[normalizedBase]
            ?: market.underlying?.uppercase(Locale.ROOT)?.let(symbolAliases::get)
    }

    private fun String.compact() = filter(Char::isLetterOrDigit)
}
