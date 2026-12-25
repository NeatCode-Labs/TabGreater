package com.neatcode.tabgreater.core.exchange.reference

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

class ReferenceRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val usd = Reference.Fx("EUR", "USD")
    private val jpy = Reference.Fx("USD", "JPY")

    private fun archive(extra: String = "") = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use {
            it.putNextEntry(ZipEntry("eurofxref-hist.csv"))
            it.write(("Date,JPY,USD,CAD,\n2026-03-05,180,1.20,1.45,\n" +
                "2026-03-04,N/A,1.22,1.42,\n2026-03-03,154,1.10,1.43,\n$extra").toByteArray())
            it.closeEntry()
        }
    }.toByteArray()

    @Test fun invalidFedSupplementCannotReplaceOrHideTheCurrentEcbRates() = runTest {
        val dir = folder.newFolder()
        val repo = ReferenceRepository(dir, System::currentTimeMillis) {
            when (it) {
                EcbRates.URL -> archive()
                FedHistory.FX -> byteArrayOf(1)
                else -> error("Unexpected URL")
            }
        }
        val result = repo.chartHistory(jpy)
        assertTrue(result.partial)
        assertTrue(result.earlier.isEmpty())
        assertEquals(2, result.readings.size)
        assertFalse(repo.chartHistory(usd).partial)
        assertEquals(1, dir.listFiles()?.size)
    }

    @Test fun ecbOnlyComputesQuotesWithTwoMatchingDates() {
        val zip = archive()
        assertEquals(listOf(1.1, 1.22, 1.2), EcbRates.read(usd, zip).map { it.value })
        val cross = EcbRates.read(jpy, zip)
        assertEquals(listOf(3, 5), cross.map { it.day.dayOfMonth })
        assertEquals(140.0, cross.first().value, 1e-10)
        assertEquals(150.0, cross.last().value, 1e-10)
        assertEquals(1.1 / 1.43, EcbRates.read(Reference.Fx("CAD", "USD"), zip).first().value, 1e-10)
        assertThrows(IOException::class.java) { EcbRates.read(Reference.Fx("GBP", "USD"), zip) }
        assertThrows(IOException::class.java) { EcbRates.read(usd, archive("2026-03-05,0,1.5,1.3,")) }
        assertThrows(IOException::class.java) { EcbRates.read(jpy, archive("2026-03-06,153,0,1.3,")) }
        assertThrows(IOException::class.java) { EcbRates.read(usd, "blocked".toByteArray()) }
    }

    @Test fun crossRatesShareOneRequestAndCanReopenOffline() = runTest {
        val day = 86_400_000L
        var now = LocalDate.parse("2026-03-06").toEpochDay() * day
        var calls = 0
        val directory = folder.newFolder()
        val repo = ReferenceRepository(directory, { now }) {
            assertEquals(EcbRates.URL, it)
            calls++
            archive()
        }
        val histories = listOf(usd, jpy, usd).map { async { repo.history(it) } }.awaitAll()
        assertEquals(1, calls)
        assertEquals(listOf(3, 2, 3), histories.map { it.readings.size })
        val offline = ReferenceRepository(directory, { now }) { throw IOException("offline") }
        assertFalse(offline.history(usd).stale)
        now += day
        assertTrue(offline.history(jpy).stale)
        val invalid = ReferenceRepository(directory, { now }) { "proxy".toByteArray() }
        assertEquals(histories.first().readings, invalid.history(usd).readings)
        assertEquals(histories.first().readings, offline.history(usd).readings)
        assertFalse(repo.history(jpy).stale)
        assertEquals(2, calls)
    }

    @Test fun failedFirstRequestIsRetryableAndDoesNotSaveIncompleteArchives() = runTest {
        val dir = folder.newFolder()
        var tries = 0
        val repo = ReferenceRepository(dir, { LocalDate.parse("2026-03-04").toEpochDay() * 86_400_000L }) {
            if (++tries == 1) "no".toByteArray() else archive()
        }
        assertTrue(runCatching { repo.history(usd) }.exceptionOrNull() is IOException)
        assertTrue(dir.listFiles()!!.isEmpty())
        assertEquals(listOf(3, 4), repo.history(usd).readings.map { it.day.dayOfMonth })
        assertEquals(2, tries)
    }

    @Test fun retryRepairsCorruptCacheWithoutDiscardingTheOfflineCopy() = runTest {
        val dir = folder.newFolder()
        val timestamp = LocalDate.parse("2026-03-06").toEpochDay() * 86_400_000L
        var calls = 0
        val repo = ReferenceRepository(dir, { timestamp }) { calls++; archive() }
        val original = repo.history(usd)
        val file = dir.listFiles()!!.single()
        file.writeText("interrupted")
        file.setLastModified(timestamp)
        assertTrue(runCatching { repo.history(usd) }.exceptionOrNull() is IOException)
        assertTrue(file.isFile)
        assertEquals(original.readings, repo.history(usd).readings)
        assertEquals(2, calls)
    }

    @Test fun downloadedAndExtractedBytesAreBounded() {
        val bytes = ByteArray(72)
        assertEquals(72, bytes.inputStream().boundedBytes(72).size)
        assertThrows(IOException::class.java) { bytes.inputStream().boundedBytes(71) }
    }
}
