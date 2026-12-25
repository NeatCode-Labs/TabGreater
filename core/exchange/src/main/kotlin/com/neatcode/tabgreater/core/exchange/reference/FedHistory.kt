package com.neatcode.tabgreater.core.exchange.reference

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.LocalDate
import java.util.zip.ZipInputStream

/** Daily observations from the Board's H.10 and H.15 downloads, before ECB / Treasury coverage. */
internal object FedHistory {
    private const val DDP = "https://www.federalreserve.gov/datadownload/Output.aspx"
    const val FX = "$DDP?rel=H10&filetype=zip"
    const val YIELDS = "$DDP?rel=H15&series=bf17364827e38702b42a58cf8eaa3f78&lastobs=&from=&to=" +
        "&filetype=csv&label=include&layout=seriescolumn&type=package"

    private val fxSeries = mapOf(
        "AUD" to "RXI\$US_N.B.AL", "GBP" to "RXI\$US_N.B.UK", "BRL" to "RXI_N.B.BZ",
        "CAD" to "RXI_N.B.CA", "JPY" to "RXI_N.B.JA", "CHF" to "RXI_N.B.SZ",
    )

    // Read the flat SDMX lines directly, with no external entity resolution. A compressed
    // package includes other releases. Bound inflation even when skipping unrelated files.
    private val obs = Regex("""<frb:Obs OBS_STATUS="A" OBS_VALUE="([0-9.]+)" TIME_PERIOD="([0-9-]+)" />""")
    private fun data(zip: ByteArray): ByteArray = ZipInputStream(zip.inputStream()).use { input ->
        var remaining = 32 * 1024 * 1024
        repeat(10) {
            val entry = requireNotNull(input.nextEntry)
            val bytes = input.boundedBytes(remaining)
            if (entry.name == "H10_data.xml") return bytes
            remaining -= bytes.size
        }
        error("H.10 archive missing")
    }

    fun currencies(zip: ByteArray): Map<String, List<Reading>> {
        val result = mutableMapOf<String, List<Reading>>()
        var active: MutableList<Reading>? = null
        var cutoff = ""
        val matcher = obs.toPattern().matcher("")
        data(zip).inputStream().bufferedReader().useLines { lines ->
            for (raw in lines) {
                val line = raw.trim()
                if (line.startsWith("<kf:Series ")) {
                    active = null
                    val currency = line.substringAfter(" FX=\"", "").substringBefore('"')
                    val code = fxSeries[currency] ?: continue
                    require(line.contains(" SERIES_NAME=\"$code\"") && line.contains(" FREQ=\"9\"") && currency !in result)
                    active = ArrayList()
                    result[currency] = active
                    cutoff = if (currency == "BRL") "2008-01-01" else "1999-01-01"
                } else if (line == "</kf:Series>") {
                    active = null
                } else if (active != null && line.startsWith("<frb:Obs ")) {
                    if (line.contains(" OBS_STATUS=\"ND\"")) continue
                    require(matcher.reset(line).matches())
                    val date = requireNotNull(matcher.group(2))
                    if (date >= cutoff) {
                        active = null
                        continue
                    }
                    active.add(Reading(LocalDate.parse(date), requireNotNull(matcher.group(1)).toDouble()))
                }
            }
        }
        // The directions differ: USD per AUD/GBP, and JPY/CAD/CHF/BRL per USD.
        val hashes = mapOf(
            "AUD" to "0c4415b210cb1b58b2ed7b844eeb54aa22df6ee9f12206d34047815bcf5e64f1",
            "GBP" to "b08983e9b6b86b9743a9076cbef9130a4b5a71c558ac77adb7a6d7c2a609273a",
            "BRL" to "155cb1103c4b416daf64d6cee0f6bea3ddc38912c959cc4cf210fb065786a277",
            "CAD" to "fa54695cb149c91636c3a356fd79268278c35fe62a3172cfc772a93b91187ead",
            "JPY" to "123fa1a5fedbbd09e0cdd9a5b77efc0e595e37f0824061eb611960a783144ee1",
            "CHF" to "8692575e9fab2abce63321348d093c8f6ca0b12e0158e03d2f64b16f73c58f17",
        )
        hashes.forEach { (currency, hash) -> result.getValue(currency).verified(hash) }
        return result
    }

    fun rates(pair: Reference.Fx, series: Map<String, List<Reading>>): List<Reading> = when {
        pair.base == "USD" && pair.quote in setOf("JPY", "CHF", "CAD", "BRL") -> series.getValue(pair.quote)
        pair.quote == "USD" && pair.base in setOf("GBP", "AUD") -> series.getValue(pair.base)
        pair.base == "AUD" && pair.quote == "JPY" -> {
            val yen = series.getValue("JPY").associate { it.day to it.value }
            series.getValue("AUD").mapNotNull { aud ->
                yen[aud.day]?.let { Reading(aud.day, aud.value * it) }
            }
        }
        else -> error("Unsupported historical FX pair")
    }

    fun yields(years: Int, bytes: ByteArray): List<Reading> {
        val hash = when (years) {
            2 -> "2a0ce8ffc119576e57eeeaf0c3177579e450ed02cb18f721d60dd35c06e4b1e7"
            10 -> "f6dc4700de6642cf8d838fd35199ae779000ab0f91731c0247e6fa19cc7825fe"
            30 -> "9507a3ddb1487224189f0ffd6a93aa0803836fcbc863e2409d512c880c0e7190"
            else -> error("Unsupported maturity")
        }
        val lines = bytes.decodeToString().lineSequence().drop(1).iterator()
        fun fields() = lines.next().split(',').map { it.trim('"') }
        val units = fields()
        val multipliers = fields()
        lines.next()
        val ids = fields()
        val header = fields()
        val code = "RIFLGFCY" + years.toString().padStart(2, '0') + "_N.B"
        val index = header.indexOf(code)
        require(header.first() == "Time Period" && index > 0 && ids[index] == "H15/H15/$code" &&
            units[index] == "Percent:_Per_Year" && multipliers[index] == "1")
        val rows = ArrayList<Reading>()
        for (line in lines) {
            val row = line.split(',')
            if (row.first() >= "1990-01-01") break
            if (row[index] != "ND" && row[index].isNotEmpty()) {
                rows.add(Reading(LocalDate.parse(row.first()), row[index].toDouble()))
            }
        }
        return rows.verified(hash)
    }

    private fun List<Reading>.verified(hash: String): List<Reading> = apply {
        val data = ByteBuffer.allocate(size * 40).order(ByteOrder.BIG_ENDIAN)
        for (row in this) {
            data.putLong(row.day.toEpochDay()).putDouble(row.open ?: 0.0)
                .putDouble(row.high ?: 0.0).putDouble(row.low ?: 0.0).putDouble(row.value)
        }
        require(MessageDigest.getInstance("SHA-256").digest(data.array()).toHexString() == hash)
    }
}
