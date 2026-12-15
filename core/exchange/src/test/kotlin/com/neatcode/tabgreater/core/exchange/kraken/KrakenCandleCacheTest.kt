package com.neatcode.tabgreater.core.exchange.kraken

import com.neatcode.tabgreater.core.exchange.ChartDownload
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.CRC32
import java.util.zip.Deflater

class KrakenCandleCacheTest {
    @get:Rule val folder = TemporaryFolder()

    private val name = "XBTUSD_15.csv"
    private val frame = Timeframe.M15
    private val first = 1_577_836_800_000L
    private fun at(i: Int) = first + i * frame.millis
    private val text by lazy {
        buildString {
            repeat(32_000) { i ->
                append("${at(i) / 1000},${i + 1},${i + 4},${i + 1},${i + 2},0.25,4\n")
            }
        }.toByteArray()
    }
    private val data by lazy {
        val deflater = Deflater(Deflater.BEST_SPEED, true)
        try {
            deflater.setInput(text)
            deflater.finish()
            val out = ByteArray(text.size)
            out.copyOf(deflater.deflate(out))
        } finally { deflater.end() }
    }
    private val entry by lazy { KrakenMember(0, data.size, text.size, CRC32().apply { update(text) }.value) }

    private class TestDownload(val permitted: Boolean = true) : ChartDownload {
        val requested = mutableListOf<Pair<Int, Int>>()
        val progress = mutableListOf<Int>()
        override suspend fun confirm(networkBytes: Int, cacheBytes: Int): Boolean {
            requested += networkBytes to cacheBytes
            return permitted
        }
        override fun progress(received: Int, total: Int) {
            assertTrue(received in 0..total)
            progress += received
        }
    }

    @Test fun bisectingVariableLengthLinesPreservesBothEndsAndEverySeam() = runTest {
        val cache = KrakenCandleCache(folder.root)
        val transfer = TestDownload()
        assertTrue(cache.store(name, entry, transfer) { offset, count -> data.copyOfRange(offset, offset + count) })
        assertEquals(listOf(data.size to text.size), transfer.requested)
        assertEquals(listOf(0, data.size), transfer.progress)
        assertTrue(KrakenCandleCache(folder.root).contains(name, entry))
        assertFalse(cache.contains("OTHER_15.csv", entry))
        assertFalse(cache.contains(name, entry.copy(crc = 17)))
        for (i in listOf(0, 1, 200, 999, 1000, 1001, 3891, 11111, 21987, 31000, 32000)) {
            val page = cache.page(frame, frame, at(i), 1000, at(32_000))
            assertEquals((maxOf(0, i - 1000) until i).map(::at), page.candles.map { it.openTime })
            assertEquals(i > 1000, page.canLoadOlder)
        }
        val halfHour = cache.page(frame, Timeframe.M30, at(20_000), 500, at(32_000))
        assertEquals(500, halfHour.candles.size)
        assertEquals(at(19_000), halfHour.candles.first().openTime)
        assertEquals(20_001.0, halfHour.candles.last().close, 0.0)
        assertTrue(halfHour.candles.all { it.closed && it.volume == 0.5 })
    }

    @Test fun processRestartDiscardsOnlyAnInterruptedDownload() = runTest {
        val cache = KrakenCandleCache(folder.root)
        assertTrue(cache.store(name, entry, TestDownload()) { _, _ -> data })
        val unfinished = folder.root.resolve("history.part").apply { writeBytes(data.take(120).toByteArray()) }
        val unrelated = folder.root.resolve("other.part").apply { writeText("keep") }
        val reopened = KrakenCandleCache(folder.root)
        assertTrue(reopened.contains(name, entry))
        assertFalse(unfinished.exists())
        assertEquals("keep", unrelated.readText())
        assertEquals(at(100), reopened.page(frame, frame, at(101), 1, at(32_000)).candles.single().openTime)
    }

    @Test fun refusalCancellationAndBadChecksumsCannotReplaceTheLastGoodFile() = runTest {
        val cache = KrakenCandleCache(folder.root)
        assertFalse(cache.store(name, entry, TestDownload(false)) { _, _ -> error("download attempted without approval") })
        assertTrue(folder.root.listFiles().orEmpty().isEmpty())
        assertTrue(cache.store(name, entry, TestDownload()) { _, _ -> data })
        val second = "ETHUSD_15.csv"
        val interrupted = runCatching {
            cache.store(second, entry, TestDownload()) { _, _ -> throw CancellationException() }
        }
        assertTrue(interrupted.exceptionOrNull() is CancellationException)
        assertFalse(cache.store(second, entry.copy(crc = 17), TestDownload()) { _, _ -> data })
        assertFalse(cache.store(second, entry.copy(size = 1000), TestDownload()) { _, _ -> data })
        assertFalse(cache.store(second, entry, TestDownload()) { _, _ -> data.copyOf(1000) })
        assertFalse(cache.contains(second, entry))
        assertTrue(cache.contains(name, entry))
        assertEquals(1, folder.root.listFiles().orEmpty().size)
    }
}
