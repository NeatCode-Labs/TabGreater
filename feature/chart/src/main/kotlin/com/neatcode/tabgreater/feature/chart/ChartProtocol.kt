package com.neatcode.tabgreater.feature.chart

import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.exchange.CandlePage
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * One bar in KLineChart's own shape — the field names are `KLineData`'s, so the JSON the bridge
 * emits can be handed to the data-loader callback untouched.
 */
@Serializable
data class ChartBar(
    val timestamp: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
)

/** `Candle` (epoch-millis `openTime`) as KLineChart's `KLineData`. */
fun Candle.toChartBar(): ChartBar =
    ChartBar(timestamp = openTime, open = open, high = high, low = low, close = close, volume = volume)

/** Envelope of every JS → Kotlin message. [id] is absent for fire-and-forget messages. */
@Serializable
data class Req(
    val id: String? = null,
    val action: String,
    val payload: JsonObject = JsonObject(emptyMap()),
    val hostGeneration: Long? = null,
    val targetGeneration: Long? = null,
)

/** Structured RPC failure metadata; the `error` field on the wire remains backwards-compatible. */
@Serializable
data class ChartRpcFailure(
    val error: String,
    val failureKind: String,
    val retryable: Boolean,
    val retryAfterMs: Long = 0L,
)

@Serializable
data class ChartScaleState(val automatic: Boolean)

enum class HistoryTarget { START, LATEST }

@Serializable
data class ChartHistory(
    val first: Long,
    val last: Long,
    val count: Int,
    val more: Boolean,
    val loading: Boolean,
    val failed: Boolean,
    val earlierEnd: Long? = null,
    val archiveStart: Long? = null,
    val archiveEnd: Long? = null,
    val venueStart: Long? = null,
    val archiveStale: Boolean = false,
    val archiveFailed: Boolean = false,
    val archiveRelease: Long? = null,
    val venueFailure: String? = null,
    val venueRetryAt: Long? = null,
    val monthlyThrough: Long? = null,
    val earlierSource: String? = null,
    val earlierThrough: Long? = null,
    val archivePartial: Boolean = false,
)

/** Source selection belongs to the app. A WebView cannot specify a URL or another market. */
interface ChartArchives {
    fun supports(target: ChartTarget): Boolean
    suspend fun earlier(target: ChartTarget, before: Long?): ArchivePage
}

@Serializable
data class ArchiveRequest(val before: Long? = null)

@Serializable
data class ArchivePage(
    val source: String,
    val points: List<IndexChartPoint>,
    val start: Long?,
    val through: Long?,
    val stale: Boolean = false,
    val release: Long? = null,
    val breaks: List<Long> = emptyList(),
    val monthlySource: String? = null,
    val monthlyThrough: Long? = null,
    val earlierSource: String? = null,
    val earlierThrough: Long? = null,
    val partial: Boolean = false,
)

@Serializable
data class ChartDataState(
    val ready: Boolean,
    val error: String? = null,
    val failureKind: String? = null,
    val retryable: Boolean = false,
    val retryAfterMs: Long = 0L,
    val automaticRetryInMs: Long? = null,
)

/**
 * `getBars` request. [type] is KLineChart's `DataLoadType`; [timestamp] is the open time of the
 * oldest loaded bar for `forward` (page older) and of the newest for `backward`, `null` on `init`.
 */
@Serializable
data class GetBarsReq(
    val exchange: String,
    val ticker: String,
    val instId: String = "",
    val type: String,
    val timestamp: Long? = null,
    val span: Int,
    val unit: String,
    val limit: Int,
)

/** `getBars` reply. [hasMoreOlder] drives KLineChart's left-edge paging. */
@Serializable
data class GetBarsRes(
    val bars: List<ChartBar>,
    val hasMoreOlder: Boolean,
    val earlierEnd: Long? = null,
)

/** Only switch away from the visible chart once the requested day has real bars. */
class HistoryWindow internal constructor(val target: ChartTarget, internal val page: GetBarsRes) {
    val last: ChartBar get() = page.bars.last()
    internal fun encode(): String = ChartProtocol.json.encodeToString(GetBarsRes.serializer(), page)
}

