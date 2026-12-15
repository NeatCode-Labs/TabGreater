package com.neatcode.tabgreater.core.exchange.kraken

import com.neatcode.tabgreater.core.exchange.CandlePage
import com.neatcode.tabgreater.core.exchange.ChartDownload
import com.neatcode.tabgreater.core.exchange.ohlc.CandleAggregator
import com.neatcode.tabgreater.core.exchange.ohlc.parseHistoricalCandles
import com.neatcode.tabgreater.core.model.Timeframe
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * One replaceable, private cache file for large minute histories. Only the requested member is
 * downloaded. Inflate small blocks straight to disk, verify size and CRC, then atomically replace
 * the last complete file. Never hold the whole CSV or millions of candles in the Android heap.
 * Access is serialized by KrakenHistory.
 */
internal class KrakenCandleCache(private val directory: File) {
    private val saved = File(directory, "history.dat")
    private val partial = File(directory, "history.part")

    private fun header(name: String, entry: KrakenMember): ByteArray =
        MessageDigest.getInstance("SHA-256").digest("$name:${entry.crc}:${entry.size}".toByteArray())

    fun contains(name: String, entry: KrakenMember): Boolean {
        // A process death bypasses finally. KrakenHistory holds its mutex for both lookups and
        // downloads, so a partial file here can only belong to an interrupted session.
        if (partial.isFile) partial.delete()
        if (!saved.isFile || saved.length() != entry.size + HEADER_BYTES.toLong()) return false
        return try {
            RandomAccessFile(saved, "r").use { file ->
                val key = ByteArray(HEADER_BYTES)
                file.readFully(key)
                key.contentEquals(header(name, entry))
            }
        } catch (_: IOException) {
            false // Android can evict an app's cache.
        }
    }

    /** [read] returns a precise portion of the raw DEFLATE payload, after its validated local header. */
    suspend fun store(
        name: String, entry: KrakenMember, transfer: ChartDownload,
        read: suspend (offset: Int, length: Int) -> ByteArray?,
    ): Boolean {
        val total = entry.compressed
        if (!transfer.confirm(total, entry.size)) return false
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create chart cache")
        if (directory.usableSpace < entry.size + RESERVE_BYTES) throw InsufficientChartSpace()
        val inflater = Inflater(true)
        val crc = CRC32()
        try {
            partial.outputStream().buffered(BLOCK).use { output ->
                output.write(header(name, entry))
                val buffer = ByteArray(BLOCK)
                var received = 0
                var written = 0
                transfer.progress(0, total)
                while (received < total) {
                    currentCoroutineContext().ensureActive()
                    val length = minOf(total - received, CHUNK)
                    val chunk = read(received, length) ?: return false
                    if (chunk.size != length || inflater.finished()) return false
                    inflater.setInput(chunk)
                    while (!inflater.needsInput() && !inflater.finished()) {
                        currentCoroutineContext().ensureActive()
                        val size = inflater.inflate(buffer)
                        if (size == 0 && !inflater.finished() && !inflater.needsInput()) return false
                        if (written + size > entry.size) return false
                        output.write(buffer, 0, size)
                        crc.update(buffer, 0, size)
                        written += size
                    }
                    received += length
                    transfer.progress(received, total)
                }
                if (!inflater.finished() || inflater.bytesRead != total.toLong() || written != entry.size ||
                    crc.value != entry.crc) return false
            }
            currentCoroutineContext().ensureActive()
            Files.move(partial.toPath(), saved.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return true
        } finally {
            inflater.end()
            if (partial.exists()) partial.delete()
        }
    }

    /**
     * Locate the requested time by bisecting the sorted CSV at line boundaries. Read at most
     * two 15-minute rows per requested 30-minute candle and one spare bucket at the left edge.
     */
    fun page(from: Timeframe, frame: Timeframe, end: Long, limit: Int, cutoff: Long): CandlePage =
        RandomAccessFile(saved, "r").use { file ->
            var low = HEADER_BYTES.toLong()
            var high = file.length()
            val probe = ByteArray(2 * MAX_LINE)
            while (high - low > BLOCK) {
                val mid = (low + high) / 2
                file.seek(mid)
                file.readFully(probe)
                val first = probe.indexOf(NEWLINE) + 1
                if (first == 0) return EMPTY
                val comma = (first until probe.size).firstOrNull { probe[it] == COMMA } ?: return EMPTY
                val at = String(probe, first, comma - first, Charsets.US_ASCII).toLongOrNull() ?: return EMPTY
                if (at !in 1..Long.MAX_VALUE / 1_000) return EMPTY
                if (at * 1000 < end) low = mid + first else high = mid + first
            }
            val wanted = limit.coerceIn(1, 1_000)
            val bytes = (wanted + 2) * (frame.millis / from.millis) * MAX_LINE
            val offset = (low - bytes).coerceAtLeast(HEADER_BYTES.toLong())
            file.seek(offset)
            val block = ByteArray((high - offset).toInt())
            file.readFully(block)
            val skip = if (offset == HEADER_BYTES.toLong()) 0 else block.indexOf(NEWLINE) + 1
            if (skip > MAX_LINE || skip == 0 && offset > HEADER_BYTES) return EMPTY
            val data = if (skip == 0) block else block.copyOfRange(skip, block.size)
            val rows = parseHistoricalCandles(data, from.millis, gate = false) ?: return EMPTY
            if (rows.isEmpty() || rows.last().openTime >= cutoff) return EMPTY
            val bars = if (from == frame) rows else CandleAggregator.aggregate(rows, from, frame)
            val last = bars.binarySearchBy(end) { it.openTime }.let { if (it < 0) -it - 1 else it }
            if (last == 0 || (offset > HEADER_BYTES && last <= wanted)) return EMPTY
            val start = (last - wanted).coerceAtLeast(0)
            CandlePage(bars.subList(start, last).toList(), canLoadOlder = start > 0)
        }

    private companion object {
        const val RESERVE_BYTES = 64L * 1024 * 1024
        const val HEADER_BYTES = 32
        const val BLOCK = 64 * 1024
        const val CHUNK = 3 * 1024 * 1024
        const val MAX_LINE = 256
        const val NEWLINE = 10.toByte()
        const val COMMA = 44.toByte()
        val EMPTY = CandlePage(emptyList(), canLoadOlder = false)
    }
}

class InsufficientChartSpace : IOException("Not enough space for the historical chart")
