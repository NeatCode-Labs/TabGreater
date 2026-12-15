package com.neatcode.tabgreater.core.exchange.kraken

import com.neatcode.tabgreater.core.exchange.ExchangeHttpException
import com.neatcode.tabgreater.core.model.Market
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/** The real file is split at 2,000 MiB. Only a suffix and two small ranges exist in this fixture. */
class KrakenHistoryTest {
    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val market = Market(MarketKey("kraken:BTC/USD"), "XXBTZUSD", 2)
    private lateinit var archive: KrakenHistory

    @Before fun start() {
        server.start()
        archive = KrakenHistory(client, server.url("/").toString())
    }

    @After fun close() {
        server.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    @Test fun splitZipOnlyReadsDirectoryAndRequestedMemberAndReusesBoth() = runTest {
        val member = fixture()
        val end = DAY1 + 4 * DAY
        val latest = archive.before(market, Timeframe.D1, end, 2)
        assertEquals(listOf(DAY1 + 2 * DAY, DAY1 + 3 * DAY), latest.candles.map { it.openTime })
        assertTrue(latest.canLoadOlder)
        assertEquals(2.5, latest.candles.last().volume, 0.0)
        val earlier = archive.before(market, Timeframe.D1, latest.candles.first().openTime, 2)
        assertEquals(listOf(DAY1, DAY1 + DAY), earlier.candles.map { it.openTime })
        assertFalse(earlier.canLoadOlder)
        val month = archive.before(market, Timeframe.MN1, DAY1 + 31 * DAY, 500)
        assertEquals(DAY1, month.candles.single().openTime)
        assertEquals(12.5, month.candles.single().volume, 0.0)
        assertTrue(archive.before(market, Timeframe.H4, end, 2).candles.isEmpty())
        assertEquals(3, server.requestCount)
        for ((part, range) in listOf(4 to "-$TAIL", 3 to "${PART - PREFIX}-${PART - 1}",
                4 to "0-${member.size - PREFIX - 1}")) {
            val request = server.takeRequest()
            assertEquals("/Kraken_OHLCVT_Full.zip.part0$part", request.url.encodedPath)
            assertEquals("bytes=$range", request.headers["Range"])
            assertEquals("identity", request.headers["Accept-Encoding"])
        }
    }

    @Test fun coverageUsesTheManifestAndKeepsDisconnectedPeriodsApart() = runTest {
        fixture()
        val february = DAY1 + 31 * DAY
        val page = archive.before(market, Timeframe.D1, february + 3 * DAY, 1000)
        assertFalse(page.canLoadOlder)
        assertTrue(page.candles.isEmpty())
        assertEquals(february, page.earlierEnd)
        assertEquals(1, server.requestCount)
        val old = archive.before(market, Timeframe.D1, february, 1000)
        assertNull(old.earlierEnd)
        assertEquals(5, old.candles.size)
    }

    @Test fun wrongSchemaDoesNotFetchAnyPriceBytes() = runTest {
        fixture(schema = 2)
        assertTrue(archive.before(market, Timeframe.D1, DAY1 + DAY, 500).candles.isEmpty())
        assertEquals(1, server.requestCount)
    }

    @Test fun crcMismatchCannotBecomeAnEmptyPeriodWithSomeSurvivingRows() = runTest {
        fixture(corrupt = true)
        val page = archive.before(market, Timeframe.D1, DAY1 + DAY, 500)
        assertTrue(page.candles.isEmpty() && !page.canLoadOlder)
    }

    @Test fun rangeMustBeExactAndAnIgnoredRangeIsNotDownloaded() = runTest {
        for (code in listOf(200, 206, 416, 404)) {
            server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Range", "bytes 0-127/128")
                .body("unsupported").build())
            assertTrue(archive.before(market, Timeframe.D1, DAY1 + DAY, 500).candles.isEmpty())
        }
        assertEquals(4, server.requestCount)
    }

