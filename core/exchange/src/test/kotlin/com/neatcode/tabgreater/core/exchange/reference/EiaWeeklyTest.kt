package com.neatcode.tabgreater.core.exchange.reference

import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EiaWeeklyTest {
    @Test
    fun `reads end dates from month groups and the release rather than next release date`() = runTest {
        val april = month("2025-Apr", "04/04" to "43.31", "04/11" to "NA", "04/18" to "0.00")
        val may = month("2025-May", "05/02" to "-1.25")
        val result = EiaWeekly.read("RWTC") { url ->
            assertEquals("$PET&s=RWTC&f=W", url)
            page(title = WTI, rows = may + april).encodeToByteArray()
        }

        assertEquals(LocalDate.parse("2025-05-07"), result.released)
        assertEquals(
            listOf(sample("2025-04-04", 43.31), sample("2025-04-18", 0.0), sample("2025-05-02", -1.25)),
            result.readings,
        )
    }

    @Test
    fun `queries EIA weekly pages for the three supported petroleum source codes`() = runTest {
        val titles = mapOf(
            "RWTC" to WTI,
            "RBRTE" to "Weekly Europe Brent Spot Price FOB (Dollars per Barrel)",
            "EER_EPD2F_PF4_Y35NY_DPG" to "Weekly New York Harbor No. 2 Heating Oil Spot Price FOB (Dollars per Gallon)",
        )
        for ((code, title) in titles) {
            val result = EiaWeekly.read(code) { url ->
                assertEquals("$PET&s=$code&f=W", url)
                page(title, month("2025-May", "05/02" to "1.230")).encodeToByteArray()
            }
            assertEquals(listOf(sample("2025-05-02", 1.23)), result.readings)
        }
        assertTrue(runCatching { EiaWeekly.read("RNGWHHD") { error("No request expected") } }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `skips official missing markers and collapses agreeing duplicates`() = runTest {
        val rows = month("2025-Apr", "04/04" to "-", "04/11" to "--", "04/18" to "W", "04/25" to "NA") +
            month("2025-May", "05/02" to "2.5", "05/02" to "2.50")
        val result = EiaWeekly.read("RWTC") { page(WTI, rows).encodeToByteArray() }

        assertEquals(listOf(sample("2025-05-02", 2.5)), result.readings)
    }

    @Test
    fun `rejects another product daily columns and a response without observations`() = runTest {
        val rows = month("2025-May", "05/02" to "2")
        for (html in listOf(
            page("Weekly Europe Brent Spot Price FOB (Dollars per Barrel)", rows),
            page(WTI, rows).replace("Week 1", "Monday"),
            page(WTI, month("2025-May", "05/02" to "W")),
            page(WTI, rows).replace("Release Date: 5/7/2025", "Publication date unavailable"),
        )) {
            assertTrue(runCatching { EiaWeekly.read("RWTC") { html.encodeToByteArray() } }.exceptionOrNull() is IOException)
        }
        assertTrue(runCatching { EiaWeekly.read("OTHER") { error("No request expected") } }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `rejects invalid date order corrupted numbers and conflicting duplicates`() = runTest {
        for (row in listOf(
            month("2025-Apr", "05/02" to "2"),
            month("2025-Apr", "04/31" to "2"),
            month("2025-May", "05/09" to "2"),
            month("2025-May", "05/02" to "NaN"),
            month("2025-May", "" to "2"),
            month("2025-May", "05/02" to "2", "05/02" to "3"),
        )) {
            assertTrue(runCatching { EiaWeekly.read("RWTC") { page(WTI, row).encodeToByteArray() } }.exceptionOrNull() is IOException)
        }
    }

    private fun page(title: String, rows: String) = buildString {
        val gas = title.startsWith("Henry Hub")
        appendLine("<title>$title</title><table SUMMARY='$title'><table width='675'>")
        if (!gas) appendLine("<thead>")
        append("<tr><th>Year-Month</th>")
        for (i in 1..5) append("<th>Week $i</th>")
        appendLine("</tr><tr>")
        repeat(5) { append("<th>End Date</th><th>Value</th>") }
        appendLine("</tr>")
        if (!gas) appendLine("</thead><tbody>")
        appendLine("$rows<tr><td height='5' colspan='13'></td></tr>")
        if (!gas) appendLine("</tbody>")
        appendLine("</table></table>")
        appendLine("<table><tr><td class='F2'>Release Date: 5/7/2025</td></tr>")
        appendLine("<tr><td class='F2'>Next Release Date: 5/14/2025</td></tr></table>")
    }

    private fun month(label: String, vararg weeks: Pair<String, String>) = buildString {
        appendLine("<tr><td class='B6'>&nbsp;&nbsp;$label</td>")
        for ((day, value) in weeks.toList() + List(5 - weeks.size) { "" to "" }) {
            appendLine("<td class='B5'>$day&nbsp;</td><td class='B3'>$value&nbsp;&nbsp;&nbsp;</td>")
        }
        appendLine("</tr>")
    }

    private fun sample(day: String, value: Double) = Reading(LocalDate.parse(day), value)

    private companion object {
        const val PET = "https://www.eia.gov/dnav/pet/hist/LeafHandler.ashx?n=PET"
        const val WTI = "Weekly Cushing, OK WTI Spot Price FOB (Dollars per Barrel)"
    }
}
