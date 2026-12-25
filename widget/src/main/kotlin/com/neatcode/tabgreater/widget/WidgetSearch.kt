package com.neatcode.tabgreater.widget

import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.TradFiGroup
import java.util.Locale

/** Independent instrument-kind, market-data source and TradFi filters. */
internal data class WidgetSearchFilters(
    val instrumentKind: InstrumentKind? = null,
    val source: ExchangeId? = null,
    val tradFi: TradFiGroup? = null,
) {
    val isFiltered: Boolean get() = instrumentKind != null || source != null || tradFi != null
}

/** One page of a specific query and filter selection. [nextOffset] counts fetched rows. */
internal data class ScopedResults(
    val query: String = "",
    val filters: WidgetSearchFilters = WidgetSearchFilters(),
    val markets: List<Market> = emptyList(),
    val nextOffset: Int = 0,
)

/** Rows refreshed without discarding the current scroll position. */
internal data class RefreshedResults(
    val results: ScopedResults,
    val hasMore: Boolean,
)

/** Query normalization and paging rules shared by the widget picker. */
internal object WidgetSearch {
    private val tradFiAliases: Map<String, String> = mapOf(
        "AAPL" to "Apple",
        "TSLA" to "Tesla",
        "NVDA" to "Nvidia",
        "MSFT" to "Microsoft",
        "AMZN" to "Amazon",
        "GOOGL" to "Google Alphabet",
        "META" to "Meta Platforms",
        "ANTH" to "Anthropic",
        "OPENAI" to "OpenAI",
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
        "GBP" to "GBP/USD Pound",
        "JPY" to "USD/JPY Yen",
        "USDBRL" to "USD/BRL Real",
        "2Y" to "US 2-year Treasury yield US2Y bonds",
        "10Y" to "US 10-year Treasury yield US10Y bonds",
        "30Y" to "US 30-year Treasury yield US30Y bonds",
    )

    suspend fun page(
        text: String,
        filters: WidgetSearchFilters,
        limit: Int,
        offset: Int,
        searchPage: suspend (
            query: String,
            limit: Int,
            offset: Int,
            instrumentKind: InstrumentKind?,
            source: ExchangeId?,
        ) -> List<Market>,
    ): ScopedResults {
        val query = text.trim()
        val group = filters.tradFi
        if (group != null) {
            val all = collectTradFiMarkets(query, group, filters.instrumentKind, filters.source, searchPage)
            val slice = all.drop(offset).take(limit)
            return ScopedResults(
                query = query,
                filters = filters,
                markets = slice,
                nextOffset = offset + slice.size,
            )
        }
        val markets = searchPage(query, limit, offset, filters.instrumentKind, filters.source)
        return ScopedResults(
            query = query,
            filters = filters,
            markets = markets,
            nextOffset = offset + markets.size,
        )
    }

    /**
     * Re-reads the currently visible prefix with one extra row as a continuation probe. The
     * caller can replace rows by stable market keys while retaining the list's scroll state.
     */
    suspend fun refreshVisible(
        text: String,
        filters: WidgetSearchFilters,
        visibleCount: Int,
        firstPageSize: Int,
        searchPage: suspend (
            query: String,
            limit: Int,
            offset: Int,
            instrumentKind: InstrumentKind?,
            source: ExchangeId?,
        ) -> List<Market>,
    ): RefreshedResults {
        val desiredCount = maxOf(visibleCount, firstPageSize)
        val page = page(text, filters, limit = desiredCount + 1, offset = 0, searchPage = searchPage)
        val visible = page.markets.take(desiredCount)
        return RefreshedResults(
            results = page.copy(markets = visible, nextOffset = visible.size),
            hasMore = page.markets.size > visible.size,
        )
    }

    internal suspend fun collectTradFiMarkets(
        query: String,
        group: TradFiGroup,
        kind: InstrumentKind?,
        source: ExchangeId?,
        searchPage: suspend (String, Int, Int, InstrumentKind?, ExchangeId?) -> List<Market>,
    ): List<Market> {
        val collected = LinkedHashMap<String, Market>()
        var scanOffset = 0
        repeat(MAX_TRADFI_SCAN_PAGES) {
            val chunk = searchPage("", TRADFI_SCAN_PAGE_SIZE, scanOffset, kind, source)
            for (market in chunk) {
                val marketGroup = market.tradFiGroup ?: continue
                if (!market.active) continue
                if (group != TradFiGroup.ALL && marketGroup != group) continue
                collected[market.key.value] = market
            }
            if (chunk.size < TRADFI_SCAN_PAGE_SIZE) return@repeat
            scanOffset += chunk.size
        }
        return filterTradFi(collected.values, query, kind)
    }

    internal fun filterTradFi(markets: Collection<Market>, query: String, kind: InstrumentKind?): List<Market> {
        val text = query.trim().uppercase(Locale.ROOT)
        val perp = text.endsWith(".P") || text.endsWith(" PERP") || text.endsWith(" PERPETUAL")
        val needle = text.removeSuffix(".P").removeSuffix(" PERP").removeSuffix(" PERPETUAL").compact()
        return markets.filter { market ->
            if (!market.active) return@filter false
            if (kind != null && market.instrumentKind != kind) return@filter false
            if (perp && market.instrumentKind != InstrumentKind.PERPETUAL) return@filter false
            if (needle.isEmpty()) return@filter true
            val normalizedBase = market.base
                .removePrefix("PERP_")
                .removePrefix("HIP3_XYZ_")
                .removePrefix("HIP3_PARA_")
                .removePrefix("HIP3_IO_")
                .removePrefix("HIP3_MKTS_")
            val alias = tradFiAliases[normalizedBase] ?: market.underlying?.uppercase(Locale.ROOT)?.let(tradFiAliases::get)
            listOfNotNull(
                market.displayName,
                market.underlying,
                market.key.fallbackLabel,
                market.unit,
                alias,
                market.description,
                market.exchange.displayName,
                market.tradFiGroup?.label,
            ).any { value -> needle in value.uppercase(Locale.ROOT).compact() }
        }
    }

    private fun String.compact(): String = filter(Char::isLetterOrDigit)

    private const val TRADFI_SCAN_PAGE_SIZE = 1_000
    private const val MAX_TRADFI_SCAN_PAGES = 20
}
