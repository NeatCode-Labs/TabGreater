package com.neatcode.tabgreater.widget

import com.neatcode.tabgreater.core.data.repo.HistoryState
import com.neatcode.tabgreater.core.data.repo.Sparkline
import com.neatcode.tabgreater.core.live.MarketState
import com.neatcode.tabgreater.core.live.PriceFreshness
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.PriceBasis
import com.neatcode.tabgreater.core.model.PriceFormat
import com.neatcode.tabgreater.core.model.ShrunkPrice
import com.neatcode.tabgreater.core.model.SparkPeriod
import com.neatcode.tabgreater.core.model.Ticker
import kotlinx.serialization.Serializable
import java.text.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * Everything one widget draws, already formatted and persisted as JSON in Glance state.
 *
 * The sparkline (24 h for pairs, up to 30 days for daily indices) travels as its (already downsampled, <= 96) closes rather than as a bitmap:
 * the pixel size is only known inside the composition, and points survive process death while an
 * in-memory bitmap does not. The points are kept even when [showSparkline] is off — they are
 * also the data behind the 24 h change when a ticker carries none, and
 * the service only re-reads the candle cache on some ticks, so the model has to carry them across.
 *
 * @property price already shrink-zeroed (`0.0₄123`) and grouped en-US.
 * @property hasChange a 24 h change is known; when it is not, [change] is the em dash and the
 *   widget draws it in the neutral text colour rather than as a gain.
 * @property stale the snapshot is older than [WidgetModelFactory.STALE_AFTER_MS]; the widget then
 *   draws the price at half alpha instead of pretending it is live.
 */
@Serializable
data class WidgetRenderModel(
    val key: String,
    val exchange: String,
    val pair: String,
    val price: String,
    val change: String,
    val changeUp: Boolean,
    val hasData: Boolean,
    val stale: Boolean,
    val updatedLabel: String,
    val backgroundArgb: Int,
    val showSparkline: Boolean,
    val spark: List<Float> = emptyList(),
    val hasChange: Boolean = true,
    /** Instrument type, unit and settlement details for the widget's freshness line. */
    val marketContext: String = "",
    /** True while a TradFi session market is outside regular trading hours (e.g. weekend). */
    val marketClosed: Boolean = false,
    /** True when [price] is the indicative index price for a TradFi-session market. */
    val indicativePrice: Boolean = false,
    /** True when [price] is indicative Index while [change] still comes from contract Last trades. */
    val statsFromLast: Boolean = false,
) {
    /** The market this widget is bound to, or `null` if the stored key no longer parses. */
    val marketKey: MarketKey? get() = MarketKey.parseOrNull(key)

    private val isIndex: Boolean get() = marketKey?.let(MarketIndex::from) != null

    /** Older widgets can still have a pair of daily closes saved by an earlier build. */
    internal val hasSparkline: Boolean
        get() = showSparkline && if (isIndex) MarketIndex.chartDays(spark.size) != null else spark.size >= 2

    /** The header stays visible even on short widgets that omit the freshness line. */
    internal val chartTitle: String
        get() = if (isIndex && hasSparkline) "$pair · ${MarketIndex.chartDays(spark.size)}D chart" else pair

    internal fun sparkColor(scheme: WidgetScheme): Int = when {
        isIndex || !hasChange -> scheme.secondary
        changeUp -> scheme.up
        else -> scheme.down
    }

    internal fun detailLine(updated: (String) -> String): String {
        if (isIndex) {
            return listOf("Daily", updatedLabel).filter(String::isNotBlank).joinToString(" · ")
        }
        val indicativeTag = when {
            indicativePrice && statsFromLast -> "Idx · Last 24h"
            indicativePrice -> "Idx"
            else -> null
        }
        return listOfNotNull(
            contextForDisplay().takeIf(String::isNotBlank),
            indicativeTag,
            "Closed".takeIf { marketClosed },
            updatedLabel.takeIf(String::isNotBlank)?.let(updated),
        ).joinToString(" · ")
    }

    /** An older cached widget put a category immediately before the instrument type. */
    internal fun contextForDisplay(): String {
        val first = marketContext.substringBefore(" · ")
        if (InstrumentKind.entries.any { it.label == first }) return marketContext
        val details = marketContext.substringAfter(" · ", missingDelimiterValue = "")
        val type = details.substringBefore(" · ")
        return if (InstrumentKind.entries.any { it.label == type }) details else marketContext
    }
}

