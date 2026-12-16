package com.neatcode.tabgreater.core.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import com.neatcode.tabgreater.core.exchange.bingx.BingxCandleCache

/** Use the regular Room candle format in cacheDir, outside Android backup and device transfer. */
@Database(
    entities = [CandleEntity::class, BingxHistorySync::class, BingxCooldown::class, BingxReopening::class],
    version = 3,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
    exportSchema = true,
)
abstract class BingxCacheDatabase : RoomDatabase() {
    abstract fun candles(): BingxCandleDao

    companion object {
        const val NAME = "bingx-candles.db"

        fun build(context: Context): BingxCacheDatabase = Room.databaseBuilder(
            context.applicationContext, BingxCacheDatabase::class.java, context.cacheDir.resolve(NAME).absolutePath,
        ).build()
    }
}

/** A ticker, a partial watchlist refresh or one WS bar cannot prove a history sync succeeded. */
@Entity(tableName = "history_sync", primaryKeys = ["market", "frame"])
data class BingxHistorySync(val market: String, val frame: String, val syncedAt: Long)

@Entity(tableName = "cooldown")
data class BingxCooldown(val retryAt: Long, @PrimaryKey val id: Int = 1)

@Entity(tableName = "reopenings")
data class BingxReopening(@PrimaryKey val market: String, val opensAt: Long)

@Dao
interface BingxCandleDao : CandleDao {
    @Query("SELECT * FROM reopenings WHERE opensAt > :after")
    suspend fun reopenings(after: Long): List<BingxReopening>

    @Upsert
    suspend fun saveReopening(value: BingxReopening)

    // A paused pair can have a schedule even if its first candle has yet to download.
    @Query("SELECT market_key FROM candles UNION SELECT market FROM reopenings UNION SELECT market FROM history_sync")
    override suspend fun distinctKeys(): List<String>

    @Query("DELETE FROM reopenings WHERE market IN (:keys)")
    suspend fun forgetReopenings(keys: List<String>)

    @Query("SELECT retryAt FROM cooldown WHERE id = 1")
    suspend fun retryAt(): Long?

    @Upsert
    suspend fun deferUntil(value: BingxCooldown)

    @Query("""
        SELECT s.* FROM history_sync s WHERE s.market = :key AND EXISTS (
            SELECT 1 FROM candles c WHERE c.market_key = s.market AND c.timeframe = s.frame
        )
    """)
    suspend fun historySync(key: String): List<BingxHistorySync>

    @Upsert
    suspend fun markSynced(value: BingxHistorySync)

    @Query("DELETE FROM history_sync WHERE market IN (:keys)")
    suspend fun forgetSync(keys: List<String>)

    @Query("DELETE FROM candles WHERE market_key IN (:keys)")
    suspend fun deleteCandles(keys: List<String>)

    @Transaction
    override suspend fun deleteByKeys(keys: List<String>) {
        forgetReopenings(keys)
        forgetSync(keys)
        deleteCandles(keys)
    }

    @Query(
        """
        DELETE FROM candles WHERE market_key = :key AND timeframe = :frame AND open_time < (
            SELECT open_time FROM candles WHERE market_key = :key AND timeframe = :frame
            ORDER BY open_time DESC LIMIT 1 OFFSET :offset
        )
        """,
    )
    suspend fun trim(key: String, frame: String, offset: Int)

    @Transaction
    suspend fun save(bars: List<CandleEntity>) {
        val first = bars.firstOrNull() ?: return
        upsertAll(bars)
        trim(first.marketKey, first.timeframe, BingxCandleCache.MAX_BARS - 1)
    }
}