/** `subscribeBar` request: which market and period the live bar stream should follow. */
@Serializable
data class SubscribeBarReq(
    val exchange: String,
    val ticker: String,
    val instId: String = "",
    val span: Int,
    val unit: String,
)

/** `log` payload; `chart.js` also routes `window.onerror` through it. */
@Serializable
data class LogPayload(val kind: String = "info", val text: String = "")

/** The `tg.setMarket` symbol argument. */
@Serializable
data class ChartSymbol(
    val exchange: String,
    val ticker: String,
    val instId: String,
    val pricePrecision: Int,
    val volumePrecision: Int,
    val displayLabel: String? = null,
    val archiveLabel: String? = null,
)

/** [Market] as the symbol object `chart.js` passes back with every data-loader call. */
fun Market.toChartSymbol(volumePrecision: Int = DEFAULT_VOLUME_PRECISION): ChartSymbol =
    ChartSymbol(
        exchange = key.exchange.id,
        ticker = key.pair,
        instId = nativeSymbol,
        pricePrecision = pricePrecision,
        volumePrecision = volumePrecision,
        displayLabel = outcomeSide?.let { "${instrumentKind.label} · $it" } ?: displayName,
        archiveLabel = null,
    )

/** Base volumes are shown with 2 decimals; no exchange reports a base-volume precision. */
const val DEFAULT_VOLUME_PRECISION: Int = 2

/**
 * Wire format between `assets/chart/chart.js` and [ChartBridge] — pure Kotlin so it can be
 * exercised without a WebView.
 */
object ChartProtocol {

    const val ACTION_GET_BARS = "getBars"
    const val ACTION_GET_ARCHIVE = "getArchive"
    const val ACTION_SUBSCRIBE_BAR = "subscribeBar"
    const val ACTION_UNSUBSCRIBE_BAR = "unsubscribeBar"
    const val ACTION_LOG = "log"
    const val ACTION_READY = "ready"
    const val ACTION_DATA_STATE = "dataState"
    const val ACTION_SCALE_STATE = "scaleState"
    const val ACTION_HISTORY = "historyState"

    /** Notice: the user's drawings for one market changed (payload: [DrawingsPayload]). */
    const val ACTION_DRAWINGS_CHANGED = "drawingsChanged"

    /** Notice: the drawing mode or the selection changed (payload: [DrawingState]). */
    const val ACTION_DRAWING_STATE = "drawingState"

    /** Page older history (KLineChart prepends the result). */
    const val TYPE_FORWARD = "forward"

    val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Parses one JS message; `null` when it is not a request we understand. */
    fun parseRequest(raw: String): Req? = runCatching { json.decodeFromString<Req>(raw) }.getOrNull()

    /**
     * The chart prepends without deduplication. Only strictly older, unique timestamps count
     * as progress. A thin market or a venue cap can make any nonempty page short.
     */
    internal fun historyPage(page: CandlePage, endTime: Long?): GetBarsRes {
        val bars = page.candles.asSequence()
            .filter { it.openTime > 0 && (endTime == null || it.openTime < endTime) }
            .distinctBy { it.openTime }
            .sortedBy { it.openTime }
            .map { it.toChartBar() }
            .toList()
        val previous = page.earlierEnd?.takeIf { endTime != null && it in 1..endTime && bars.isEmpty() }
        return GetBarsRes(bars, page.canLoadOlder && bars.isNotEmpty(), previous)
    }

    /**
     * The exclusive upper bound to pass to `ExchangeAdapter.fetchOHLCV`: the oldest loaded bar
     * when paging older, `null` (= now) for `init` and for `backward`, which we never page.
     */
    fun endTimeFor(type: String, timestamp: Long?): Long? = if (type == TYPE_FORWARD) timestamp else null

    /** The canonical key a `{exchange, ticker}` pair names, or `null` if either is malformed. */
    fun marketKeyOf(exchange: String, ticker: String): MarketKey? =
        MarketKey.parseOrNull("$exchange:$ticker")
}
