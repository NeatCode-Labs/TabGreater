package com.neatcode.tabgreater.feature.chart

import com.neatcode.tabgreater.core.model.Candle
import com.neatcode.tabgreater.core.exchange.CandlePage
import com.neatcode.tabgreater.core.model.MarketKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartProtocolTest {

    private val json = ChartProtocol.json

    @Test
    fun `parses a getBars request, ignoring keys the JS side added`() {
        val raw = """
            {"id":"r7","action":"getBars","payload":{
              "exchange":"gate","ticker":"BTC/EUR","instId":"BTC_EUR",
              "type":"forward","timestamp":1750000000000,"span":1,"unit":"hour","limit":300,
              "somethingNew":true}}
        """.trimIndent()

        val req = ChartProtocol.parseRequest(raw)!!
        assertEquals("r7", req.id)
        assertEquals(ChartProtocol.ACTION_GET_BARS, req.action)

        val payload = json.decodeFromJsonElement(GetBarsReq.serializer(), req.payload)
        assertEquals("gate", payload.exchange)
        assertEquals("BTC/EUR", payload.ticker)
        assertEquals("BTC_EUR", payload.instId)
        assertEquals("forward", payload.type)
        assertEquals(1_750_000_000_000L, payload.timestamp)
        assertEquals(1, payload.span)
        assertEquals("hour", payload.unit)
        assertEquals(300, payload.limit)
    }

    @Test
    fun `an init request has a null timestamp and no id-less field is required`() {
        val raw = """
            {"id":"r1","action":"getBars","payload":{
              "exchange":"binance","ticker":"BTC/USDT","type":"init","timestamp":null,
              "span":1,"unit":"day","limit":500}}
        """.trimIndent()
        val payload = json.decodeFromJsonElement(GetBarsReq.serializer(), ChartProtocol.parseRequest(raw)!!.payload)
        assertNull(payload.timestamp)
        assertEquals("", payload.instId)
    }

    @Test
    fun `a message without an id parses as fire-and-forget`() {
        val req = ChartProtocol.parseRequest("""{"action":"ready","payload":{}}""")!!
        assertNull(req.id)
        assertEquals(ChartProtocol.ACTION_READY, req.action)
    }

    @Test
    fun `a log message carries kind and text`() {
        val req = ChartProtocol.parseRequest("""{"action":"log","payload":{"kind":"warn","text":"boom","x":1}}""")!!
        val payload = json.decodeFromJsonElement(LogPayload.serializer(), req.payload)
        assertEquals("warn", payload.kind)
        assertEquals("boom", payload.text)
    }

    @Test
    fun `garbage and unexpected shapes parse to null instead of throwing`() {
        assertNull(ChartProtocol.parseRequest("not json"))
        assertNull(ChartProtocol.parseRequest("[]"))
        assertNull(ChartProtocol.parseRequest("""{"payload":{}}"""))
    }

    @Test
    fun `a reply serialises with klinecharts field names`() {
        val bar = Candle(openTime = 1_700_000_000_000L, open = 1.0, high = 2.0, low = 0.5, close = 1.5, volume = 42.0)
        val encoded = json.encodeToString(GetBarsRes.serializer(), GetBarsRes(listOf(bar.toChartBar()), true))
        assertEquals(
            """{"bars":[{"timestamp":1700000000000,"open":1.0,"high":2.0,"low":0.5,"close":1.5,"volume":42.0}],""" +
                """"hasMoreOlder":true,"earlierEnd":null}""",
            encoded,
        )
    }

    @Test
    fun `a sparse response pages until the cursor stops advancing`() {
        fun candle(at: Long) = Candle(at, 1.0, 2.0, 0.5, 1.5, 42.0)
        val seam = CandlePage(listOf(4L, 2L, 1L, 2L, 3L, 5L, 0L).map(::candle))
        val older = ChartProtocol.historyPage(seam, endTime = 4L)
        assertEquals(listOf(1L, 2L, 3L), older.bars.map { it.timestamp })
        assertTrue(older.hasMoreOlder)
        assertTrue(ChartProtocol.historyPage(seam, endTime = 2L).hasMoreOlder)
        assertFalse(ChartProtocol.historyPage(seam, endTime = 1L).hasMoreOlder)
        assertFalse(ChartProtocol.historyPage(CandlePage(emptyList()), endTime = null).hasMoreOlder)
        val last = ChartProtocol.historyPage(seam.copy(canLoadOlder = false), endTime = null)
        assertEquals(5, last.bars.size)
        assertFalse(last.hasMoreOlder)
        val separated = CandlePage(emptyList(), canLoadOlder = false, earlierEnd = 3L)
        assertEquals(3L, ChartProtocol.historyPage(separated, endTime = 4L).earlierEnd)
        assertEquals(3L, ChartProtocol.historyPage(separated, endTime = 3L).earlierEnd)
        assertNull(ChartProtocol.historyPage(separated, endTime = 2L).earlierEnd)
        assertNull(ChartProtocol.historyPage(separated, endTime = null).earlierEnd)
        assertNull(ChartProtocol.historyPage(seam.copy(earlierEnd = 2L), endTime = 4L).earlierEnd)
    }

    @Test
    fun `only forward paging bounds the request`() {
        assertEquals(123L, ChartProtocol.endTimeFor("forward", 123L))
        assertNull(ChartProtocol.endTimeFor("init", null))
        assertNull(ChartProtocol.endTimeFor("backward", 123L))
        assertNull(ChartProtocol.endTimeFor("update", 123L))
    }

    @Test
    fun `exchange and ticker rebuild the canonical key`() {
        assertEquals(MarketKey("gate:BTC/EUR"), ChartProtocol.marketKeyOf("gate", "BTC/EUR"))
        assertNull(ChartProtocol.marketKeyOf("kraken", "BTC/EUR"))
        assertNull(ChartProtocol.marketKeyOf("nasdaq", "BTC/EUR"))
        assertNull(ChartProtocol.marketKeyOf("gate", "BTC"))
        assertNull(ChartProtocol.marketKeyOf("", ""))
    }
}
