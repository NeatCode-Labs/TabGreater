package com.neatcode.tabgreater.core.data.popular

import com.neatcode.tabgreater.core.model.IndexSample
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The quick-add ranking behind the chips under the "+ Ticker" search field.
 *
 * The whole point is to touch the network as little as CoinGecko's public tier asks for: the
 * ranking is shared by search, market indices and widgets and refreshed at most once per 24 h.
 * Everything else is served from [cache]. A failed or throttled
 * fetch never retries in a loop and never clears anything: it falls back to the cached list and,
 * when there is no cache at all, to [DEFAULT_POPULAR_PAIRS], so the row is never empty.
 *
 * @param clock wall clock in millis, injectable so the 24 h gate is unit testable.
 */
internal const val MAX_INDEX_DAYS = 0xffff

/** Daily index observations assembled from cached on-device rankings. */
data class IndexReadings(
    val samples: List<IndexSample>,
    val rankingFetchedAtMs: Long?,
    val latestFromArchive: Boolean = false,
)

internal fun indexReadings(
    cached: CachedPopularPairs?,
    now: Long,
): IndexReadings {
    val days = mutableMapOf<Long, IndexSample>()
    val local = cached?.history.orEmpty().filter { it.fetchedAtMs in 1..now && it.caps.valid }
    for (sample in local) days[sample.utcDay] = sample
    val sorted = days.values.sortedBy { it.fetchedAtMs }.takeLast(MAX_INDEX_DAYS)
    return IndexReadings(
        samples = sorted,
        rankingFetchedAtMs = cached?.fetchedAtMs?.takeIf { it in 1..now },
        latestFromArchive = false,
    )
}

class PopularPairsRepository(
    private val cache: PopularPairsCache,
    private val source: PopularPairsSource,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val mutex = Mutex()
    @Volatile private var memory: CachedPopularPairs? = null

    /** When the last attempt failed; nothing tries again before [RETRY_AFTER_FAILURE_MS]. */
    private var failedAtMs: Long? = null

    /**
     * The ranked pairs to show. Never empty, never throws. The mutex means two screens opening at
     * once share one refresh instead of racing into two requests.
     */
    suspend fun pairs(): List<String> = current()?.pairs ?: DEFAULT_POPULAR_PAIRS

    suspend fun samples(): List<IndexSample> = indexReadings(current(), clock()).samples

    internal suspend fun savedSamples(): List<IndexSample> =
        indexReadings(memory ?: cache.read(), clock()).samples

    /** Render saved readings before waiting for a refresh, even if another fetch holds the mutex. */
    fun observeIndices(): Flow<IndexReadings> = flow {
        val saved = indexReadings(memory ?: cache.read(), clock())
        if (saved.samples.isNotEmpty()) emit(saved)
        while (true) {
            val ranking = current()
            emit(indexReadings(ranking, clock()))
            val targetAt = if (ranking != null && isFresh(ranking, clock())) {
                ranking.fetchedAtMs + REFRESH_INTERVAL_MS
            } else {
                clock() + RETRY_AFTER_FAILURE_MS
            }
            // Wait in bounded slices against the wall clock so Android Doze pauses do not stretch
            // a 24 h monotonic delay across multiple days.
            while (true) {
                val remaining = targetAt - clock()
                if (remaining <= 0L) break
                delay(minOf(remaining, DOZE_WAKE_SLICE_MS))
            }
        }
    }.distinctUntilChanged()

    private suspend fun current(): CachedPopularPairs? = mutex.withLock {
        val cached = memory ?: cache.read()?.also { memory = it }
        val now = clock()
        when {
            cached != null && isFresh(cached, now) -> cached
            !mayAttempt(now) -> cached
            else -> {
                val fetched = source.fetch()
                if (fetched == null || fetched.pairs.isEmpty()) {
                    failedAtMs = now
                    cached
                } else {
                    failedAtMs = null
                    val past = cached?.history.orEmpty().filter { it.fetchedAtMs < now }
                    val sample = fetched.caps?.takeIf { it.valid }?.let { IndexSample(now, it, fetched.sourceTimeMs) }
                    val history = if (sample == null) past else (past + sample).takeLast(MAX_INDEX_DAYS)
                    val updated = CachedPopularPairs(fetched.pairs, now, history)
                    memory = updated
                    cache.write(updated)
                    updated
                }
            }
        }
    }

    /**
     * A cache written in the future (the clock moved backwards, or a time zone/NTP jump) counts as
     * stale rather than fresh forever.
     */
    private fun isFresh(cached: CachedPopularPairs, now: Long): Boolean =
        (now - cached.fetchedAtMs) in 0 until REFRESH_INTERVAL_MS

    /**
     * Avoid repeated disk checks and connection attempts while offline. The source separately
     * enforces the daily limit on sent requests, even when this process has been restarted.
     */
    private fun mayAttempt(now: Long): Boolean {
        val failed = failedAtMs ?: return true
        return (now - failed) !in 0 until RETRY_AFTER_FAILURE_MS
    }

    companion object {
        /** CoinGecko's public tier expects callers to cache; one refresh per day is plenty. */
        const val REFRESH_INTERVAL_MS: Long = 24L * 60 * 60 * 1000

        /** Minimum time between local checks after a failed refresh. */
        const val RETRY_AFTER_FAILURE_MS: Long = 15L * 60 * 1000

        /** Bounded slice for wall-clock checks across Doze pauses. */
        private const val DOZE_WAKE_SLICE_MS: Long = 15L * 60 * 1000
    }
}
