package com.neatcode.tabgreater.core.exchange.reference

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.time.LocalDate
import java.util.zip.ZipInputStream

/**
 * Bank for International Settlements (BIS) `WS_EER` daily Nominal Broad US Dollar Effective
 * Exchange Rate (standalone official macro series — never merged with or labelled as DXY).
 *
 * Uses the official BIS bulk flat CSV archive on `data.bis.org` and stream-parses the CSV entry
 * line-by-line without materializing the uncompressed file in memory.
 *
 * BIS Terms of permitted use require attribution and a non-endorsement notice.
 */
object BisRates {
    const val URL = "https://data.bis.org/static/bulk/WS_EER_csv_flat.zip"
    const val ATTRIBUTION = "Source: Bank for International Settlements (BIS), Effective Exchange Rates (WS_EER)."
    const val NON_ENDORSEMENT = "BIS does not endorse or verify this application."

    private const val FREQ_DAILY = "D"
    private const val TYPE_NOMINAL = "N"
    private const val BASKET_BROAD = "B"
    private const val AREA_US = "US"
    private const val READER_BUFFER_BYTES = 64 * 1024

    internal fun parse(bytes: ByteArray): List<Reading> {
        val rows = LinkedHashMap<LocalDate, Double>()
        var foundCsv = false
        ZipInputStream(bytes.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory && entry.name.endsWith(".csv", ignoreCase = true)) {
                    foundCsv = true
                    parseCsv(BufferedReader(InputStreamReader(zis, Charsets.UTF_8), READER_BUFFER_BYTES), rows)
                    break
                }
            }
        }
        if (!foundCsv) throw IOException("Missing BIS WS_EER CSV entry in ZIP archive")
        if (rows.isEmpty()) throw IOException("Empty BIS WS_EER series")
        return rows.entries.sortedBy { it.key }.map { (day, value) -> Reading(day, value) }
    }

    private fun parseCsv(reader: BufferedReader, rows: MutableMap<LocalDate, Double>) {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: throw IOException("Empty BIS CSV")
        val headers = ArrayList<String>(16)
        val scratch = StringBuilder(64)
        splitCsv(headerLine, Int.MAX_VALUE, headers, scratch)

        val freqIdx = headerIndex(headers, "FREQ")
        val typeIdx = headerIndex(headers, "EER_TYPE")
        val basketIdx = headerIndex(headers, "EER_BASKET")
        val areaIdx = headerIndex(headers, "REF_AREA")
        val periodIdx = headerIndex(headers, "TIME_PERIOD")
        val valueIdx = headerIndex(headers, "OBS_VALUE")
        if (freqIdx < 0 || typeIdx < 0 || basketIdx < 0 || areaIdx < 0 || periodIdx < 0 || valueIdx < 0) {
            throw IOException("Unexpected BIS CSV header")
        }
        val maxIdx = maxOf(freqIdx, typeIdx, basketIdx, areaIdx, periodIdx, valueIdx)
        val fields = ArrayList<String>(maxIdx + 1)

        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank() || !line.contains(AREA_US)) continue
            splitCsv(line, maxIdx, fields, scratch)
            if (fields.size <= maxIdx) continue
            if (codeOf(fields[areaIdx]) != AREA_US) continue
            if (codeOf(fields[freqIdx]) != FREQ_DAILY) continue
            if (codeOf(fields[typeIdx]) != TYPE_NOMINAL) continue
            if (codeOf(fields[basketIdx]) != BASKET_BROAD) continue
            val dayStr = fields[periodIdx].trim()
            val valStr = fields[valueIdx].trim()
            if (dayStr.isEmpty() || valStr.isEmpty()) continue
            val day = runCatching { LocalDate.parse(dayStr) }.getOrNull() ?: continue
            val value = valStr.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: continue
            rows[day] = value
        }
    }

    private fun headerIndex(headers: List<String>, code: String): Int =
        headers.indexOfFirst { codeOf(it).equals(code, ignoreCase = true) }

    private fun codeOf(cell: String): String {
        val colon = cell.indexOf(':')
        return (if (colon >= 0) cell.substring(0, colon) else cell).trim()
    }

    private fun splitCsv(
        line: String,
        maxIndex: Int,
        out: ArrayList<String>,
        cur: StringBuilder,
    ) {
        out.clear()
        cur.setLength(0)
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        cur.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == ',' && !inQuotes -> {
                    out += cur.toString()
                    cur.setLength(0)
                    if (out.size > maxIndex) return
                }
                else -> cur.append(ch)
            }
            i++
        }
        out += cur.toString()
    }
}
