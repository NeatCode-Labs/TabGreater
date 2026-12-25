package com.neatcode.tabgreater.core.exchange.reference

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BisRatesTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `stream-parses BIS WS_EER bulk flat ZIP, filters to D N B US, sorts chronologically, and stays independent of DXY`() = runBlocking {
        val csv = """
            STRUCTURE,STRUCTURE_ID,ACTION,FREQ:Frequency,EER_TYPE:Type,EER_BASKET:Basket,REF_AREA:Reference area,TIME_PERIOD:Time period or range,OBS_VALUE:Observation Value,OBS_STATUS:Observation Status
            dataflow,BIS:WS_EER(1.0): Effective exchange rates,I,,N: Nominal,B: Broad (64 economies),US: United States,,,
            dataflow,BIS:WS_EER(1.0): Effective exchange rates,I,D: Daily,N: Nominal,B: Broad (64 economies),US: United States,2025-01-03,112.45,A: Normal value
            dataflow,BIS:WS_EER(1.0): Effective exchange rates,I,D: Daily,N: Nominal,B: Broad (64 economies),US: United States,2025-01-02,,M: Missing
            dataflow,BIS:WS_EER(1.0): Effective exchange rates,I,D: Daily,N: Nominal,B: Broad (64 economies),US: United States,2025-01-01,111.80,A: Normal value
            dataflow,BIS:WS_EER(1.0): Effective exchange rates,I,D: Daily,N: Nominal,B: Broad (64 economies),US: United States,2025-01-04,NaN,M: Missing
            dataflow,BIS:WS_EER(1.0): Effective exchange rates,I,M: Monthly,N: Nominal,B: Broad (64 economies),US: United States,2025-01,999.00,A: Normal value
            dataflow,BIS:WS_EER(1.0): Effective exchange rates,I,D: Daily,R: Real,B: Broad (64 economies),US: United States,2025-01-05,888.00,A: Normal value
            dataflow,BIS:WS_EER(1.0): Effective exchange rates,I,D: Daily,N: Nominal,N: Narrow (27 economies),US: United States,2025-01-05,777.00,A: Normal value
            dataflow,BIS:WS_EER(1.0): Effective exchange rates,I,D: Daily,N: Nominal,B: Broad (64 economies),XM: Euro area,2025-01-05,666.00,A: Normal value
            dataflow,BIS:WS_EER(1.0): Effective exchange rates,I,D: Daily,N: Nominal,B: Broad (64 economies),AU: Australia,2025-01-05,555.00,A: Normal value
        """.trimIndent()
        val zip = zipOf("WS_EER_csv_flat.csv" to csv)

        val repo = ReferenceRepository(
            cacheDir = temp.newFolder("bis-cache"),
            now = { LocalDate.of(2025, 1, 10).toEpochDay() * 86_400_000L },
            download = { url ->
                assertEquals(BisRates.URL, url)
                assertTrue(url.startsWith("https://data.bis.org/"))
                zip
            },
        )

        val history = repo.history(Reference.BisDollar)
        assertFalse(history.stale)
        assertEquals(
            listOf(
                Reading(LocalDate.of(2025, 1, 1), 111.80),
                Reading(LocalDate.of(2025, 1, 3), 112.45),
            ),
            history.readings,
        )
        assertNotEquals(Reference.BroadDollar.key, Reference.BisDollar.key)
        assertFalse(Reference.BisDollar.label.contains("DXY", ignoreCase = true))
        assertTrue(BisRates.ATTRIBUTION.contains("BIS"))
        assertTrue(BisRates.NON_ENDORSEMENT.contains("endorse", ignoreCase = true))
    }

    @Test
    fun `throws IOException when BIS ZIP has no matching daily US Nominal Broad rows or no CSV entry`() {
        val noMatchesZip = zipOf(
            "WS_EER_csv_flat.csv" to """
                STRUCTURE,FREQ:Frequency,EER_TYPE:Type,EER_BASKET:Basket,REF_AREA:Reference area,TIME_PERIOD:Time period or range,OBS_VALUE:Observation Value
                dataflow,D: Daily,N: Nominal,B: Broad (64 economies),XM: Euro area,2025-01-01,100.50
            """.trimIndent(),
        )
        assertThrows(IOException::class.java) { BisRates.parse(noMatchesZip) }

        val noCsvZip = zipOf("README.txt" to "not a csv")
        assertThrows(IOException::class.java) { BisRates.parse(noCsvZip) }
    }

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