    @Test fun rateLimitSuspendsOnlyTheArchiveHost() = runTest {
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "30").build())
        repeat(2) {
            val error = runCatching { archive.before(market, Timeframe.D1, DAY1 + DAY, 500) }.exceptionOrNull()
            assertEquals(429, (error as ExchangeHttpException).code)
        }
        assertEquals(1, server.requestCount)
    }

    private fun fixture(schema: Int = 1, corrupt: Boolean = false): ByteArray {
        val meta = Entry("MANIFEST.json", """{"product":"ohlcvt","schema_version":$schema,"has_header":false,
            "columns":["timestamp","open","high","low","close","volume","trades"],"coverage":{"start":"2025-01-01","end":"2025-01-31"}}""")
        val prices = Entry("XBTUSD_1440.csv", (0..4).joinToString("\n") { n ->
            "${(DAY1 + n * DAY) / 1000},1,5,1,3,2.5,7"
        })
        val tail = ByteBuffer.allocate(TAIL).order(ByteOrder.LITTLE_ENDIAN)
        val end = TAIL - 98
        val cd = end - prices.recordSize - meta.recordSize
        val start = 4 * PART + PREFIX * 3
        val manifest = cd - meta.bytes.size
        tail.position(manifest)
        tail.put(meta.bytes)
        prices.central(tail, 4 * PART - PREFIX)
        meta.central(tail, start + manifest)
        tail.putInt(end, 0x06064b50).putLong(end + 40, (end - cd).toLong()).putLong(end + 48, start + cd)
        tail.putInt(end + 56, 0x07064b50).putLong(end + 64, start + end).putInt(end + 76, 0x06054b50)
        val bytes = prices.bytes
        if (corrupt) bytes[14] = (bytes[14].toInt() xor 1).toByte()
        val length = (PREFIX * 3 + TAIL).toLong()
        respond(tail.array(), PREFIX * 3L, length)
        respond(bytes.copyOfRange(0, PREFIX), PART - PREFIX, PART)
        respond(bytes.copyOfRange(PREFIX, bytes.size), 0L, length)
        return bytes
    }

    private fun respond(bytes: ByteArray, start: Long, length: Long) {
        server.enqueue(MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes $start-${start + bytes.size - 1}/$length")
            .body(Buffer().write(bytes)).build())
    }

    private class Entry(val name: String, data: String) {
        private val plain = data.toByteArray()
        private val crc = CRC32().apply { update(plain) }.value.toInt()
        private val compressed = Deflater(Deflater.DEFAULT_COMPRESSION, true).run {
            try {
                setInput(plain)
                finish()
                val output = ByteArray(plain.size + 256)
                output.copyOf(deflate(output))
            } finally { end() }
        }
        val recordSize = 46 + name.length + 12
        val bytes: ByteArray = ByteBuffer.allocate(30 + name.length + 20 + compressed.size)
            .order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0, 0x04034b50).putShort(4, 45).putShort(8, 8).putInt(14, crc)
                putInt(18, -1).putInt(22, -1).putShort(26, name.length.toShort()).putShort(28, 20)
                position(30)
                put(name.toByteArray()).putShort(1).putShort(16).putLong(plain.size.toLong())
                    .putLong(compressed.size.toLong()).put(compressed)
            }.array()

        fun central(tail: ByteBuffer, offset: Long) {
            val pos = tail.position()
            tail.putInt(pos, 0x02014b50).putInt(pos + 16, crc).putInt(pos + 20, compressed.size)
                .putInt(pos + 24, plain.size).putShort(pos + 28, name.length.toShort())
                .putShort(pos + 30, 12).putInt(pos + 42, -1)
            tail.position(pos + 46)
            tail.put(name.toByteArray()).putInt(0x00080001).putLong(offset)
        }
    }

    private companion object {
        const val PART = 2_097_152_000L
        const val TAIL = 1_048_576
        const val PREFIX = 62
        const val DAY1 = 1_735_689_600_000L
        const val DAY = 86_400_000L
    }
}
