package com.neatcode.tabgreater.core.exchange.reference

import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsReferenceTest {
    @Test
    fun `Fed reads the named daily table in order and skips ND`() = runTest {
        val html = "<table><tr><th>Date</th><th>Rate</th></tr><tr><th>20-JAN-06</th><td>145</td></tr></table>" +
            fedTable(
                "19-JAN-06" to "101.1123",
                "3-JAN-06" to "ND",
                "2-JAN-06" to "99.0025",
                "19-JAN-06" to "101.1123",
            )

        val readings = UsReference.broadDollar { url ->
            assertEquals("https://www.federalreserve.gov/releases/h10/summary/jrxwtfb_nb.htm", url)
            html.encodeToByteArray()
        }

        assertEquals(listOf(sample("2006-01-02", 99.0025), sample("2006-01-19", 101.1123)), readings)
    }

    @Test
    fun `Fed rejects a different release invalid values dates and conflicting rows`() = runTest {
        val fixtures = listOf(
            fedTable("2-JAN-06" to "101").replace("Broad", "Advanced Foreign Economies"),
            fedTable("31-FEB-06" to "101"),
            fedTable("2-JAN-06" to "NaN"),
            fedTable("2-JAN-06" to "-101"),
            fedTable("2-JAN-06" to "101", "2-JAN-06" to "102"),
            fedTable("2-JAN-06" to "ND"),
        )
        for (html in fixtures) {
            assertTrue(runCatching { UsReference.broadDollar { html.encodeToByteArray() } }.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun `Treasury joins the 1990 archive to annual CSV and selects maturity columns by name`() = runTest {
        val archive = "\uFEFFDate,1 Mo,2 Yr,10 Yr,30 Yr\r\n" +
            "12/31/24,4.0,4.14,4.25,4.5\r\n1/2/90,,7.1,7.2,7.6\r\n1/2/03,,,4.1,\r\n" +
            "12/31/24,4.0,4.14,4.25,4.5\r\n"
        val current = "Date,\"10 Yr\",\"30 Yr\",\"1.5 Month\",\"2 Yr\"\n" +
            "01/03/2025,4.38,4.61,,4.14\n01/02/2025,4.37,4.62,,0.0\n"

        for ((maturity, expected) in mapOf(
            2 to listOf(sample("1990-01-02", 7.1), sample("2024-12-31", 4.14), sample("2025-01-02", 0.0), sample("2025-01-03", 4.14)),
            10 to listOf(sample("1990-01-02", 7.2), sample("2003-01-02", 4.1), sample("2024-12-31", 4.25), sample("2025-01-02", 4.37), sample("2025-01-03", 4.38)),
            30 to listOf(sample("1990-01-02", 7.6), sample("2024-12-31", 4.5), sample("2025-01-02", 4.62), sample("2025-01-03", 4.61)),
        )) {
            val requested = mutableListOf<String>()
            val readings = UsReference.yields(maturity, throughYear = 2025) { url ->
                requested += url
                (if (url == ARCHIVE) archive else current).encodeToByteArray()
            }
            assertEquals(listOf(ARCHIVE, annual(2025)), requested)
            assertEquals(expected, readings)
        }
    }

    @Test
    fun `Treasury cutoff is inclusive and starts with its single archive`() = runTest {
        val readings = UsReference.yields(10, throughYear = 1990) { url ->
            assertEquals(ARCHIVE, url)
            "$HEADER\n1/2/90,7.10,7.20,7.60\n1/2/91,6.10,6.20,6.60\n".encodeToByteArray()
        }

        assertEquals(listOf(sample("1990-01-02", 7.2)), readings)
    }

    @Test
    fun `Treasury requests subsequent years and accepts a header only at the start of the final year`() = runTest {
        val requested = mutableListOf<String>()
        val readings = UsReference.yields(10, throughYear = 2026) { url ->
            requested += url
            when (url) {
                ARCHIVE -> "$HEADER\n1/2/90,7.10,7.20,7.60\n"
                annual(2025) -> "$HEADER\n01/02/2025,4.10,4.20,4.60\n"
                else -> HEADER
            }.encodeToByteArray()
        }

        assertEquals(listOf(ARCHIVE, annual(2025), annual(2026)), requested)
        assertEquals(listOf(sample("1990-01-02", 7.2), sample("2025-01-02", 4.2)), readings)
    }

    @Test
    fun `Treasury rejects the wrong dataset invalid or conflicting observations and wrong years`() = runTest {
        val fixtures = listOf(
            "<html>Service unavailable</html>",
            "Date,5 Yr,7 Yr,10 Yr,20 Yr,30 Yr\n1/2/90,1,1,2,3,3\n",
            "$HEADER\n2/30/90,7.1,7.2,7.6\n",
            "$HEADER\n1/2/90,7.1,Infinity,7.6\n",
            "$HEADER\n1/2/90,7.1,-7.2,7.6\n",
            "$HEADER\n1/2/90,7.1,7.2\n",
            "$HEADER\n1/2/90,7.1,7.2,7.6\n1/2/90,7.1,8.2,7.6\n",
            "$HEADER\n1/2/25,7.1,7.2,7.6\n",
        )
        for (csv in fixtures) {
            assertTrue(runCatching { UsReference.yields(10, 2024) { csv.encodeToByteArray() } }.exceptionOrNull() is IOException)
        }
    }

    private fun fedTable(vararg rows: Pair<String, String>): String = buildString {
        appendLine("""<table class="pubtables" title="Nominal Broad Dollar Index - Daily Index  ">""")
        appendLine("<thead><th scope=col>Date</th><th scope=col>Rate</th></thead>")
        for ((day, rate) in rows) appendLine("""<tr><th id="r1" headers="a1"> $day </th><td>$rate</td></tr>""")
        appendLine("</table>")
    }

    private fun sample(day: String, value: Double) = Reading(LocalDate.parse(day), value)

    private fun annual(year: Int) =
        "https://home.treasury.gov/resource-center/data-chart-center/interest-rates/daily-treasury-rates.csv/" +
            "$year/all?type=daily_treasury_yield_curve&field_tdr_date_value=$year&page&_format=csv"

    private companion object {
        const val ARCHIVE = "https://home.treasury.gov/system/files/276/yield-curve-rates-1990-2024.csv"
        const val HEADER = "Date,2 Yr,10 Yr,30 Yr"
    }
}
