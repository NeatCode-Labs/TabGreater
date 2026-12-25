package com.neatcode.tabgreater.core.data.db

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Full SQLite schema migration verification from v1 through v7 using Room's [MigrationTestHelper]. */
@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        TabGreaterDatabase::class.java,
    )

    @Test
    fun migrateAllVersionsFrom1To7() {
        helper.createDatabase(TEST_DB, 1).use { db ->
            db.execSQL(
                "INSERT INTO watchlists (id, name, position, period, tile_size, sort) " +
                    "VALUES (1, 'Main', 0, '24h', 'small', 'custom')",
            )
            db.execSQL(
                "INSERT INTO watchlist_items (id, watchlist_id, market_key, position, accent_color) " +
                    "VALUES (1, 1, 'kraken:BTC/EUR', 0, NULL), " +
                    "(2, 1, 'binance:BTC/USDT', 1, NULL), " +
                    "(3, 1, 'bingx:PERP_DXY/USDT', 2, NULL), " +
                    "(4, 1, 'gate:ETH/USDT', 3, NULL)",
            )
            db.execSQL(
                "INSERT INTO markets (market_key, exchange, base, quote, native_symbol, price_precision, tick_size, active, updated_at) " +
                    "VALUES ('kraken:BTC/EUR', 'kraken', 'BTC', 'EUR', 'XXBTZEUR', 1, 0.1, 1, 1000), " +
                    "('binance:BTC/USDT', 'binance', 'BTC', 'USDT', 'BTCUSDT', 2, 0.01, 1, 1000)",
            )
            db.execSQL(
                "INSERT INTO ticker_snapshots (market_key, last, timestamp) " +
                    "VALUES ('binance:BTC/USDT', 65000.0, 2000)",
            )
        }

        val migrated = Room.databaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            TabGreaterDatabase::class.java,
            TEST_DB,
        ).addMigrations(*DatabaseMigrations.ALL).build()
        try {
            migrated.openHelper.writableDatabase.use { db ->
                // Retired watchlist items deleted and surviving positions re-indexed 0, 1
                db.query("SELECT market_key, position FROM watchlist_items ORDER BY position ASC").use { c ->
                    val rows = mutableListOf<Pair<String, Int>>()
                    while (c.moveToNext()) rows += c.getString(0) to c.getInt(1)
                    assertEquals(listOf("binance:BTC/USDT" to 0, "gate:ETH/USDT" to 1), rows)
                }
                // Retired markets deleted; surviving market gets trading_schedule default and null tradfi_group
                db.query("SELECT market_key, trading_schedule, tradfi_group FROM markets").use { c ->
                    assertEquals(1, c.count)
                    c.moveToFirst()
                    assertEquals("binance:BTC/USDT", c.getString(0))
                    assertEquals("ALWAYS_24_7", c.getString(1))
                    assertNull(c.getString(2))
                }
                // Duplicate candle index dropped
                db.query(
                    "SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_candles_market_key_timeframe_open_time'",
                ).use { c ->
                    assertFalse(c.moveToFirst())
                }
                // ticker_snapshots gained nullable index_price
                db.query("SELECT index_price FROM ticker_snapshots WHERE market_key = 'binance:BTC/USDT'").use { c ->
                    c.moveToFirst()
                    assertNull(if (c.isNull(0)) null else c.getDouble(0))
                }
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrate6To7DeletesRetiredDrawingsAndReindexesEachWatchlist() {
        helper.createDatabase(TEST_DB_6_7, 6).use { db ->
            db.execSQL(
                "INSERT INTO watchlists (id, name, position, period, tile_size, sort) " +
                    "VALUES (1, 'A', 0, '24h', 'small', 'custom'), (2, 'B', 1, '24h', 'small', 'custom')",
            )
            db.execSQL(
                "INSERT INTO watchlist_items (id, watchlist_id, market_key, position) VALUES " +
                    "(10, 1, 'kucoin:SOL/USDT', 0), (11, 1, 'binance:BTC/USDT', 5), (12, 1, 'mexc:ETH/USDT', 9), " +
                    "(20, 2, 'bingx:PERP_DJI/USDT', 0), (21, 2, 'hyperliquid:PERP_BTC/USD', 3)",
            )
            db.execSQL(
                "INSERT INTO chart_drawings (market_key, drawings, updated_at) VALUES " +
                    "('kraken:BTC/EUR', '[1]', 100), ('kucoin:SOL/USDT', '[1]', 100), " +
                    "('mexc:ETH/USDT', '[1]', 100), ('bingx:PERP_DXY/USDT', '[1]', 100), " +
                    "('binance:BTC/USDT', '[1]', 100)",
            )
        }

        helper.runMigrationsAndValidate(TEST_DB_6_7, 7, true, DatabaseMigrations.MIGRATION_6_7).use { db ->
            db.query("SELECT watchlist_id, market_key, position FROM watchlist_items ORDER BY watchlist_id, position")
                .use { c ->
                    val rows = mutableListOf<Triple<Long, String, Int>>()
                    while (c.moveToNext()) rows += Triple(c.getLong(0), c.getString(1), c.getInt(2))
                    assertEquals(
                        listOf(
                            Triple(1L, "binance:BTC/USDT", 0),
                            Triple(2L, "hyperliquid:PERP_BTC/USD", 0),
                        ),
                        rows,
                    )
                }
            db.query("SELECT market_key FROM chart_drawings").use { c ->
                val keys = mutableListOf<String>()
                while (c.moveToNext()) keys += c.getString(0)
                assertEquals(listOf("binance:BTC/USDT"), keys)
            }
        }
    }

    private companion object {
        const val TEST_DB = "migration-test-1-7"
        const val TEST_DB_6_7 = "migration-test-6-7"
    }
}
