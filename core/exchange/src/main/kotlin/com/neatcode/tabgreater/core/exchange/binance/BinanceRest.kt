package com.neatcode.tabgreater.core.exchange.binance

import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.exchange.ExchangeRequests
import com.neatcode.tabgreater.core.exchange.ExchangeUnavailableException
import com.neatcode.tabgreater.core.exchange.TickerBatch
import com.neatcode.tabgreater.core.exchange.tickerBatches
import com.neatcode.tabgreater.core.model.AssetClass
import com.neatcode.tabgreater.core.model.BinanceFuturesMetrics
import com.neatcode.tabgreater.core.model.BinanceFuturesPrice
import com.neatcode.tabgreater.core.model.BinanceOpenInterest
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import com.neatcode.tabgreater.core.model.TradFiGroup
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class BinanceRest(
    private val client: OkHttpClient,
    private val base: String,
    private val futures: Boolean,
    private val logger: (String) -> Unit,
) {
    private val api = if (futures) "/fapi/v1" else "/api/v3"

    suspend fun listMarkets(): List<Market> = withContext(Dispatchers.IO) {
        // A cold watchlist waits for this catalogue. Request only rows the spot parser keeps
        // and omit the large permission lists. The USD-M endpoint has different parameters.
        val query = if (futures) emptyList() else listOf("symbolStatus" to "TRADING", "showPermissionSets" to "false")
        binanceJson.decodeFromString<ExchangeInfoDto>(get("$api/exchangeInfo", query)).symbols.mapNotNull { dto ->
            if (dto.status != "TRADING") return@mapNotNull null
            if (futures) {
                if (dto.contractType !in perpetualTypes || dto.quoteAsset !in futuresQuoteAssets ||
                    (dto.marginAsset != null && dto.marginAsset !in futuresQuoteAssets) ||
                    dto.baseAsset.isBlank() || '/' in dto.baseAsset
                ) return@mapNotNull null
            } else if (!dto.isSpotTradingAllowed || !spotSymbolPart.matches(dto.baseAsset) ||
                !spotSymbolPart.matches(dto.quoteAsset)
            ) return@mapNotNull null

            val baseAsset = if (futures) "PERP_${dto.baseAsset}" else dto.baseAsset
            val tick = dto.filters.firstOrNull { it.filterType == "PRICE_FILTER" }?.tickSize?.toBigDecimalOrNull()
            val isTradFi = futures && dto.contractType == "TRADIFI_PERPETUAL"
            val tradFiGroup = if (isTradFi) classifyBinanceTradFi(dto.underlyingType, dto.underlyingSubType) else null
            val assetClass = when (tradFiGroup) {
                TradFiGroup.STOCKS, TradFiGroup.ETFS -> AssetClass.STOCK
                else -> AssetClass.CRYPTO
            }
            Market(
                key = MarketKey.of(ExchangeId.BINANCE, baseAsset, dto.quoteAsset),
                nativeSymbol = dto.symbol,
                pricePrecision = tick?.stripTrailingZeros()?.scale()?.coerceAtLeast(0)
                    ?: dto.pricePrecision?.takeIf { futures } ?: dto.quotePrecision,
                tickSize = tick?.toDouble(),
                assetClass = assetClass,
                underlying = dto.baseAsset.takeIf { futures },
                instrumentKind = if (futures) InstrumentKind.PERPETUAL else InstrumentKind.SPOT,
                displayName = "${dto.baseAsset}/${dto.quoteAsset}.P".takeIf { futures },
                tradingSchedule = if (isTradFi) MarketHours.TRADFI_SESSION else MarketHours.ALWAYS_24_7,
                tradFiGroup = tradFiGroup,
            )
        }
    }

    suspend fun fetchTickerBatch(markets: List<Market>): TickerBatch = withContext(Dispatchers.IO) {
        if (futures) {
            // A market-wide 24h snapshot costs 40 weight, versus 1 per symbol.
            val groups = if (markets.size >= 40) listOf(markets) else markets.chunked(1)
            val batch = tickerBatches(groups) { group ->
                val query = if (group.size == 1) group.single().symbolQuery() else emptyList()
                marketTicks(group, query)
            }
            val covered = markets.filter { it.key in batch.values }
            if (covered.isEmpty()) return@withContext batch
            // All books cost 5 weight, versus 2 per symbol. Enrich only the successfully priced contracts.
            val books = if (covered.size >= 3) bookTickers(emptyList())
                else covered.flatMap { bookTickers(it.symbolQuery()).entries }.associate { it.toPair() }
            val tradFi = covered.filter { it.tradingSchedule == MarketHours.TRADFI_SESSION }
            val premiums = if (tradFi.isEmpty()) emptyMap()
                else if (tradFi.size >= 3) premiumIndices(emptyList())
                else tradFi.flatMap { premiumIndices(it.symbolQuery()).entries }.associate { it.toPair() }
            return@withContext batch.copy(values = covered.associate { market ->
                market.key to batch.values.getValue(market.key)
                    .withQuote(books[market.nativeSymbol])
                    .withPremium(premiums[market.nativeSymbol])
            })
        }
        tickerBatches(markets.chunked(20)) { group ->
            val symbols = listOf("symbols" to Json.encodeToString(group.map { it.nativeSymbol }))
            val values = marketTicks(group, symbols + ("type" to "MINI"))
            val quotes = bookTickers(symbols)
            val byKey = group.associateBy { it.key }
            values.map { it.withQuote(quotes[byKey.getValue(it.key).nativeSymbol]) }
        }
    }

    private suspend fun marketTicks(markets: List<Market>, query: List<Pair<String, String>>): List<Ticker> {
        val symbols = markets.associateBy { it.nativeSymbol }
        return decodeRows<TickerDto>(get("$api/ticker/24hr", query)).mapNotNull { dto ->
            symbols[dto.symbol]?.let { dto.toTicker(it.key) }
        }
    }

    /** A failing book never discards the prices received by the matching ticker request. */
    private suspend fun bookTickers(query: List<Pair<String, String>>): Map<String, BookTickerDto> =
        binanceAttempt { decodeRows<BookTickerDto>(get("$api/ticker/bookTicker", query)) }
            .onFailure { logger("binance: bookTicker failed: ${it.message}") }
            .getOrNull()?.associateBy { it.symbol }.orEmpty()

    /** A failing premiumIndex never discards the 24h prices received by the matching ticker request. */
    private suspend fun premiumIndices(query: List<Pair<String, String>>): Map<String, PremiumIndexDto> =
        binanceAttempt { decodeRows<PremiumIndexDto>(get("$api/premiumIndex", query)) }
            .onFailure { logger("binance: premiumIndex batch failed: ${it.message}") }
            .getOrNull()?.associateBy { it.symbol }.orEmpty()

    suspend fun candles(market: Market, timeframe: Timeframe, endTime: Long?, limit: Int, source: BinanceFuturesPrice? = null): List<Candle> =
        withContext(Dispatchers.IO) {
            val path = when (source) {
                null -> "$api/klines"
                BinanceFuturesPrice.MARK -> "$api/markPriceKlines"
                BinanceFuturesPrice.INDEX -> "$api/indexPriceKlines"
            }
            val symbolParameter = if (source == BinanceFuturesPrice.INDEX) "pair" else "symbol"
            val query = listOf(
                symbolParameter to market.nativeSymbol,
                "interval" to timeframe.id,
                "limit" to limit.coerceIn(1, if (futures) 1500 else 1000).toString(),
            ).withExclusiveEnd(endTime)
            val rows = binanceJson.parseToJsonElement(get(path, query)).jsonArray
            val now = System.currentTimeMillis()
            rows.mapNotNull { row ->
                val cells = row as? JsonArray ?: return@mapNotNull null
                if (cells.size < 7) return@mapNotNull null
                val openTime = cells[0].jsonPrimitive.longOrNull ?: return@mapNotNull null
                val open = cells[1].jsonPrimitive.content.finiteNumber() ?: return@mapNotNull null
                val high = cells[2].jsonPrimitive.content.finiteNumber() ?: return@mapNotNull null
                val low = cells[3].jsonPrimitive.content.finiteNumber() ?: return@mapNotNull null
                val close = cells[4].jsonPrimitive.content.finiteNumber() ?: return@mapNotNull null
                val volume = if (source == null) cells[5].jsonPrimitive.content.finiteNumber() ?: return@mapNotNull null else 0.0
                val closeTime = cells[6].jsonPrimitive.longOrNull ?: return@mapNotNull null
                Candle(
                    openTime = openTime,
                    open = open,
                    high = high,
                    low = low,
                    close = close,
                    volume = volume,
                    closed = closeTime < now,
                )
            }.sortedBy(Candle::openTime)
        }

    suspend fun fetchPremiumIndex(market: Market): BinanceFuturesMetrics? = withContext(Dispatchers.IO) {
        val dto = binanceJson.decodeFromString<PremiumIndexDto>(get("$api/premiumIndex", market.symbolQuery()))
        dto.takeIf { it.symbol == market.nativeSymbol }?.let {
            futuresMetrics(it.markPrice, it.indexPrice, it.lastFundingRate, it.nextFundingTime, it.time)
        }
    }

    suspend fun fetchOpenInterest(market: Market): BinanceOpenInterest? = withContext(Dispatchers.IO) {
        val dto = binanceJson.decodeFromString<OpenInterestDto>(get("$api/openInterest", market.symbolQuery()))
        dto.takeIf { it.symbol == market.nativeSymbol }?.let { openInterest(it.time, it.openInterest) }
    }

    suspend fun fetchOpenInterestHistory(market: Market, timeframe: Timeframe, endTime: Long?, limit: Int): List<BinanceOpenInterest> =
        withContext(Dispatchers.IO) {
            val period = when (timeframe) {
                Timeframe.M1 -> Timeframe.M5
                Timeframe.W1, Timeframe.MN1 -> Timeframe.D1
                else -> timeframe
            }
            val query = market.symbolQuery() + listOf("period" to period.id, "limit" to limit.coerceIn(1, 500).toString())
            binanceJson.decodeFromString<List<OpenInterestHistoryDto>>(get("/futures/data/openInterestHist", query.withExclusiveEnd(endTime)))
                .mapNotNull {
                    if (it.symbol != market.nativeSymbol || (endTime != null && it.timestamp >= endTime)) null
                    else openInterest(it.timestamp, it.sumOpenInterest, it.sumOpenInterestValue)
                }.distinctBy(BinanceOpenInterest::timestamp).sortedBy(BinanceOpenInterest::timestamp)
        }

    private fun Market.symbolQuery() = listOf("symbol" to nativeSymbol)

    private fun List<Pair<String, String>>.withExclusiveEnd(endTime: Long?) =
        if (endTime == null) this else this + ("endTime" to (endTime - 1).toString())

    private suspend fun get(path: String, query: List<Pair<String, String>> = emptyList()): String {
        val url = (base.trimEnd('/') + path).toHttpUrl().newBuilder()
        for ((name, value) in query) url.addQueryParameter(name, value)
        val request = Request.Builder().url(url.build()).get().build()
        return ExchangeRequests.execute(ExchangeId.BINANCE, client, request, ::errorFor).body
    }

    private fun errorFor(response: Response, body: String): Exception {
        val code = response.code
        val detail = body.take(200)
        return when (code) {
            451 -> ExchangeUnavailableException(ExchangeId.BINANCE, "Binance is unavailable in this region (HTTP $code): $detail")
            429, 418 -> {
                val suffix = response.header("Retry-After")?.let { ", retry after $it s" }.orEmpty()
                ExchangeHttpException(ExchangeId.BINANCE, code, "Binance rate limit hit (HTTP $code$suffix): $detail")
            }
            else -> ExchangeHttpException(ExchangeId.BINANCE, code, "Binance request failed (HTTP $code): $detail")
        }
    }

    private inline fun <reified T> decodeRows(body: String): List<T> = when (val payload = binanceJson.parseToJsonElement(body)) {
        is JsonArray -> payload.mapNotNull { runCatching { binanceJson.decodeFromJsonElement<T>(it) }.getOrNull() }
        else -> listOf(binanceJson.decodeFromJsonElement<T>(payload))
    }

    private companion object {
        val spotSymbolPart = Regex("[A-Za-z0-9]+")
        val perpetualTypes = setOf("PERPETUAL", "TRADIFI_PERPETUAL")
        val futuresQuoteAssets = setOf("USDT", "USDC")
        val equityUnderlyingTypes = setOf("EQUITY", "HK_EQUITY", "KR_EQUITY", "TW_EQUITY", "CN_EQUITY", "PREMARKET")

        fun classifyBinanceTradFi(underlyingType: String?, subTypes: List<String>): TradFiGroup? {
            val type = underlyingType?.trim()?.uppercase(Locale.ROOT).orEmpty()
            val subs = subTypes.map { it.trim().uppercase(Locale.ROOT) }
            return when {
                "ETF" in subs -> TradFiGroup.ETFS
                type in equityUnderlyingTypes -> TradFiGroup.STOCKS
                type == "COMMODITY" -> TradFiGroup.COMMODITIES
                type == "FX" -> TradFiGroup.FOREX
                type == "INDEX" -> TradFiGroup.INDICES
                type == "BOND" -> TradFiGroup.BONDS
                else -> null
            }
        }
    }
}

