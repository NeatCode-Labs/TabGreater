package com.neatcode.tabgreater.core.exchange.reference

import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField
import java.util.Locale

internal object UsReference {
    // Board of Governors H.10 table: nominal broad dollar index, daily since 2006. The
    // Date/Rate rows use d-MMM-yy and the Board writes ND for missing rates.
    private const val FED_URL = "https://www.federalreserve.gov/releases/h10/summary/jrxwtfb_nb.htm"
    private val fedTable = Regex(
        """<table\b[^>]*\btitle\s*=\s*["']\s*Nominal Broad Dollar Index\s*-\s*Daily Index\s*["'][^>]*>(.*?)</table\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val htmlHead = Regex("""<thead\b[^>]*>(.*?)</thead\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val htmlRow = Regex("""<tr\b[^>]*>(.*?)</tr\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val htmlCell = Regex("""<t([dh])\b[^>]*>([^<]*)</t\1\s*>""", RegexOption.IGNORE_CASE)
    private val fedDate = DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern("d-MMM-")
        .appendValueReduced(ChronoField.YEAR, 2, 2, 2000)
        .toFormatter(Locale.US)
        .withResolverStyle(ResolverStyle.STRICT)

    // U.S. Treasury daily par yield curve: the CSV archive lists 1990–2024 with M/d/yy
    // dates. Yearly CSV downloads use MM/dd/yyyy, quote header labels and may add columns.
    // Empty cells are missing observations. Values are percentages as supplied, e.g. 4.25.
    // https://home.treasury.gov/interest-rates-data-csv-archive/
    private const val TREASURY = "https://home.treasury.gov"
    private const val ARCHIVE_URL = "$TREASURY/system/files/276/yield-curve-rates-1990-2024.csv"
    private const val ANNUAL_CSV = "$TREASURY/resource-center/data-chart-center/interest-rates/daily-treasury-rates.csv"
    private const val FIRST_TREASURY_YEAR = 1990
    private const val LAST_ARCHIVE_YEAR = 2024
    private val treasuryDate = DateTimeFormatterBuilder()
        .appendPattern("M/d/")
        .appendValueReduced(ChronoField.YEAR, 2, 4, FIRST_TREASURY_YEAR)
        .toFormatter(Locale.US)
        .withResolverStyle(ResolverStyle.STRICT)
    private val maturityColumns = setOf("2 Yr", "10 Yr", "30 Yr")
    private val decimal = Regex("""[+-]?[0-9]+(?:\.[0-9]+)?""")

    suspend fun broadDollar(get: suspend (String) -> ByteArray): List<Reading> {
        val html = get(FED_URL).decodeToString()
        val table = fedTable.findAll(html).singleOrNull()?.groupValues?.get(1)
            ?: throw IOException("Federal Reserve H.10 broad dollar table missing or ambiguous")
        // The published headings sit directly in <thead>; the observations are <tr> rows.
        val head = htmlHead.find(table)
        if (head == null || htmlCells(head.groupValues[1]) != listOf("Date", "Rate")) {
            throw IOException("Unexpected Federal Reserve H.10 broad dollar columns")
        }
        val readings = sortedMapOf<LocalDate, Double>()
        for (match in htmlRow.findAll(table, startIndex = head.range.last + 1)) {
            val row = htmlCells(match.groupValues[1])
            if (row.size != 2) throw IOException("Invalid Federal Reserve H.10 broad dollar row")
            val day = parseDay(row[0], fedDate, "Federal Reserve H.10")
            if (day.year < 2006) throw IOException("Federal Reserve H.10 broad dollar date precedes the series")
            if (row[1] == "ND") continue
            val value = parseNumber(row[1], "Federal Reserve H.10")
            if (value <= 0.0) throw IOException("Invalid Federal Reserve H.10 broad dollar index level")
            readings.addReading(day, value, "Federal Reserve H.10")
        }
        if (readings.isEmpty()) throw IOException("Federal Reserve H.10 broad dollar observations missing")
        return readings.map { (day, value) -> Reading(day, value) }
    }

    private fun htmlCells(fragment: String): List<String> =
        htmlCell.findAll(fragment).map { it.groupValues[2].trim() }.toList()

    suspend fun yields(years: Int, throughYear: Int, get: suspend (String) -> ByteArray): List<Reading> {
        val column = "$years Yr"
        require(column in maturityColumns) { "Expected a 2-, 10- or 30-year Treasury maturity" }
        require(throughYear in FIRST_TREASURY_YEAR..2099) { "Treasury year outside supported range" }
        val readings = sortedMapOf<LocalDate, Double>()
        val archived = parseYields(get(ARCHIVE_URL), column, FIRST_TREASURY_YEAR..LAST_ARCHIVE_YEAR)
        if (archived.isEmpty()) throw IOException("Treasury yield archive observations missing")
        readings.putAll(archived.filterKeys { it.year <= throughYear })
        for (year in (LAST_ARCHIVE_YEAR + 1)..throughYear) {
            val url = "$ANNUAL_CSV/$year/all?type=daily_treasury_yield_curve&field_tdr_date_value=$year&page&_format=csv"
            val annual = parseYields(get(url), column, year..year)
            if (annual.isEmpty() && year != throughYear) throw IOException("Treasury yield observations missing for $year")
            readings.putAll(annual)
        }
        return readings.map { (day, value) -> Reading(day, value) }
    }

    private fun parseYields(bytes: ByteArray, column: String, allowedYears: IntRange): Map<LocalDate, Double> {
        val source = "U.S. Treasury daily par yield curve"
        val lines = bytes.decodeToString().removePrefix("\uFEFF").lineSequence().filterNot(String::isBlank).iterator()
        if (!lines.hasNext()) throw IOException("Missing $source CSV header")
        val header = csvFields(lines.next())
        val dateIndex = header.indexOf("Date")
        val valueIndex = header.indexOf(column)
        if (dateIndex < 0 || !header.containsAll(maturityColumns) || header.distinct().size != header.size) {
            throw IOException("Unexpected $source CSV columns")
        }
        val readings = HashMap<LocalDate, Double>()
        while (lines.hasNext()) {
            val row = csvFields(lines.next())
            if (row.size != header.size) throw IOException("Invalid $source CSV row")
            val day = parseDay(row[dateIndex], treasuryDate, source)
            if (day.year !in allowedYears) throw IOException("Unexpected year in $source CSV")
            if (row[valueIndex].isBlank()) continue
            val value = parseNumber(row[valueIndex], source)
            if (value < 0.0) throw IOException("Invalid $source rate")
            readings.addReading(day, value, source)
        }
        return readings
    }

    // All published CSV fields are scalar labels, dates or decimals; none embeds delimiters.
    private fun csvFields(line: String): List<String> = line.split(',').map { raw ->
        raw.trim().removeSurrounding("\"").also { field ->
            if ('"' in field) throw IOException("Invalid Treasury CSV quoting")
        }
    }

    private fun parseDay(raw: String, formatter: DateTimeFormatter, source: String): LocalDate = try {
        LocalDate.parse(raw, formatter)
    } catch (error: DateTimeParseException) {
        throw IOException("Invalid date in $source", error)
    }

    private fun parseNumber(raw: String, source: String): Double =
        raw.takeIf(decimal::matches)?.toDoubleOrNull()?.takeIf(Double::isFinite)
            ?: throw IOException("Invalid value in $source")

    private fun MutableMap<LocalDate, Double>.addReading(day: LocalDate, value: Double, source: String) {
        val existing = this[day]
        if (existing != null && existing != value) throw IOException("Conflicting $source observations for $day")
        this[day] = value
    }
}
