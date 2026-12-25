package com.neatcode.tabgreater.core.exchange.reference

import com.neatcode.tabgreater.core.exchange.awaitResponse
import com.neatcode.tabgreater.core.model.ExchangeId
import com.neatcode.tabgreater.core.model.MarketKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** A public observation on the publisher's date, never an exchange execution. */
data class Reading(
    val day: LocalDate,
    val value: Double,
    val high: Double? = null,
    val low: Double? = null,
    val open: Double? = null,
) {
    init {
        require(high == null && low == null ||
            high != null && low != null && high.isFinite() && low > 0 && value in low..high)
        require(open == null || low != null && high != null && open in low..high)
    }
}

sealed class Reference(val id: String, val label: String, val source: String, val precision: Int) {
    // Separate identity for overlays, independent of both a crypto index and its originating contract.
    val key = MarketKey.of(ExchangeId.INDICES, "REF_$id", "VALUE")

    data class Fx(val base: String, val quote: String) :
        Reference("ECB_$base$quote", "$base/$quote", "ECB", if (quote == "JPY") 3 else 5) {
        init {
            require(base != quote && base in currencies && quote in currencies)
        }
    }

    data object BroadDollar : Reference("FED_BROAD", "Broad USD", "Federal Reserve", 4)

    data object BisDollar : Reference("BIS_USD_EER", "BIS USD EER", "BIS", 2)

    data class Yield(val years: Int) : Reference("UST_${years}Y", "US ${years}Y yield", "US Treasury", 2) {
        init { require(years in setOf(2, 10, 30)) }
    }

    enum class Energy(val code: String, val title: String, val unit: String, val decimals: Int) {
        WTI("RWTC", "WTI", "USD/bbl", 2),
        BRENT("RBRTE", "Brent", "USD/bbl", 2),
        HEATING("EER_EPD2F_PF4_Y35NY_DPG", "NY heating oil", "USD/gal", 3),
    }

    data class Weekly(val series: Energy) : Reference("EIA_${series.name}", series.title, "US EIA", series.decimals)

    companion object {
        private val currencies = setOf("AUD", "BRL", "CAD", "CHF", "EUR", "GBP", "JPY", "USD")
    }
}

data class ReferenceHistory(
    val readings: List<Reading>,
    val stale: Boolean,
    val released: LocalDate? = null,
    val monthlyPrefix: List<Reading> = emptyList(),
    val partial: Boolean = false,
    val earlier: List<Reading> = emptyList(),
    val earlierSource: String? = null,
)

/**
 * Clean official macro reference series: ECB FX, Federal Reserve H.10/H.15 & Broad USD,
 * U.S. Treasury par yield curve, and U.S. EIA weekly petroleum spot averages.
 */
