package com.neatcode.tabgreater.core.exchange.reference

import java.io.IOException
import java.time.DateTimeException
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.util.Locale

internal data class EiaTable(val readings: List<Reading>, val released: LocalDate)

/** Official EIA weekly spot averages with EIA's week-end and publication dates. */
internal object EiaWeekly {
    private const val DNAV = "https://www.eia.gov/dnav"
    private val titles = mapOf(
        "RWTC" to "Weekly Cushing, OK WTI Spot Price FOB (Dollars per Barrel)",
        "RBRTE" to "Weekly Europe Brent Spot Price FOB (Dollars per Barrel)",
        "EER_EPD2F_PF4_Y35NY_DPG" to "Weekly New York Harbor No. 2 Heating Oil Spot Price FOB (Dollars per Gallon)",
    )

    // The petroleum history handler selects weekly averages with f=W and puts five
    // End Date/Value pairs on each month row.
    private val titlePattern = htmlPattern("""<title\b[^>]*>(.*?)</title\s*>""")
    private val dataTable = htmlPattern("""<table\b[^>]*\bsummary\s*=[^>]*>\s*<table\b[^>]*>(.*?)</table\s*>""")
    private val rowPattern = htmlPattern("""<tr\b[^>]*>(.*?)</tr\s*>""")
    private val cellPattern = htmlPattern("""<t([dh])\b[^>]*>([^<]*)</t\1\s*>""")
    private val releasePattern = htmlPattern("""<td\b[^>]*>\s*Release Date:\s*([0-9]{1,2}/[0-9]{1,2}/[0-9]{4})\s*</td\s*>""")
    private val spaces = Regex("""\s+""")
    private val monthFormat = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("uuuu-MMM")
        .toFormatter(Locale.US).withResolverStyle(ResolverStyle.STRICT)
    private val releaseFormat = DateTimeFormatter.ofPattern("M/d/uuuu", Locale.US).withResolverStyle(ResolverStyle.STRICT)
    private val endDate = Regex("""([0-9]{1,2})/([0-9]{1,2})""")
    private val decimal = Regex("""[+-]?[0-9]+(?:\.[0-9]+)?""")
    private val missing = setOf("", "-", "--", "NA", "W")
    private val weekColumns = listOf("Year-Month") + (1..5).map { "Week $it" }
    private val dateAndValueColumns = List(5) { listOf("End Date", "Value") }.flatten()

    suspend fun read(code: String, get: suspend (String) -> ByteArray): EiaTable {
        val title = requireNotNull(titles[code]) { "Unknown EIA weekly spot series" }
        val url = "$DNAV/pet/hist/LeafHandler.ashx?n=PET&s=$code&f=W"
        val html = get(url).decodeToString()
        if (titlePattern.find(html)?.groupValues?.get(1)?.let(::text) != title) {
            throw IOException("Unexpected EIA spot series title")
        }
        val table = dataTable.findAll(html).singleOrNull()?.groupValues?.get(1)
            ?: throw IOException("EIA weekly spot table missing or ambiguous")
        // The natural gas page omits the petroleum page's thead/tbody wrappers.
        val rows = rowPattern.findAll(table).map { cells(it.groupValues[1]) }.iterator()
        if (!rows.hasNext() || rows.next() != weekColumns || !rows.hasNext() || rows.next() != dateAndValueColumns) {
            throw IOException("Unexpected EIA weekly spot columns")
        }
        val release = releasePattern.findAll(html).singleOrNull()?.groupValues?.get(1)
            ?: throw IOException("EIA weekly spot publication date missing or ambiguous")
        val released = parseDate { LocalDate.parse(release, releaseFormat) }
        val readings = sortedMapOf<LocalDate, Double>()
        while (rows.hasNext()) {
            val fields = rows.next()
            if (fields == listOf("")) continue // Table spacer.
            if (fields.size != 11) throw IOException("Invalid EIA weekly spot row")
            val month = parseDate { YearMonth.parse(fields[0], monthFormat) }
            for (index in 1 until fields.size step 2) {
                val valueText = fields[index + 1]
                if (fields[index].isEmpty() && valueText in missing) continue
                val day = weekEnd(month, fields[index])
                if (day > released) throw IOException("EIA weekly spot observation follows its publication date")
                if (valueText in missing) continue
                val value = valueText.takeIf(decimal::matches)?.toDoubleOrNull()?.takeIf(Double::isFinite)
                    ?: throw IOException("Invalid EIA weekly spot value")
                val previous = readings.put(day, value)
                if (previous != null && previous != value) throw IOException("Conflicting EIA weekly spot values for $day")
            }
        }
        if (readings.isEmpty()) throw IOException("EIA weekly spot observations missing")
        return EiaTable(readings.map { (day, value) -> Reading(day, value) }, released)
    }

    private fun weekEnd(month: YearMonth, raw: String): LocalDate {
        val date = endDate.matchEntire(raw) ?: throw IOException("Invalid EIA weekly spot end date")
        if (date.groupValues[1].toInt() != month.monthValue) throw IOException("EIA weekly spot end date belongs to a different month")
        return parseDate { month.atDay(date.groupValues[2].toInt()) }
    }

    private inline fun <T> parseDate(parse: () -> T): T = try {
        parse()
    } catch (error: DateTimeException) {
        throw IOException("Invalid EIA weekly spot date", error)
    }

    private fun htmlPattern(pattern: String) = Regex(pattern, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    private fun cells(fragment: String) = cellPattern.findAll(fragment).map { text(it.groupValues[2]) }.toList()

    private fun text(raw: String): String = raw.replace("&nbsp;", " ", ignoreCase = true)
        .replace("&#160;", " ").replace('\u00A0', ' ').replace(spaces, " ").trim()
}
