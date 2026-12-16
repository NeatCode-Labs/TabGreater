package com.neatcode.tabgreater.core.exchange.bingx

import com.neatcode.tabgreater.core.exchange.CandlePage
import com.neatcode.tabgreater.core.model.Candle
import java.util.TreeMap
import kotlinx.coroutines.sync.Mutex

/**
 * One in-process window per known contract and native interval. Only a page joined at the
 * left edge may extend history backwards. Keep real session gaps and never invent bars.
 */
internal class BingxChartHistory(private val capacity: Int) {
    // Hold only while applying and persisting a batch. Network waits stay outside.
    val writeLock = Mutex()
    private val bars = TreeMap<Long, Candle>()
    private val liveRevisions = mutableMapOf<Long, Long>()
    var revision = 0L
        private set

    /** A slow HTTP response must not overwrite stream updates received while it was in flight. */
    fun withNewerUpdates(page: List<Candle>, since: Long): List<Candle> {
        if (since == revision) return page
        return page.map { bar ->
            if ((liveRevisions[bar.openTime] ?: 0L) <= since) bar
            else bars[bar.openTime] ?: bar
        }
    }

    private var lastRequestLimit = 0
    private var lastRequestAt: Long? = null
    private var downloaded = false

    @Volatile
    var restored = false
        private set

    /** A disk replay cannot overwrite live updates or satisfy the fresh REST fast path. */
    @Synchronized
    fun restore(saved: List<Candle>) {
        if (restored) return
        for (bar in saved) bars.putIfAbsent(bar.openTime, bar)
        trim()
        restored = true
    }

    @Synchronized
    fun accept(
        page: List<Candle>, before: Long?, limit: Int, receivedAt: Long, background: Boolean = false,
    ): Boolean {
        if (page.isEmpty()) return false
        if (before != null) {
            if (bars.isEmpty() || before != bars.firstKey()) return false
        } else if (limit > 2) {
            // A smaller, overlapping watchlist refresh should not discard a longer chart.
            // A disjoint snapshot starts a new window, without splicing across unknown gaps.
            if (bars.isNotEmpty() && page.first().openTime > bars.lastKey()) {
                bars.clear()
                liveRevisions.clear()
                // A short new session can be disjoint. The next offline fallback should
                // restore older real bars still present in the bounded disk cache.
                restored = false
            }
            downloaded = background
            lastRequestAt = receivedAt
            lastRequestLimit = limit
        }
        for (bar in page) bars[bar.openTime] = bar
        trim()
        return true
    }

    @Synchronized
    fun live(bar: Candle): Boolean {
        if (bars[bar.openTime] == bar) return false
        bars[bar.openTime] = bar
        liveRevisions[bar.openTime] = ++revision
        trim()
        return true
    }

    private fun trim() {
        while (bars.size > capacity) liveRevisions.remove(bars.pollFirstEntry().key)
    }

    @Synchronized
    fun recent(limit: Int, now: Long, lifetime: Long): CandlePage? {
        val at = lastRequestAt ?: return null
        if (now - at !in 0 until lifetime) return null
        if (limit != lastRequestLimit && !(downloaded && limit < lastRequestLimit)) return null
        return CandlePage(bars.descendingMap().values.take(limit).asReversed())
    }

    @Synchronized
    fun available(): Boolean = bars.size >= 2

    @Synchronized
    fun history(before: Long?, limit: Int): CandlePage? {
        if (!available()) return null
        val window = if (before == null) bars else bars.headMap(before, false)
        val result = window.descendingMap().values.take(limit).asReversed()
        if (result.isEmpty()) return null
        return CandlePage(result, canLoadOlder = result.first().openTime > bars.firstKey())
    }

    // After reopening, a recent-page fast path must not bypass the first new history request.
    @Synchronized
    fun invalidateRequest() {
        lastRequestAt = null
    }
}
