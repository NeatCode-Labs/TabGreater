package com.neatcode.tabgreater.core.data.popular

import android.content.res.AssetManager
import com.neatcode.tabgreater.core.model.IndexCaps
import com.neatcode.tabgreater.core.model.IndexSample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

// TGI1 stores an unsigned 16-bit count. One row per UTC day fits over 179 years.
internal const val MAX_INDEX_DAYS = 0xffff

/** Optional, read-only daily observations. No device cache writes and no network fallback. */
internal class IndexArchive(private val assets: AssetManager) {
    private val samples by lazy {
        try {
            assets.open("index-history-v1.bin").use(::decode)
        } catch (_: IOException) {
            emptyList()
        }
    }

    suspend fun read(): List<IndexSample> = withContext(Dispatchers.IO) { samples }

    companion object {
        // Big endian "TGI1", unsigned count, then (UTC millis, total, BTC, ETH, USDT, top 10).
        // Reject a malformed batch as a whole. The local ranking remains usable independently.
        internal fun decode(input: InputStream): List<IndexSample> = try {
            with(DataInputStream(input.buffered())) {
                if (readInt() != 0x54474931) return emptyList()
                val count = readUnsignedShort()
                if (count == 0) return emptyList()
                val rows = ArrayList<IndexSample>(count)
                repeat(count) {
                    val stamp = readLong()
                    val caps = IndexCaps(readDouble(), readDouble(), readDouble(), readDouble(), readDouble())
                    val sample = IndexSample(stamp, caps)
                    if (stamp <= 0L || !caps.valid || sample.utcDay <= (rows.lastOrNull()?.utcDay ?: -1L)) {
                        return emptyList()
                    }
                    rows.add(sample)
                }
                if (read() == -1) rows else emptyList()
            }
        } catch (_: IOException) {
            emptyList()
        }
    }
}

/** A read model only. The optional past must never occupy the daily ranking request window. */
data class IndexReadings(
    val samples: List<IndexSample>,
    val rankingFetchedAtMs: Long?,
    val latestFromArchive: Boolean,
)

internal fun indexReadings(
    cached: CachedPopularPairs?,
    archive: List<IndexSample>,
    now: Long,
): IndexReadings {
    val days = mutableMapOf<Long, IndexSample>()
    for (sample in archive) {
        if (sample.fetchedAtMs in 1..now && sample.caps.valid) days[sample.utcDay] = sample
    }
    // A real local observation wins for its date, even if a newer APK contains that day.
    val local = cached?.history.orEmpty().filter { it.fetchedAtMs in 1..now && it.caps.valid }
    for (sample in local) days[sample.utcDay] = sample
    val sorted = days.values.sortedBy { it.fetchedAtMs }.takeLast(MAX_INDEX_DAYS)
    return IndexReadings(
        samples = sorted,
        rankingFetchedAtMs = cached?.fetchedAtMs?.takeIf { it in 1..now },
        latestFromArchive = sorted.isNotEmpty() && sorted.last() != local.lastOrNull(),
    )
}
