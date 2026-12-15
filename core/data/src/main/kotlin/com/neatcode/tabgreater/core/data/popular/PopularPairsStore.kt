package com.neatcode.tabgreater.core.data.popular

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.neatcode.tabgreater.core.model.IndexSample
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.popularPairsDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "popular_pairs")

/** A ranking that was written to disk, with the wall clock at which it was fetched. */
data class CachedPopularPairs(
    val pairs: List<String>,
    val fetchedAtMs: Long,
    val history: List<IndexSample> = emptyList(),
)

/**
 * Disk cache of the quick-add ranking. [PopularPairsRepository] depends on this interface so the
 * 24 h refresh gate can be unit tested without Android.
 */
interface PopularPairsCache {
    /** The stored ranking, or `null` when nothing usable has been written yet. */
    suspend fun read(): CachedPopularPairs?

    /** Replaces the stored ranking. A failed write leaves the previous disk copy intact. */
    suspend fun write(ranking: CachedPopularPairs)
}

/**
 * Preferences DataStore implementation of [PopularPairsCache], in its own `popular_pairs` file so
 * a corrupt ranking can never take the app settings down with it. The pairs are stored as a JSON
 * array because their order *is* the ranking (a string set would lose it).
 */
class PopularPairsStore internal constructor(
    private val store: DataStore<Preferences>,
) : PopularPairsCache, RankingRequestWindow {
    constructor(context: Context) : this(context.popularPairsDataStore)

    override suspend fun reserve(atMs: Long): Boolean {
        var reserved = false
        try {
            store.edit { prefs ->
                // Older installs have a successful refresh timestamp but no attempt timestamp.
                val previous = prefs[Keys.LAST_ATTEMPT] ?: prefs[Keys.FETCHED_AT]
                if (previous == null || atMs - previous !in 0 until PopularPairsRepository.REFRESH_INTERVAL_MS) {
                    prefs[Keys.LAST_ATTEMPT] = atMs
                    reserved = true
                }
            }
        } catch (_: IOException) {
            return false // Never issue a request we cannot account for after a restart.
        }
        return reserved
    }

    override suspend fun releaseUnsent(atMs: Long) {
        try {
            store.edit { prefs ->
                if (prefs[Keys.LAST_ATTEMPT] == atMs) prefs.remove(Keys.LAST_ATTEMPT)
            }
        } catch (_: IOException) {
            // Keep the reservation until it expires.
        }
    }

    override suspend fun read(): CachedPopularPairs? {
        val prefs = store.data
            .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
            .first()
        val raw = prefs[Keys.PAIRS] ?: return null
        val fetchedAt = prefs[Keys.FETCHED_AT] ?: return null
        val pairs = try {
            Json.decodeFromString<List<String>>(raw)
        } catch (e: SerializationException) {
            return null
        }
        val history = try {
            prefs[Keys.HISTORY]?.let { Json.decodeFromString<List<IndexSample>>(it) }.orEmpty()
                .filter { it.fetchedAtMs in 1..fetchedAt && it.caps.valid }
                .distinctBy { it.fetchedAtMs }.sortedBy { it.fetchedAtMs }
        } catch (_: SerializationException) {
            emptyList()
        }
        return if (pairs.isEmpty()) null else CachedPopularPairs(pairs, fetchedAt, history)
    }

    override suspend fun write(ranking: CachedPopularPairs) {
        try {
            store.edit { prefs ->
                prefs[Keys.PAIRS] = Json.encodeToString(ranking.pairs)
                prefs[Keys.FETCHED_AT] = ranking.fetchedAtMs
                prefs[Keys.HISTORY] = Json.encodeToString(ranking.history)
            }
        } catch (e: IOException) {
            // The repository keeps this ranking in memory.
        }
    }

    private object Keys {
        val PAIRS = stringPreferencesKey("pairs")
        val HISTORY = stringPreferencesKey("index_samples")
        val FETCHED_AT = longPreferencesKey("fetched_at")
        val LAST_ATTEMPT = longPreferencesKey("last_attempt")
    }
}
