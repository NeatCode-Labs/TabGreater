package com.neatcode.tabgreater.core.exchange.bingx

import com.neatcode.tabgreater.core.exchange.ratelimit.TokenBucket
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class BingxSession(val startedAt: Long?, val closesAt: Long?, val reopensAt: Long?)

/**
 * All watchlists share one background lane. Queue one HTTP operation at a time, fairly
 * across contracts, leaving room for interactive calls in the adapter's own REST bucket.
 */
class BingxHistoryDownloader(
    private val adapter: BingxAdapter,
    private val now: () -> Long = System::currentTimeMillis,
    private val budget: TokenBucket = TokenBucket(capacity = 1.0, refillPerSecond = 0.2),
) {
    private val lane = Mutex()

    /** Returns the next desired wall-clock wake-up. A worker never sleeps through a break. */
    suspend fun refresh(
        key: MarketKey,
        completed: Map<Timeframe, Long>,
        onSynced: suspend (Timeframe, Long) -> Unit,
    ): Long? {
        val market = adapter.listMarkets().firstOrNull { it.key == key } ?: return null
        val session = request { adapter.historySession(market) }
        val started = now()
        val close = session.closesAt
        val nearClose = close != null && close - started <= BEFORE_CLOSE_MS
        val freshFor = if (nearClose) BEFORE_CLOSE_MS else REFRESH_MS - BEFORE_CLOSE_MS
        val cutoff = maxOf(started - freshFor, session.startedAt ?: 0L)
        var next = started + REFRESH_MS
        // Fill each missing chart before paging backwards on any one of them.
        // A refusal on an older page must not leave the shorter intervals empty.
        val extensions = mutableListOf<Download>()
        for (frame in adapter.nativeTimeframes.sortedByDescending { it.seconds }) {
            val previous = completed[frame]
            // Resume an interrupted batch without repeating its successful intervals.
            if (previous != null && previous in cutoff..started) {
                next = minOf(next, previous + REFRESH_MS)
                continue
            }
            if (close != null && now() >= close) break
            val download = Download(frame, previous, now())
            val more = fetchPage(market, download, close)
            // Checkpoint a successfully saved initial page. Older pages are best effort.
            if (download.count > 0) onSynced(frame, started)
            else next = minOf(next, started + EMPTY_RETRY_MS)
            if (more) extensions += download
        }
        // Round-robin across intervals. Do not lose the opening pages if a later
        // request is throttled or the market closes in the middle of the pass.
        while (extensions.isNotEmpty()) {
            val page = extensions.removeAt(0)
            if (fetchPage(market, page, close)) extensions += page
        }
        // Refresh the tail shortly before the break, then again at the next session.
        if (close != null) {
            if (nearClose || now() >= close) return session.reopensAt ?: (close + EMPTY_RETRY_MS)
            next = minOf(next, close - BEFORE_CLOSE_MS)
        }
        return next
    }

    private class Download(val frame: Timeframe, previous: Long?, val time: Long) {
        // Include the previously forming bar and a small overlap, even in February.
        val duration = if (frame == Timeframe.MN1) 28 * Timeframe.D1.millis else frame.millis
        private val maximum = BingxCandleCache.MAX_BARS
        val target = if (previous == null || previous !in 1..time) maximum else
            ((time - previous) / duration + 3).coerceAtMost(maximum.toLong()).toInt()
        val pageSize = when (frame) {
            Timeframe.MN1 -> 60
            Timeframe.W1, Timeframe.D1 -> 200
            else -> maximum
        }
        var count = 0
        var before: Long? = null
        // Bound even a broken endpoint returning one widely spaced candle on every page.
        var pagesLeft = (target - 1) / minOf(pageSize, 1_000) + 2
    }

    /** True when a further page might still add useful history. */
    private suspend fun fetchPage(market: Market, download: Download, close: Long?): Boolean = with(download) {
        if (close != null && now() >= close) return false
        // BingX includes closed slots in its time ranges. Allow headroom on older pages.
        val remaining = target - count
        val limit = if (before == null) minOf(remaining, pageSize)
            else minOf(remaining + remaining / 2 + 1, pageSize)
        val page = request {
            if (close != null && now() >= close) return@request emptyList()
            adapter.downloadPage(market, frame, before, limit)
        }
        if (page.isEmpty()) return false
        count += page.size
        pagesLeft--
        if (target <= minOf(pageSize, 1_000) || count >= target || pagesLeft <= 0) return false
        val upper = before ?: time
        val oldest = page.first().openTime
        before = oldest
        // A page may stop at 1,000 or include fewer bars because of trading breaks.
        val closedSlots = minOf(limit / 4L, 3 * Timeframe.D1.millis / duration + 1)
        val spansPeriod = (upper - oldest) / duration >= limit - closedSlots
        page.size >= minOf(limit, 1_000) - 1 || spansPeriod
    }

    private suspend fun <T> request(block: suspend () -> T): T = lane.withLock {
        budget.acquire()
        block()
    }

    private companion object {
        const val REFRESH_MS = 6 * 60 * 60_000L
        const val BEFORE_CLOSE_MS = 5 * 60_000L
        const val EMPTY_RETRY_MS = 15 * 60_000L
    }
}