internal val binanceJson = Json { ignoreUnknownKeys = true }

internal suspend inline fun <T> binanceAttempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

internal fun String?.positivePrice(): Double? = this?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
internal fun String?.finiteNumber(): Double? = this?.toDoubleOrNull()?.takeIf(Double::isFinite)

internal fun futuresMetrics(mark: String?, index: String?, rate: String?, nextFunding: Long, timestamp: Long): BinanceFuturesMetrics? {
    val markPrice = mark.positivePrice()
    val indexPrice = index.positivePrice()
    if (timestamp <= 0L || (markPrice == null && indexPrice == null)) return null
    return BinanceFuturesMetrics(markPrice, indexPrice, rate.finiteNumber(), nextFunding.takeIf { it > 0L }, timestamp)
}

internal fun openInterest(timestamp: Long, quantity: String, notional: String? = null): BinanceOpenInterest? {
    val value = quantity.finiteNumber()?.takeIf { it >= 0.0 } ?: return null
    return BinanceOpenInterest(timestamp, value, notional.finiteNumber()?.takeIf { it >= 0.0 }).takeIf { timestamp > 0L }
}

@Serializable
private data class ExchangeInfoDto(val symbols: List<SymbolDto>)

@Serializable
private data class SymbolDto(
    val symbol: String,
    val status: String = "",
    val baseAsset: String = "",
    val quoteAsset: String = "",
    val quotePrecision: Int = 8,
    val pricePrecision: Int? = null,
    val contractType: String = "",
    val marginAsset: String? = null,
    val underlyingType: String? = null,
    val underlyingSubType: List<String> = emptyList(),
    val isSpotTradingAllowed: Boolean = false,
    val filters: List<FilterDto> = emptyList(),
)