/** Outcome sides lead so a long question cannot hide the only distinction in a widget/result row. */
internal fun Market.compactDisplayLabel(): String {
    val label = displayName?.takeIf(String::isNotBlank) ?: key.fallbackLabel
    if (instrumentKind != InstrumentKind.OUTCOME && outcomeSide.isNullOrBlank()) return label
    val side = outcomeSide?.takeIf(String::isNotBlank) ?: return label
    val prompt = label.removePrefix("$side · ").removeSuffix(" · $side").takeIf(String::isNotBlank) ?: label
    if (prompt.equals(side, ignoreCase = true)) return side
    val segments = prompt.split(" · ").map(String::trim).filter(String::isNotEmpty)
    return if (segments.size > 1) {
        "${compactOutcomeHeadline(side, segments.last())}\n${segments.dropLast(1).joinToString(" · ")}"
    } else {
        "$side · $prompt"
    }
}

private fun compactOutcomeHeadline(side: String, participant: String): String {
    val full = "$side · $participant"
    if (full.length <= MAX_EVENT_HEADLINE_CHARS) return full
    val words = participant.split(Regex("\\s+")).filter(String::isNotBlank)
    if (words.size < 2) return full
    val city = words.indexOfFirst { it.equals("city", ignoreCase = true) }
    val locationWords = if (city >= 0) {
        words.take(city).map { it.take(2).uppercase(Locale.ROOT) } + words[city].take(1).uppercase(Locale.ROOT)
    } else {
        words.dropLast(1).map { it.take(1).uppercase(Locale.ROOT) }
    }
    val compact = "$side · ${locationWords.joinToString("")} ${words.last()}"
    return compact.takeIf { it.length < full.length } ?: full
}

private const val MAX_EVENT_HEADLINE_CHARS = 24

/** The live widget has one compact headline row; keep the participant and side ahead of context. */
private fun Market.compactWidgetLabel(): String = compactDisplayLabel().substringBefore('\n')

/**
 * Turns a [WidgetConfig] plus the newest [Ticker] into a [WidgetRenderModel]. Pure and
 * side-effect free (the clock and the zone are parameters) so the formatting rules — precision,
 * signed percentage, staleness — are unit tested on the JVM.
 */
