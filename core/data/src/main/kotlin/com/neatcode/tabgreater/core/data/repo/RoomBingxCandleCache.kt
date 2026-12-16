package com.neatcode.tabgreater.core.data.repo

import com.neatcode.tabgreater.core.data.db.BingxCandleDao
import com.neatcode.tabgreater.core.data.db.BingxCooldown
import com.neatcode.tabgreater.core.data.db.BingxReopening
import com.neatcode.tabgreater.core.exchange.bingx.BingxCandleCache
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe

class RoomBingxCandleCache(private val dao: BingxCandleDao) : BingxCandleCache {
    override suspend fun retryAt(): Long = dao.retryAt() ?: 0L
    override suspend fun deferUntil(timestamp: Long) = dao.deferUntil(BingxCooldown(timestamp))

    override suspend fun reopenings(after: Long): Map<MarketKey, Long> =
        dao.reopenings(after).associate { MarketKey(it.market) to it.opensAt }

    override suspend fun saveReopening(key: MarketKey, at: Long) =
        dao.saveReopening(BingxReopening(key.value, at))

    override suspend fun read(key: MarketKey, timeframe: Timeframe): List<Candle> {
        require(key.exchange == ExchangeId.BINGX)
        return dao.latest(key.value, timeframe.id, BingxCandleCache.MAX_BARS).asReversed().map { it.toModel() }
    }

    override suspend fun write(key: MarketKey, timeframe: Timeframe, bars: List<Candle>) {
        require(key.exchange == ExchangeId.BINGX)
        dao.save(bars.takeLast(BingxCandleCache.MAX_BARS).map { it.toEntity(key, timeframe) })
    }
}