@Serializable
private data class FilterDto(val filterType: String = "", val tickSize: String? = null)

@Serializable
private data class TickerDto(
    val symbol: String,
    val lastPrice: String,
    val openPrice: String? = null,
    val highPrice: String? = null,
    val lowPrice: String? = null,
    val volume: String? = null,
    val quoteVolume: String? = null,
    val closeTime: Long = 0,
) {
    fun toTicker(key: MarketKey): Ticker? {
        val last = lastPrice.positivePrice() ?: return null
        val open = openPrice.finiteNumber()
        return Ticker(
            key = key,
            last = last,
            open24h = open,
            high24h = highPrice.finiteNumber(),
            low24h = lowPrice.finiteNumber(),
            volumeBase24h = volume.finiteNumber(),
            volumeQuote24h = quoteVolume.finiteNumber(),
            changePct24h = changePct(last, open),
            timestamp = closeTime,
        )
    }
}

internal fun changePct(last: Double, open: Double?): Double? =
    open?.takeIf { it != 0.0 }?.let { (last - it) / it * 100.0 }

@Serializable
private data class BookTickerDto(val symbol: String, val bidPrice: String? = null, val askPrice: String? = null)

private fun Ticker.withQuote(quote: BookTickerDto?): Ticker =
    if (quote == null) this else copy(bid = quote.bidPrice.positivePrice(), ask = quote.askPrice.positivePrice())

private fun Ticker.withPremium(premium: PremiumIndexDto?): Ticker =
    if (premium == null) this else copy(
        indexPrice = premium.indexPrice.positivePrice() ?: indexPrice,
        markPrice = premium.markPrice.positivePrice() ?: markPrice,
    )

@Serializable
private data class PremiumIndexDto(
    val symbol: String,
    val markPrice: String? = null,
    val indexPrice: String? = null,
    val lastFundingRate: String? = null,
    val nextFundingTime: Long = 0,
    val time: Long,
)

@Serializable
private data class OpenInterestDto(val symbol: String, val openInterest: String, val time: Long)

@Serializable
private data class OpenInterestHistoryDto(
    val symbol: String,
    val sumOpenInterest: String,
    val sumOpenInterestValue: String? = null,
    val timestamp: Long,
)
