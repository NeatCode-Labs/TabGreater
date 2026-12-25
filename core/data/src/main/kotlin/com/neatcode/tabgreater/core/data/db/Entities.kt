package com.neatcode.tabgreater.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "watchlists")
data class WatchlistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val position: Int,
    /** [com.neatcode.tabgreater.core.model.SparkPeriod.id] */
    val period: String = "24h",
    /** [com.neatcode.tabgreater.core.model.TileSize.id] */
    @ColumnInfo(name = "tile_size") val tileSize: String = "small",
    /** [com.neatcode.tabgreater.core.model.SortMode.id] */
    val sort: String = "custom",
)

@Entity(
    tableName = "watchlist_items",
    foreignKeys = [
        ForeignKey(
            entity = WatchlistEntity::class,
            parentColumns = ["id"],
            childColumns = ["watchlist_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("watchlist_id"),
        Index(value = ["watchlist_id", "market_key"], unique = true),
    ],
)
data class WatchlistItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "watchlist_id") val watchlistId: Long,
    /** Canonical key `"exchange:BASE/QUOTE"`. */
    @ColumnInfo(name = "market_key") val marketKey: String,
    val position: Int,
    @ColumnInfo(name = "accent_color") val accentColor: Long? = null,
)

/** Cached instrument list per exchange (refreshed daily / on demand). */
@Entity(
    tableName = "markets",
    indices = [
        Index("exchange"), Index("base"), Index("quote"), Index("instrument_kind"),
        Index(value = ["rollover_series_id", "outcome_side", "expires_at"]),
    ],
)
data class MarketEntity(
    @PrimaryKey @ColumnInfo(name = "market_key") val marketKey: String,
    val exchange: String,
    val base: String,
    val quote: String,
    @ColumnInfo(name = "native_symbol") val nativeSymbol: String,
    @ColumnInfo(name = "price_precision") val pricePrecision: Int,
    @ColumnInfo(name = "tick_size") val tickSize: Double?,
    val active: Boolean,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    /**
     * [com.neatcode.tabgreater.core.model.AssetClass.id]. The SQL default matches the
     * `ALTER TABLE` of [DatabaseMigrations.MIGRATION_2_3], so fresh and upgraded tables are equal.
     */
    @ColumnInfo(name = "asset_class", defaultValue = "'crypto'") val assetClass: String = "crypto",
    /** [com.neatcode.tabgreater.core.model.Market.underlying]; `null` for crypto. */
    val underlying: String? = null,
    @ColumnInfo(name = "instrument_kind", defaultValue = "'spot'") val instrumentKind: String = "spot",
    @ColumnInfo(name = "display_name") val displayName: String? = null,
    val description: String? = null,
    val unit: String? = null,
    val venue: String? = null,
    @ColumnInfo(name = "event_id") val eventId: String? = null,
    @ColumnInfo(name = "outcome_id") val outcomeId: String? = null,
    @ColumnInfo(name = "outcome_side") val outcomeSide: String? = null,
    @ColumnInfo(name = "expires_at") val expiresAt: Long? = null,
    @ColumnInfo(name = "rollover_series_id") val rolloverSeriesId: String? = null,
    @ColumnInfo(name = "trading_schedule", defaultValue = "'ALWAYS_24_7'") val tradingSchedule: String = "ALWAYS_24_7",
    @ColumnInfo(name = "tradfi_group") val tradFiGroup: String? = null,
)

/** Candle cache so tiles and charts are never empty on cold start. */
@Entity(
    tableName = "candles",
    primaryKeys = ["market_key", "timeframe", "open_time"],
)
data class CandleEntity(
    @ColumnInfo(name = "market_key") val marketKey: String,
    /** [com.neatcode.tabgreater.core.model.Timeframe.id] */
    val timeframe: String,
    @ColumnInfo(name = "open_time") val openTime: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
)

/** Last known ticker per market, so the grid renders instantly before the socket connects. */
@Entity(tableName = "ticker_snapshots")
data class TickerSnapshotEntity(
    @PrimaryKey @ColumnInfo(name = "market_key") val marketKey: String,
    val last: Double,
    @ColumnInfo(name = "open_24h") val open24h: Double?,
    @ColumnInfo(name = "high_24h") val high24h: Double?,
    @ColumnInfo(name = "low_24h") val low24h: Double?,
    @ColumnInfo(name = "volume_base_24h") val volumeBase24h: Double?,
    @ColumnInfo(name = "volume_quote_24h") val volumeQuote24h: Double?,
    @ColumnInfo(name = "change_pct_24h") val changePct24h: Double?,
    val timestamp: Long,
    @ColumnInfo(name = "index_price") val indexPrice: Double? = null,
)

/**
 * The user's chart drawings for one market, as the opaque JSON array the chart page produces.
 *
 * User data, not cache: nothing prunes this table, and watchlist import/export leave it alone.
 * One row per market key; drawing on another timeframe of the same pair edits the same row,
 * because a drawing is anchored to timestamps and prices rather than to bar indices.
 */
@Entity(tableName = ChartDrawingEntity.TABLE)
data class ChartDrawingEntity(
    /** Canonical key `"exchange:BASE/QUOTE"`. */
    @PrimaryKey @ColumnInfo(name = "market_key") val marketKey: String,
    /** JSON array of drawings; never `[]` — an empty set deletes the row instead. */
    val drawings: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    companion object {
        const val TABLE = "chart_drawings"
    }
}