internal object WidgetModelFactory {
    private val dailyTime = DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.US)

    /** Older than this and the price is drawn dimmed: the live layer has clearly lost the market. */
    const val STALE_AFTER_MS: Long = 10L * 60 * 1000

    private const val SUBSCRIPT_ZERO = '₀'

    fun build(
        config: WidgetConfig,
        ticker: Ticker?,
        pricePrecision: Int?,
        spark: List<Float>,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        confirmedAtEpochMs: Long? = ticker?.timestamp,
        isStale: Boolean? = null,
        historyAnchor: Double? = spark.firstOrNull()?.toDouble(),
        market: Market? = null,
        marketClosed: Boolean = false,
        indicativeHistory: Boolean = false,
    ): WidgetRenderModel {
        val index = MarketIndex.from(config.key)
        val usesIndicative = usesIndicativePrice(ticker, market)
        val displayedPrice = displayedPriceOf(ticker, market)
        val usesIndicativeHistory = usesIndicative && indicativeHistory &&
            historyAnchor != null && historyAnchor > 0.0 && historyAnchor.isFinite()
        val changePct = when {
            index != null -> ticker?.changePct24h
            ticker == null -> null
            usesIndicativeHistory -> windowChangePct(displayedPrice!!, historyAnchor)
            else -> ticker.changePct24h
                ?: derivedChangePct(ticker)
                ?: windowChangePct(ticker.last, historyAnchor)
        }
        val precision = pricePrecision ?: PriceFormat.fallbackPrecision(displayedPrice)
        val displayPair = index?.symbol ?: market?.compactWidgetLabel() ?: config.key.fallbackLabel
        val unit = PriceFormat.cardUnit(market?.unit, displayPair)
        val headline = if (unit != null) {
            "$displayPair · $unit"
        } else if (market?.instrumentKind == InstrumentKind.PERPETUAL && !displayPair.endsWith(".P") && displayPair.length <= 22) {
            "$displayPair · Perp"
        } else {
            displayPair
        }
        return WidgetRenderModel(
            key = config.key.value,
            exchange = if (index != null) "DAILY INDEX" else config.key.exchange.displayName.uppercase(Locale.ROOT),
            pair = headline,
            price = displayedPrice?.let { index?.format(it) ?: shrink(PriceFormat.formatPriceCompact(it, precision)) } ?: PriceFormat.NO_VALUE,
            change = PriceFormat.formatChangePct(changePct),
            changeUp = (changePct ?: 0.0) >= 0.0,
            hasData = ticker != null,
            stale = when {
                marketClosed -> false
                index != null -> ticker == null || now - ticker.timestamp !in 0 until MarketIndex.DAY_MS
                else -> isStale ?: (ticker == null || now - ticker.timestamp > STALE_AFTER_MS)
            },
            updatedLabel = if (index != null) ticker?.let { dailyTime.format(Instant.ofEpochMilli(it.timestamp).atZone(zone)) }.orEmpty()
                else confirmedAtEpochMs?.let { clockOf(it, zone) }.orEmpty(),
            backgroundArgb = config.blendedArgb,
            showSparkline = config.showSparkline,
            spark = spark,
            hasChange = changePct != null,
            marketContext = market?.let(::contextLabel).orEmpty(),
            marketClosed = marketClosed,
            indicativePrice = usesIndicative,
            statsFromLast = usesIndicative && !usesIndicativeHistory && changePct != null,
        )
    }

    /**
     * Builds a [WidgetRenderModel] from a cached [history] sparkline, resolving indicative-index
     * basis alignment, live forming-bar grafting, 24 h history anchor, and market-closed state.
     *
     * When [previous] is supplied and [includeSparklines] is `false`, existing 24 h sparkline
     * points are reused unless the indicative-price basis changed or [previous] had no points.
     */
    fun buildFromHistory(
        config: WidgetConfig,
        ticker: Ticker?,
        pricePrecision: Int?,
        market: Market?,
        history: Sparkline,
        priceState: MarketState?,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        previous: WidgetRenderModel? = null,
        includeSparklines: Boolean = true,
        confirmedAtEpochMs: Long? = ticker?.timestamp,
        isStale: Boolean? = null,
    ): WidgetRenderModel {
        val period = MarketIndex.chartPeriod(config.key, SparkPeriod.HOURS_24)
        val usesIndicative = usesIndicativePrice(ticker, market)
        val verifiedHistory = history.takeIf { it.history == HistoryState.VERIFIED && !it.isEmpty }
        val indicativeHistory = usesIndicative && verifiedHistory?.priceBasis == PriceBasis.INDEX
        val basisChanged = previous != null && (
            previous.indicativePrice != usesIndicative ||
                (usesIndicative && previous.statsFromLast == indicativeHistory)
            )
        val rawSpark = if (includeSparklines || period != SparkPeriod.HOURS_24 || basisChanged || previous?.spark.isNullOrEmpty()) {
            history.points.toList()
        } else {
            previous.spark
        }
        val sparkLast = sparkLastPriceOf(ticker, market, history.priceBasis)
        val spark = if (sparkLast != null && rawSpark.size >= 2 && period == SparkPeriod.HOURS_24 && history.forming) {
            rawSpark.dropLast(1) + sparkLast.toFloat()
        } else {
            rawSpark
        }
        val historyAnchor = when {
            verifiedHistory == null -> null
            usesIndicative && verifiedHistory.priceBasis == PriceBasis.INDEX -> verifiedHistory.firstClose
            verifiedHistory.priceBasis == PriceBasis.LAST -> verifiedHistory.firstClose
            else -> null
        }
        val closed = priceState?.freshness == PriceFreshness.MARKET_CLOSED
        return build(
            config = config,
            ticker = ticker,
            pricePrecision = pricePrecision,
            spark = spark,
            now = now,
            zone = zone,
            confirmedAtEpochMs = confirmedAtEpochMs,
            isStale = isStale,
            historyAnchor = historyAnchor,
            market = market,
            marketClosed = closed,
            indicativeHistory = indicativeHistory,
        )
    }

    /** True when the widget displays the indicative index price instead of the contract last trade. */
    fun usesIndicativePrice(ticker: Ticker?, market: Market?): Boolean =
        market?.tradingSchedule == MarketHours.TRADFI_SESSION && ticker?.indexPrice != null

    /** Indicative index price for TradFi-session contracts when available, else last trade price. */
    fun displayedPriceOf(ticker: Ticker?, market: Market?): Double? =
        if (usesIndicativePrice(ticker, market)) ticker?.indexPrice else ticker?.last

    /**
     * Live point that may be grafted onto the forming 24 h sparkline bar without mixing bases:
     * Index price only onto Index candles, otherwise the contract's Last trade price.
     */
    fun sparkLastPriceOf(ticker: Ticker?, market: Market?, sparkBasis: PriceBasis): Double? =
        if (usesIndicativePrice(ticker, market) && sparkBasis == PriceBasis.INDEX) {
            ticker?.indexPrice
        } else {
            ticker?.last
        }

    private fun contextLabel(market: Market): String = buildList {
        add(market.instrumentKind.label)
        market.outcomeSide?.takeIf(String::isNotBlank)?.let(::add)
        market.venue?.takeIf(String::isNotBlank)?.let(::add)
        market.unit?.takeIf(String::isNotBlank)?.let(::add)
        market.expiresAt?.let { expiry ->
            add("Deadline ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(expiry))}")
        }
        if (!market.active) add("Inactive")
    }.joinToString(" · ")

    /** `hh:mm:ss` in the device's zone — the "Last updated" line asks the widget to show. */
    fun clockOf(epochMillis: Long, zone: ZoneId): String {
        val time = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalTime()
        return String.format(Locale.ROOT, "%02d:%02d:%02d", time.hour, time.minute, time.second)
    }

    /**
     * The leading-zero compression rendered with Unicode subscripts (`0.0₄123`), because
     * Glance has no `AnnotatedString` and therefore no real subscript span.
     */
    fun shrink(formatted: String): String {
        val shrunk: ShrunkPrice = PriceFormat.shrinkZeros(formatted)
        val zeros = shrunk.zeroCount ?: return shrunk.prefix
        return shrunk.prefix + subscript(zeros) + shrunk.rest
    }

    /**
     * Last resort when a ticker carries neither a 24 h change nor a 24 h open: measure across
     * the 24 h sparkline window, whose first point is the real close of 24 h ago
     * (`downsampleCloses` keeps the first sample exact).
     */
    private fun windowChangePct(price: Double, historyAnchor: Double?): Double? {
        val first = historyAnchor ?: return null
        if (first <= 0.0 || !first.isFinite()) return null
        return (price - first) / first * 100.0
    }

    /** Exchanges that only stream `open24h` still get a percentage instead of an em dash (always Last basis). */
    private fun derivedChangePct(ticker: Ticker): Double? {
        val open = ticker.open24h ?: return null
        if (open <= 0.0 || !open.isFinite()) return null
        return (ticker.last - open) / open * 100.0
    }

    private fun subscript(count: Int): String {
        val digits = count.toString()
        val out = StringBuilder(digits.length)
        for (c in digits) out.append(SUBSCRIPT_ZERO + (c - '0'))
        return out.toString()
    }
}
