package com.neatcode.tabgreater.ui.search

import com.neatcode.tabgreater.core.exchange.reference.Reference
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.InstrumentKind
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketHours
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.TradFiGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TradFiTest {

    private val gateAapl = Market(
        key = MarketKey("gate:PERP_AAPL/USDT"),
        nativeSymbol = "AAPL_USDT",
        pricePrecision = 2,
        instrumentKind = InstrumentKind.PERPETUAL,
        displayName = "AAPL/USDT.P",
        underlying = "AAPL",
        tradingSchedule = MarketHours.TRADFI_SESSION,
        tradFiGroup = TradFiGroup.STOCKS,
    )
    private val binanceTsla = Market(
        key = MarketKey("binance:PERP_TSLA/USDT"),
        nativeSymbol = "TSLAUSDT",
        pricePrecision = 2,
        instrumentKind = InstrumentKind.PERPETUAL,
        displayName = "TSLA/USDT.P",
        underlying = "TSLA",
        tradingSchedule = MarketHours.TRADFI_SESSION,
        tradFiGroup = TradFiGroup.STOCKS,
    )
    private val hlNvda = Market(
        key = MarketKey("hyperliquid:HIP3_XYZ_NVDA/USD"),
        nativeSymbol = "xyz:NVDA",
        pricePrecision = 2,
        instrumentKind = InstrumentKind.PERPETUAL,
        displayName = "NVDA",
        underlying = "NVDA",
        tradingSchedule = MarketHours.TRADFI_SESSION,
        tradFiGroup = TradFiGroup.STOCKS,
    )
    private val hlAnth = Market(
        key = MarketKey("hyperliquid:HIP3_XYZ_ANTH/USD"),
        nativeSymbol = "xyz:ANTH",
        pricePrecision = 2,
        instrumentKind = InstrumentKind.PERPETUAL,
        displayName = "ANTH",
        underlying = "ANTH",
        tradingSchedule = MarketHours.TRADFI_SESSION,
        tradFiGroup = TradFiGroup.STOCKS,
    )
    private val gateSpy = Market(
        key = MarketKey("gate:PERP_SPY/USDT"),
        nativeSymbol = "SPY_USDT",
        pricePrecision = 2,
        instrumentKind = InstrumentKind.PERPETUAL,
        displayName = "SPY/USDT.P",
        underlying = "SPY",
        tradingSchedule = MarketHours.TRADFI_SESSION,
        tradFiGroup = TradFiGroup.ETFS,
    )
    private val gateUs30 = Market(
        key = MarketKey("gate:PERP_US30/USDT"),
        nativeSymbol = "US30_USDT",
        pricePrecision = 1,
        instrumentKind = InstrumentKind.PERPETUAL,
        displayName = "US30/USDT.P",
        underlying = "US30",
        tradingSchedule = MarketHours.TRADFI_SESSION,
        tradFiGroup = TradFiGroup.INDICES,
    )
    private val explicitGold = Market(
        key = MarketKey("binance:PERP_XAU/USDT"),
        nativeSymbol = "XAUUSDT",
        pricePrecision = 2,
        instrumentKind = InstrumentKind.PERPETUAL,
        displayName = "XAU/USDT.P",
        underlying = "XAU",
    )
    private val inactiveStock = gateAapl.copy(key = MarketKey("gate:PERP_MSFT/USDT"), active = false)
    private val cryptoPerp = Market(
        key = MarketKey("gate:PERP_BTC/USDT"),
        nativeSymbol = "BTC_USDT",
        pricePrecision = 1,
        instrumentKind = InstrumentKind.PERPETUAL,
        tradFiGroup = null,
    )

    @Test
    fun `dynamic TradFi discovery combines explicit archives and classified markets across venues`() {
        val dynamic = listOf(gateAapl, binanceTsla, hlNvda, hlAnth, gateSpy, gateUs30, inactiveStock, cryptoPerp)
        val explicit = mapOf(explicitGold.key to explicitGold)

        val all = TradFi.discover(TradFiGroup.ALL, null, null, "", explicit, dynamic)
        assertEquals(
            setOf(
                explicitGold.key, gateAapl.key, binanceTsla.key, hlNvda.key,
                hlAnth.key, gateSpy.key, gateUs30.key,
            ),
            all.map { it.key }.toSet(),
        )
        assertFalse(all.any { it.key == inactiveStock.key || it.key == cryptoPerp.key })

        val stocks = TradFi.discover(TradFiGroup.STOCKS, null, null, "", explicit, dynamic)
        assertEquals(setOf(gateAapl.key, binanceTsla.key, hlNvda.key, hlAnth.key), stocks.map { it.key }.toSet())

        val etfs = TradFi.discover(TradFiGroup.ETFS, ExchangeId.GATE, null, "", explicit, dynamic)
        assertEquals(listOf(gateSpy.key), etfs.map { it.key })
    }

    @Test
    fun `search aliases find dynamically discovered TradFi stocks, indices and commodities`() {
        val dynamic = listOf(gateAapl, binanceTsla, hlNvda, hlAnth, gateSpy, gateUs30)
        val explicit = mapOf(explicitGold.key to explicitGold)

        assertEquals(listOf(gateAapl.key), TradFi.discover(TradFiGroup.ALL, null, null, "Apple", explicit, dynamic).map { it.key })
        assertEquals(listOf(binanceTsla.key), TradFi.discover(TradFiGroup.ALL, null, null, "Tesla", explicit, dynamic).map { it.key })
        assertEquals(listOf(hlNvda.key), TradFi.discover(TradFiGroup.ALL, null, null, "Nvidia", explicit, dynamic).map { it.key })
        assertEquals(listOf(hlAnth.key), TradFi.discover(TradFiGroup.ALL, null, null, "Anthropic", explicit, dynamic).map { it.key })
        assertEquals(listOf(gateUs30.key), TradFi.discover(TradFiGroup.ALL, null, null, "Dow Jones", explicit, dynamic).map { it.key })
        assertEquals(listOf(explicitGold.key), TradFi.discover(TradFiGroup.ALL, null, null, "Gold", explicit, dynamic).map { it.key })
        assertTrue(TradFi.discover(TradFiGroup.STOCKS, ExchangeId.BINANCE, null, "Tesla", explicit, dynamic).single().key == binanceTsla.key)
    }

    @Test
    fun `Gate Futures FX and oil contracts map to official ECB and EIA archives`() {
        assertEquals(Reference.Fx("EUR", "USD"), TradFi.entry(MarketKey("gate:PERP_EURUSD/USDT"))?.reference)
        assertEquals(Reference.Fx("GBP", "USD"), TradFi.entry(MarketKey("gate:PERP_GBPUSD/USDT"))?.reference)
        assertEquals(Reference.Fx("USD", "BRL"), TradFi.entry(MarketKey("gate:PERP_USDBRL/USDT"))?.reference)
        assertEquals(Reference.Weekly(Reference.Energy.WTI), TradFi.entry(MarketKey("gate:PERP_CL/USDT"))?.reference)
        assertEquals(Reference.Weekly(Reference.Energy.BRENT), TradFi.entry(MarketKey("gate:PERP_BZ/USDT"))?.reference)
        assertEquals(TradFiGroup.COMMODITIES, TradFi.entry(MarketKey("gate:PERP_XAU/USDT"))?.group)
        assertEquals(TradFiGroup.COMMODITIES, TradFi.entry(MarketKey("gate:PERP_NG/USDT"))?.group)
    }
}
