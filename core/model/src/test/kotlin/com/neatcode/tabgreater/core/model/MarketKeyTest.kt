package com.neatcode.tabgreater.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MarketKeyTest {

    @Test
    fun `of builds the canonical form and upper cases the pair`() {
        val key = MarketKey.of(ExchangeId.GATE, "btc", "eur")
        assertEquals("gate:BTC/EUR", key.value)
        assertEquals(ExchangeId.GATE, key.exchange)
        assertEquals("BTC", key.base)
        assertEquals("EUR", key.quote)
        assertEquals("BTC/EUR", key.pair)
    }

    @Test
    fun `parseOrNull rejects malformed keys`() {
        assertNull(MarketKey.parseOrNull(""))
        assertNull(MarketKey.parseOrNull("binance"))
        assertNull(MarketKey.parseOrNull("binance:BTCEUR"))
        assertNull(MarketKey.parseOrNull("binance:/EUR"))
        assertNull(MarketKey.parseOrNull("binance:BTC/"))
        assertNull(MarketKey.parseOrNull(":BTC/EUR"))
        assertNull(MarketKey.parseOrNull("binance:BTC/EUR/USD"))
        assertNull(MarketKey.parseOrNull("binance:BTC:PERP/EUR"))
        assertNull(MarketKey.parseOrNull("binance:BTC/EUR:1"))
        assertNull(MarketKey.parseOrNull("binance:btc/EUR"))
        assertNull(MarketKey.parseOrNull("binance:BTC/eur"))
        assertNull(MarketKey.parseOrNull("binance:BTC /EUR"))
        assertNull(MarketKey.parseOrNull("binance:BTC/EUR\n"))
        assertNotNull(MarketKey.parseOrNull("binance:BTC/EUR"))
        assertNotNull(MarketKey.parseOrNull("gate:PERP_AAPL/USDT"))
        assertEquals("AAPL/USDT.P", MarketKey("gate:PERP_AAPL/USDT").fallbackLabel)
    }

    /**
     * Keys of exchanges that were dropped from the build stay in the database and in exported
     * backups. They must parse to `null` so the rows are skipped instead of crashing a flow.
     */
    @Test
    fun `parseOrNull rejects exchanges that are no longer supported`() {
        for (retired in listOf("coinbase", "bitstamp", "kraken", "kucoin", "mexc", "bingx")) {
            assertNull(ExchangeId.fromIdOrNull(retired))
            assertNull(MarketKey.parseOrNull("$retired:BTC/USD"))
            assertFalse(ExchangeId.entries.any { it.id == retired })
        }
    }

    @Test
    fun `of uses Locale ROOT under Turkish locale`() {
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            val key = MarketKey.of(ExchangeId.BINANCE, "inj", "usdt")
            assertEquals("binance:INJ/USDT", key.value)
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }

    @Test
    fun `the constructor rejects what parseOrNull rejects`() {
        assertThrows(IllegalArgumentException::class.java) { MarketKey("coinbase:BTC/USD") }
        assertThrows(IllegalArgumentException::class.java) { MarketKey("binance:BTCEUR") }
    }

    @Test
    fun `fromId throws for an unknown exchange id`() {
        assertThrows(IllegalArgumentException::class.java) { ExchangeId.fromId("coinbase") }
        assertEquals(ExchangeId.GATE, ExchangeId.fromId("gate"))
    }
}
