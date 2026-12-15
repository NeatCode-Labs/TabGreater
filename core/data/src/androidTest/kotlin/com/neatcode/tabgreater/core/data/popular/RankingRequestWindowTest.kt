package com.neatcode.tabgreater.core.data.popular

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.neatcode.tabgreater.core.model.IndexCaps
import com.neatcode.tabgreater.core.model.IndexSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RankingRequestWindowTest {
    @Test
    fun diskReopenKeepsHistoryAndTheLastAttemptEvenWhenTheRankingIsStale() = runBlocking {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = dir.resolve("ranking-${UUID.randomUUID()}.preferences_pb")
        suspend fun reopen(block: suspend (PopularPairsStore) -> Unit) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                block(PopularPairsStore(PreferenceDataStoreFactory.create(scope = scope) { file }))
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
            }
        }

        val now = 1_800_000_000_000L
        val day = PopularPairsRepository.REFRESH_INTERVAL_MS
        val caps = IndexCaps(100.0, 51.0, 13.0, 5.0, 80.0)
        val old = CachedPopularPairs(listOf("BTC/USDT"), now - day, listOf(IndexSample(now - day, caps)))
        try {
            reopen {
                it.write(old)
                assertTrue(it.reserve(now))
            }
            reopen {
                assertEquals(old, it.read())
                assertFalse(it.reserve(now + day - 1))
                assertTrue(it.reserve(now + day))
                it.releaseUnsent(now) // An older request cannot release a newer reservation.
                assertFalse(it.reserve(now + day + 1))
                it.releaseUnsent(now + day)
            }
            reopen {
                assertTrue(it.reserve(now + day + 2))
                assertEquals(old, it.read())
            }
        } finally {
            file.delete()
        }
    }
}
