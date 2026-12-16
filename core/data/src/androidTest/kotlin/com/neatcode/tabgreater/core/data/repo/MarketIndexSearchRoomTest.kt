package com.neatcode.tabgreater.core.data.repo

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.neatcode.tabgreater.core.data.db.TabGreaterDatabase
import com.neatcode.tabgreater.core.data.popular.CachedPopularPairs
import com.neatcode.tabgreater.core.data.popular.MarketIndexAdapter
import com.neatcode.tabgreater.core.data.popular.PopularPairsCache
import com.neatcode.tabgreater.core.data.popular.PopularPairsRepository
import com.neatcode.tabgreater.core.exchange.ExchangeAdapter
import com.neatcode.tabgreater.core.exchange.ExchangeRegistry
import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketIndex
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Ticker
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarketIndexSearchRoomTest {
    @Test
    fun spotPerpetualAndIndexAliasesKeepDistinctKeysThroughRoom() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, TabGreaterDatabase::class.java,
        ).build()
        try {
            val indices = MarketIndexAdapter(PopularPairsRepository(object : PopularPairsCache {
                override suspend fun read(): CachedPopularPairs? = null
                override suspend fun write(ranking: CachedPopularPairs) = Unit
            }, source = { error("Searching the local catalogue must not fetch a ranking") }))
            val repository = RoomMarketRepository(db.marketDao(), ExchangeRegistry(listOf(TestBinance(), indices)))
            repository.refreshAll(force = true)
            val btc = MarketKey("binance:BTC/USDT")
            val perp = MarketKey("binance:PERP_BTC/USDT")
            val aliases = listOf("BTCUSDT.P", "btc/usdt.p", " btc PERP ", "BTCUSDT PERPETUAL", "BTC / USDT .p")
            for (query in aliases) {
                assertEquals(query, listOf(perp), repository.searchPage(query).map { it.key })
                assertTrue(repository.searchPage(query, instrumentKind = InstrumentKind.SPOT).isEmpty())
            }
            assertEquals(listOf(btc, perp), repository.searchPage("BTC/USDT").map { it.key })
            assertEquals(listOf(perp), repository.searchPage("BTC/USDT", limit = 1, offset = 1).map { it.key })
            assertEquals(listOf(btc), repository.searchPage("BTCUSDT", instrumentKind = InstrumentKind.SPOT).map { it.key })
            assertEquals("BTC/USDT.P", repository.getMarket(perp)?.displayName)
            assertEquals(btc, repository.getMarket(btc)?.key)
            assertEquals(MarketKey("binance:PERP_BTCDOM/USDT"), repository.searchPage("BTCDOMUSDT.P").single().key)
            assertEquals(MarketIndex.BTC_D.key, repository.searchPage("btc.d").single().key)
            assertTrue(repository.searchPage("BTC.D", exchange = ExchangeId.BINANCE).isEmpty())
            assertEquals(8, repository.searchPage("", instrumentKind = InstrumentKind.INDEX).size)
            for (index in MarketIndex.entries) {
                assertEquals(index.key, repository.searchPage(index.symbol).first().key)
                assertEquals(index.key, repository.getMarket(index.key)?.key)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun dollarIndexSearchMatchesTheDisplayedContractWithoutMatchingAnUnrelatedSpotToken() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, TabGreaterDatabase::class.java,
        ).build()
        try {
            val contract = MarketKey("bingx:PERP_DXY/USDT")
            val spot = MarketKey("binance:DXY/USDT")
            val bingx = object : TestBinance() {
                override val id = ExchangeId.BINGX
                override suspend fun listMarkets() = listOf(
                    Market(contract, "NCSIDXY2USD-USDT", 2, underlying = "DXY",
                        instrumentKind = InstrumentKind.PERPETUAL, displayName = "DXY/USDT.P",
                        description = "US Dollar Index · Perpetual contract"),
                )
            }
            val spotSource = object : TestBinance() {
                override suspend fun listMarkets() = listOf(Market(spot, "DXYUSDT", 2))
            }
            val repository = RoomMarketRepository(db.marketDao(), ExchangeRegistry(listOf(spotSource, bingx)))
            repository.refreshAll(force = true)
            for (query in listOf("DXYUSDT.P", "dxy/usdt.p", "DXY PERP", "US Dollar Index")) {
                assertEquals(query, listOf(contract), repository.searchPage(query).map { it.key })
            }
            for (query in listOf("DXY", "DXYUSDT", "DXY/USDT")) {
                assertEquals(query, contract, repository.searchPage(query, exchange = ExchangeId.BINGX).single().key)
                assertEquals(query, spot, repository.searchPage(query, instrumentKind = InstrumentKind.SPOT).single().key)
                assertTrue(repository.searchPage(query, instrumentKind = InstrumentKind.INDEX).isEmpty())
            }
        } finally {
            db.close()
        }
    }

    private open class TestBinance : ExchangeAdapter {
        override val id = ExchangeId.BINANCE
        override val nativeTimeframes = setOf(Timeframe.M1)
        override suspend fun listMarkets(): List<Market> = listOf(
            Market(MarketKey("binance:BTC/USDT"), "BTCUSDT", 2),
            Market(MarketKey("binance:BTC/DAI"), "BTCDAI", 2),
            Market(MarketKey("binance:PERP_BTC/USDT"), "BTCUSDT", 2,
                underlying = "BTC", instrumentKind = InstrumentKind.PERPETUAL, displayName = "BTC/USDT.P"),
            Market(MarketKey("binance:PERP_BTCDOM/USDT"), "BTCDOMUSDT", 2,
                underlying = "BTCDOM", instrumentKind = InstrumentKind.PERPETUAL, displayName = "BTCDOM/USDT.P"),
        )
        override suspend fun fetchTickers(markets: List<Market>): List<Ticker> = emptyList()
        override suspend fun fetchOHLCV(market: Market, timeframe: Timeframe, endTime: Long?, limit: Int) = emptyList<Candle>()
        override fun watchTickers(markets: List<Market>) = emptyFlow<Ticker>()
        override fun watchKlines(market: Market, timeframe: Timeframe) = emptyFlow<Candle>()
    }
}
