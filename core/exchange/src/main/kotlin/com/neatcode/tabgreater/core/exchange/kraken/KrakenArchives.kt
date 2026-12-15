package com.neatcode.tabgreater.core.exchange.kraken

import com.neatcode.tabgreater.core.exchange.ohlc.ArchiveClient
import com.neatcode.tabgreater.core.model.ExchangeId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

internal data class KrakenMember(val offset: Long, val compressed: Int, val size: Int, val crc: Long) {
    val small get() = compressed <= 3 * 1024 * 1024 - 512 && size <= 9 * 1024 * 1024
}

internal data class KrakenEdition(
    val start: Long,
    val cutoff: Long,
    val members: Map<String, KrakenMember>,
    val url: String?,
    val readAt: Long,
)

/** A split ZIP64 holds the full history. Smaller quarterly ZIPs contain the same CSV format. */
internal class KrakenArchives(client: OkHttpClient, base: String) {
    private val files = ArchiveClient(ExchangeId.KRAKEN, client)
    private val prefix = "${base.trimEnd('/')}/Kraken_OHLCVT_"
    private var latest: KrakenEdition? = null
    private var quarter: KrakenEdition? = null

    suspend fun full(): KrakenEdition? {
        val now = System.currentTimeMillis()
        latest?.takeIf { now - it.readAt in 0 until DAY }?.let { return it }
        for (number in FIRST_TAIL..LAST_PART) {
            val tail = files.read(part(number), TAIL, "-$TAIL") ?: return null
            val edition = parseDirectory(tail, number, null, now)
            if (edition == null) {
                if (ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN).getInt(tail.size - 22) == 0x06054b50) return null
                continue
            }
            latest = edition
            quarter = null
            return edition
        }
        return null
    }

    /** The publisher offers individual quarters from 2026. A missing quarter falls back to the full file. */
    suspend fun quarterBefore(end: Long): KrakenEdition? {
        val date = Instant.ofEpochMilli(end - 1).atZone(ZoneOffset.UTC).toLocalDate()
        if (date.year < 2026) return null
        quarter?.takeIf { end > it.start && end <= it.cutoff }?.let { return it }
        val q = 1 + (date.monthValue - 1) / 3
        val url = "$prefix${date.year}Q$q.zip"
        val tail = files.read(url, TAIL, "-$TAIL") ?: return null
        val edition = parseDirectory(tail, 0, url, System.currentTimeMillis()) ?: return null
        val start = LocalDate.of(date.year, q * 3 - 2, 1)
        if (start.utc() != edition.start || start.plusMonths(3).utc() != edition.cutoff) return null
        quarter = edition
        return edition
    }

    private fun part(index: Int) = "${prefix}Full.zip.part${index.toString().padStart(2, '0')}"

    private suspend fun range(edition: KrakenEdition, start: Long, size: Int): ByteArray? {
        edition.url?.let { return files.read(it, size, "$start-${start + size - 1}") }
        val offset = start % PART_BYTES
        val number = (start / PART_BYTES).toInt()
        val count = minOf(size.toLong(), PART_BYTES - offset).toInt()
        val first = files.read(part(number), count, "$offset-${offset + count - 1}") ?: return null
        if (count == size) return first
        if (number >= LAST_PART) return null
        return first + (files.read(part(number + 1), size - count, "0-${size - count - 1}") ?: return null)
    }

    suspend fun small(edition: KrakenEdition, name: String, entry: KrakenMember): ByteArray? {
        require(entry.small)
        val data = range(edition, entry.offset, headerSize(name) + entry.compressed) ?: return null
        return unpack(name, entry, data)
    }

    /** Stream just raw DEFLATE data for a large entry, after matching the local and central records. */
    suspend fun chunk(edition: KrakenEdition, name: String, entry: KrakenMember, at: Int, size: Int): ByteArray? {
        require(at >= 0 && size in 1..entry.compressed - at)
        val header = headerSize(name)
        if (at == 0) {
            val first = range(edition, entry.offset, header) ?: return null
            ZipInputStream(ByteArrayInputStream(first)).use {
                if (!validHeader(it.nextEntry ?: return null, name, entry)) return null
            }
            val buffer = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN)
            if (buffer.getShort(26).toInt() != name.length || buffer.getShort(28).toInt() != 20) return null
        }
        return range(edition, entry.offset + header + at, size)
    }

    private fun headerSize(name: String) = 30 + name.length + 20 // ASCII file name and ZIP64 sizes

    private fun validHeader(file: ZipEntry, name: String, entry: KrakenMember): Boolean =
        file.name == name && file.method == ZipEntry.DEFLATED && file.size == entry.size.toLong() &&
            file.compressedSize == entry.compressed.toLong() && file.crc == entry.crc

    private fun unpack(name: String, entry: KrakenMember, data: ByteArray): ByteArray? {
        ZipInputStream(ByteArrayInputStream(data)).use { zip ->
            if (!validHeader(zip.nextEntry ?: return null, name, entry)) return null
            val result = ByteArray(entry.size)
            var cursor = 0
            while (cursor < result.size) {
                val n = zip.read(result, cursor, result.size - cursor)
                if (n <= 0) return null
                cursor += n
            }
            if (zip.read() != -1 || CRC32().apply { update(result) }.value != entry.crc) return null
            return result
        }
    }

    private fun parseDirectory(tail: ByteArray, part: Int, url: String?, now: Long): KrakenEdition? {
        val buf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        val simpleEnd = tail.size - 22
        if (simpleEnd < 76 || buf.getInt(simpleEnd) != 0x06054b50 || buf.getShort(simpleEnd + 20).toInt() != 0) return null
        val zip64 = buf.getInt(simpleEnd - 20) == 0x07064b50
        val end = if (zip64) simpleEnd - 76 else simpleEnd
        if (zip64 && buf.getInt(end) != 0x06064b50) return null
        val size = if (zip64) buf.getLong(end + 40) else buf.getInt(end + 12).toLong()
        val offset = if (zip64) buf.getLong(end + 48) else buf.getInt(end + 16).toLong() and 0xffffffffL
        if (size !in 1..end.toLong() || offset !in part * PART_BYTES until (part + 1) * PART_BYTES ||
            zip64 && buf.getLong(end + 64) != offset + size) return null
        var pos = end - size.toInt()
        val tailOffset = offset - pos
        val members = mutableMapOf<String, KrakenMember>()
        while (pos < end) {
            if (pos + 46 > end || buf.getInt(pos) != 0x02014b50) return null
            val nameSize = buf.getShort(pos + 28).toInt() and 0xffff
            val extra = buf.getShort(pos + 30).toInt() and 0xffff
            val comment = buf.getShort(pos + 32).toInt() and 0xffff
            val body = pos + 46 + nameSize
            val next = body + extra + comment
            if (next > end) return null
            val name = String(tail, pos + 46, nameSize, Charsets.US_ASCII)
            if (name == MANIFEST || INTERVALS.any { name.endsWith(it) }) {
                val packed = buf.getInt(pos + 20)
                val unpacked = buf.getInt(pos + 24)
                val crc = buf.getInt(pos + 16).toLong() and 0xffffffffL
                val short = buf.getInt(pos + 42).toLong() and 0xffffffffL
                val location = when {
                    short < 0xffffffffL -> short
                    extra >= 12 && buf.getInt(body) == 0x00080001 -> buf.getLong(body + 4)
                    else -> return null
                }
                if (location !in 0 until offset || name in members) return null
                if (packed in 1..MAX_PACKED && unpacked in 1..MAX_UNPACKED &&
                    location + 30 + name.length + 20 + packed <= offset) {
                    members[name] = KrakenMember(location, packed, unpacked, crc)
                }
            }
            pos = next
        }
        // The end of the distribution contains MANIFEST.json directly before the directory.
        val meta = members.remove(MANIFEST) ?: return null
        if (meta.size > 4096 || meta.offset !in tailOffset until offset) return null
        val bytes = unpack(MANIFEST, meta, tail.copyOfRange((meta.offset - tailOffset).toInt(),
            (meta.offset - tailOffset + 30 + MANIFEST.length + 20 + meta.compressed).toInt())) ?: return null
        val (start, cutoff) = coverage(bytes) ?: return null
        if (start !in 1 until cutoff || cutoff > now) return null
        return KrakenEdition(start, cutoff, members, url, now)
    }

    private fun coverage(bytes: ByteArray): Pair<Long, Long>? = runCatching {
        val json = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject ?: return null
        if (json["product"] != JsonPrimitive("ohlcvt") || json["schema_version"] != JsonPrimitive(1) ||
            json["has_header"] != JsonPrimitive(false) ||
            json["columns"]?.jsonArray?.map { it.jsonPrimitive.content } != COLUMNS) return null
        val coverage = json["coverage"] as? JsonObject ?: return null
        val first = LocalDate.parse(coverage["start"]?.jsonPrimitive?.content ?: return null)
        val last = LocalDate.parse(coverage["end"]?.jsonPrimitive?.content ?: return null)
        first.utc() to last.plusDays(1).utc()
    }.getOrNull()

    private fun LocalDate.utc(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    private companion object {
        const val FIRST_TAIL = 4
        const val LAST_PART = 5
        const val DAY = 86_400_000L
        const val MANIFEST = "MANIFEST.json"
        val INTERVALS = listOf("_1.csv", "_5.csv", "_15.csv", "_60.csv", "_240.csv", "_1440.csv")
        val COLUMNS = listOf("timestamp", "open", "high", "low", "close", "volume", "trades")
        const val MAX_PACKED = 128 * 1024 * 1024
        const val MAX_UNPACKED = 384 * 1024 * 1024
        const val PART_BYTES = 2_097_152_000L
        const val TAIL = 1_048_576
    }
}
