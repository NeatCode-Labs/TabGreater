package com.neatcode.tabgreater.core.exchange.reference

import java.io.IOException
import java.time.LocalDate
import java.util.zip.ZipInputStream

internal object EcbRates {
    const val URL = "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-hist.zip"

    /** One quote per EUR. Cross rates use only observations from the very same day. */
    fun read(pair: Reference.Fx, zip: ByteArray): List<Reading> {
        val csv = ZipInputStream(zip.inputStream()).use { stream ->
            if (stream.nextEntry?.name != "eurofxref-hist.csv") throw IOException("Expected ECB FX archive")
            stream.boundedBytes(8 * 1024 * 1024).decodeToString()
        }
        val lines = csv.removePrefix("\uFEFF").lineSequence().filter { it.isNotBlank() }.iterator()
        if (!lines.hasNext()) throw IOException("ECB file is empty")
        val header = lines.next().split(',').map(String::trim)
        if (header.first() != "Date") throw IOException("Missing ECB Date column")
        fun column(currency: String): Int = if (currency == "EUR") -1 else
            header.indices.singleOrNull { header[it] == currency } ?: throw IOException("Missing ECB currency")
        val base = column(pair.base)
        val quote = column(pair.quote)
        val values = sortedMapOf<LocalDate, Double>()
        for (line in lines) {
            val row = line.split(',')
            val day = LocalDate.parse(row.first().trim())
            fun rate(index: Int): Double? {
                if (index == -1) return 1.0
                val field = row.getOrNull(index)?.trim() ?: throw IOException("Incomplete ECB row")
                if (field == "N/A" || field.isEmpty()) return null
                return field.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
                    ?: throw IOException("Invalid ECB quote")
            }
            val price = (rate(quote) ?: continue) / (rate(base) ?: continue)
            if (values.put(day, price) != null) throw IOException("Duplicate ECB date")
        }
        return values.map { (day, value) -> Reading(day, value) }
    }
}
