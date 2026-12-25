package com.neatcode.tabgreater.core.exchange.hyperliquid

import com.neatcode.tabgreater.core.model.TradFiGroup
import java.util.Locale

internal val PAIR_OR_INDEX_QUOTE_HINTS = setOf("fx", "forex", "rates", "bonds", "index", "indices", "indexes")

private val HIP3_TRADFI_DEXES = setOf("xyz", "para", "io", "mkts")
private val HIP3_CRYPTO_EXCLUDED = setOf("para:BTCD", "para:OTHERS", "para:TOTAL2", "para:TOTAL3")
private val HIP3_BONDS = setOf("2Y", "10Y", "30Y")
private val HIP3_FOREX = setOf("EUR", "JPY", "GBP", "CHF", "AUD", "CAD", "EURUSD", "USDJPY", "GBPUSD")
private val HIP3_INDICES = setOf("SP500", "XYZ100", "JP225", "KR200", "NIFTY", "US30", "US2000", "NAS100", "DAX", "FTSE")
private val HIP3_COMMODITIES = setOf("GOLD", "SILVER", "COPPER", "PLATINUM", "PALLADIUM", "CL", "BRENTOIL", "NATGAS", "HO", "XAU", "XAG", "WTI", "BRENT")
private val HIP3_ETFS = setOf("SPY", "QQQ", "IWM", "DIA", "TLT", "GLD", "SLV", "EEM", "VOO", "VTI", "SOXX", "SMH", "XLF", "XLE")

/** Classifies HIP-3 TradFi builder-deployed perpetuals into [TradFiGroup], or `null` for crypto. */
internal fun classifyHyperliquidTradFi(dex: String, coin: String, quoteHint: String?): TradFiGroup? {
    val normDex = dex.trim().lowercase(Locale.ROOT)
    if (normDex.isBlank() || coin in HIP3_CRYPTO_EXCLUDED) return null
    val symbol = coin.substringAfter(':', coin).uppercase(Locale.ROOT)
    when (quoteHint?.lowercase(Locale.ROOT)) {
        "fx", "forex" -> return TradFiGroup.FOREX
        "rates", "bonds" -> return TradFiGroup.BONDS
        "index", "indices", "indexes" -> return TradFiGroup.INDICES
        "commodities", "commodity", "metals", "energy" -> return TradFiGroup.COMMODITIES
        "etf", "etfs" -> return TradFiGroup.ETFS
        "stocks", "stock", "equities", "equity" -> return TradFiGroup.STOCKS
    }
    if (normDex !in HIP3_TRADFI_DEXES) return null
    return when {
        symbol in HIP3_BONDS -> TradFiGroup.BONDS
        symbol in HIP3_FOREX -> TradFiGroup.FOREX
        symbol in HIP3_INDICES -> TradFiGroup.INDICES
        symbol in HIP3_COMMODITIES -> TradFiGroup.COMMODITIES
        symbol in HIP3_ETFS -> TradFiGroup.ETFS
        else -> TradFiGroup.STOCKS
    }
}

/** Native contract denominations that are easy to confuse with the collateral currency. */
internal fun hyperliquidUnit(coin: String, quoteHint: String?): String? = when (coin) {
    "io:ANTH", "io:OAI" -> "USD billions"
    "xyz:ANT", "para:ANTH", "xyz:OURA" -> "USD/share"
    "xyz:JPY" -> "USD/JPY"
    "xyz:EUR" -> "EUR/USD"
    "xyz:GBP" -> "GBP/USD"
    "para:BTCD" -> "%"
    "para:OTHERS", "para:TOTAL2" -> null
    else -> when (quoteHint) {
        "rates", "bonds" -> "%"
        "index", "indices", "indexes" -> "index points"
        else -> null
    }
}
