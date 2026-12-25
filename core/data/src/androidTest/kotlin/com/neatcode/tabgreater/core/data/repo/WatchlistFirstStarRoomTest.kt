package com.neatcode.tabgreater.core.data.repo

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.neatcode.tabgreater.core.data.db.RoomTransactionRunner
import com.neatcode.tabgreater.core.data.db.TabGreaterDatabase
import com.neatcode.tabgreater.core.model.MarketKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WatchlistFirstStarRoomTest {
    @Test
    fun concurrentLauncherAndChartLinksShareOneMain() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TabGreaterDatabase::class.java).build()
        try {
            val repository = RoomWatchlistRepository(
                db.watchlistDao(), db.watchlistItemDao(), RoomTransactionRunner(db),
            )
            val start = CompletableDeferred<Unit>()
            val keys = listOf(MarketKey("binance:BTC/USDT"), MarketKey("gate:BTC/EUR"))
            val launches = List(4) {
                async(Dispatchers.IO) { start.await(); repository.ensureDefault() }
            }
            val stars = keys.map { key ->
                async(Dispatchers.IO) { start.await(); repository.toggleItem(null, key) }
            }
            start.complete(Unit)
            val ids = launches.awaitAll()
            assertTrue(stars.awaitAll().all { it })
            val list = repository.observeWatchlists().first().single()
            assertEquals("Main", list.name)
            assertEquals(setOf(list.id), ids.toSet())
            val items = repository.observeItems(list.id).first()
            assertEquals(keys.toSet(), items.map { it.key }.toSet())
            assertEquals(listOf(0, 1), items.map { it.position })
        } finally {
            db.close()
        }
    }
}