class ReferenceRepository internal constructor(
    private val cacheDir: File,
    private val now: () -> Long,
    private val download: suspend (String) -> ByteArray,
) {
    constructor(client: OkHttpClient, cacheDir: File) : this(cacheDir, System::currentTimeMillis, http(client))

    private val lock = Mutex()
    private val fixedLocks = ConcurrentHashMap<String, Mutex>()

    private val fxMutex = Mutex()
    private var historicalRates: Map<String, List<Reading>>? = null

    /** Shared, fixed historical windows. Network failure leaves the existing chart usable. */
    suspend fun chartHistory(reference: Reference): ReferenceHistory =
        withContext(Dispatchers.IO) {
            val timestamp = now()
            val supplement = async {
                when {
                    reference is Reference.Fx && reference.base != "EUR" && reference.quote != "EUR" ->
                        "Federal Reserve" to optional {
                            val rates = fxMutex.withLock {
                                historicalRates ?: fixed(FedHistory.FX, timestamp, parse = FedHistory::currencies)
                                    .also { historicalRates = it }
                            }
                            FedHistory.rates(reference, rates)
                        }
                    reference is Reference.Yield -> "Federal Reserve" to optional {
                        fixed(FedHistory.YIELDS, timestamp) { FedHistory.yields(reference.years, it) }
                    }
                    else -> null
                }
            }
            val base = try {
                history(reference)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                if (supplement.await()?.second.isNullOrEmpty()) throw e
                ReferenceHistory(emptyList(), stale = false, partial = true)
            }
            val (source, prior) = supplement.await() ?: return@withContext base
            val boundary = base.readings.firstOrNull()?.day ?: LocalDate.MAX
            val today = Instant.ofEpochMilli(timestamp).atZone(ZoneOffset.UTC).toLocalDate()
            val earlier = prior.takeWhile { it.day < boundary && it.day <= today }
            base.copy(
                earlier = earlier,
                earlierSource = source.takeIf { earlier.isNotEmpty() },
                partial = base.partial || earlier.isEmpty(),
            )
        }

    private suspend fun optional(block: suspend () -> List<Reading>) = try {
        block()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        emptyList()
    }

    suspend fun history(reference: Reference): ReferenceHistory = withContext(Dispatchers.IO) {
        val timestamp = now()
        val today = Instant.ofEpochMilli(timestamp).atZone(ZoneOffset.UTC).toLocalDate()
        lock.withLock {
            val pending = mutableMapOf<File, ByteArray>()
            val reused = mutableSetOf<File>()
            suspend fun load(offline: Boolean): ReferenceHistory {
                val get: suspend (String) -> ByteArray = { url ->
                    val file = cacheDir.resolve(fileName(url))
                    val fresh = timestamp - file.lastModified() in 0 until DAY
                    if (offline || file.isFile && fresh) {
                        if (!offline) reused += file
                        file.inputStream().use { it.boundedBytes(MAX_BYTES) }
                    } else {
                        download(url).also { pending[file] = it }
                    }
                }
                var released: LocalDate? = null
                val data = when (reference) {
                    is Reference.Weekly -> {
                        val table = EiaWeekly.read(reference.series.code, get)
                        released = table.released
                        table.readings
                    }
                    Reference.BroadDollar -> UsReference.broadDollar(get)
                    Reference.BisDollar -> BisRates.parse(get(BisRates.URL))
                    is Reference.Yield -> UsReference.yields(reference.years, today.year, get)
                    is Reference.Fx -> EcbRates.read(reference, get(EcbRates.URL))
                }.filter { it.day <= today }
                if (data.size < 2 || data.any { !it.value.isFinite() || it.value <= 0.0 }) {
                    throw IOException("Reference series incomplete")
                }
                return ReferenceHistory(data, stale = offline, released = released)
            }

            try {
                val result = load(offline = false)
                for ((file, bytes) in pending) {
                    runCatching { persist(file, bytes, timestamp) }
                }
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                try {
                    load(offline = true)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    reused.forEach { it.setLastModified(0) }
                    throw e
                }
            }
        }
    }

    private suspend fun <T> fixed(
        url: String, timestamp: Long, parse: (ByteArray) -> T,
    ): T = fixedLocks.getOrPut(url) { Mutex() }.withLock {
        val file = cacheDir.resolve(fileName(url))
        if (file.isFile && file.lastModified() > 0L) {
            try {
                return@withLock parse(file.inputStream().use { it.boundedBytes(MAX_BYTES) })
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                file.setLastModified(0)
            }
        }
        val bytes = download(url)
        val values = parse(bytes)
        runCatching { persist(file, bytes, timestamp) }
        values
    }

    private fun persist(file: File, bytes: ByteArray, timestamp: Long) {
        cacheDir.mkdirs()
        val tmp = File.createTempFile("public-", ".tmp", cacheDir)
        try {
            tmp.writeBytes(bytes)
            tmp.setLastModified(timestamp)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }

    private companion object {
        const val DAY = 86_400_000L
        const val MAX_BYTES = 12 * 1024 * 1024

        fun fileName(url: String) = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }

        fun http(client: OkHttpClient): suspend (String) -> ByteArray {
            val transport = client.newBuilder().callTimeout(50, TimeUnit.SECONDS)
                .followSslRedirects(false).retryOnConnectionFailure(false).build()
            return { url ->
                val request = Request.Builder().url(url).build()
                transport.newCall(request).awaitResponse { response ->
                    if (response.code != 200 || response.body.contentLength() > MAX_BYTES) {
                        throw IOException("Reference history HTTP request failed (${response.code})")
                    }
                    response.body.byteStream().boundedBytes(MAX_BYTES)
                }
            }
        }
    }
}

internal fun InputStream.boundedBytes(limit: Int): ByteArray {
    val result = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        if (n > limit - result.size()) throw IOException("Reference file too large")
        result.write(buffer, 0, n)
    }
    return result.toByteArray()
}
