// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.Timer
import kotlin.concurrent.schedule

/** The saved snapshot as text, with a count at the end so a cut-off file is never read as a short one. */
object SnapshotCodec {
    private const val HEADER = "bookedcalculator-rates 1"

    fun encode(s: RateSnapshot): String = buildString {
        append(HEADER).append('\n')
        append("source ").append(s.source).append('\n')
        append("date ").append(s.date).append('\n')
        append("fetched ").append(s.fetchedAtMillis).append('\n')
        for ((k, v) in s.rates.toSortedMap()) append(k).append(' ').append(v.toPlainString()).append('\n')
        append("end ").append(s.rates.size).append('\n')
    }

    fun decode(text: String): RateSnapshot? = try {
        val lines = text.split('\n').filter { it.isNotEmpty() }
        require(lines.size >= 5 && lines[0] == HEADER)
        val source = lines[1].removePrefix("source ").also { require(lines[1].startsWith("source ")) }
        val date = LocalDate.parse(lines[2].removePrefix("date "))
        val fetched = lines[3].removePrefix("fetched ").toLong()
        val end = lines.last()
        require(end.startsWith("end "))
        val n = end.removePrefix("end ").toInt()
        val body = lines.subList(4, lines.size - 1)
        require(body.size == n && n > 0)
        val rates = LinkedHashMap<String, BigDecimal>()
        for (l in body) {
            val (k, v) = l.split(' ').also { require(it.size == 2) }
            val bd = BigDecimal(v)
            require(k.length == 3 && bd.signum() > 0 && !rates.containsKey(k))
            rates[k] = bd
        }
        RateSnapshot(date, rates, fetched, source)
    } catch (_: Exception) { null }
}

/**
 * The one saved snapshot, replaced atomically: written to a temporary file in the same folder, flushed to the disk,
 * then renamed over the old one. A write cut short (power off, process killed) leaves the old snapshot as it was.
 */
class SnapshotFile(private val dir: File, private val beforeRename: () -> kotlin.Unit = {}) {
    private val file get() = File(dir, "rates.txt")
    private val tmp get() = File(dir, "rates.txt.tmp")

    fun read(): RateSnapshot? = if (file.isFile) SnapshotCodec.decode(file.readText()) else null

    @Throws(IOException::class)
    fun write(s: RateSnapshot) {
        dir.mkdirs()
        FileOutputStream(tmp).use { out ->
            out.write(SnapshotCodec.encode(s).toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        beforeRename()
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

/** Fetches one URL's body. The only network code in the app. */
fun interface FeedFetcher {
    @Throws(IOException::class)
    fun fetch(url: String): ByteArray
}

/** The plan's limits: 10 s to connect, 10 s between reads, 20 s in all, 1 MiB. */
data class FetchLimits(val connectMs: Int = 10_000, val readMs: Int = 10_000, val totalMs: Long = 20_000, val maxBytes: Int = 1 shl 20)

/**
 * HTTPS GET with the plan's limits: no redirects followed, no caches, no cookies, a plain "BookedCalculator" user
 * agent and nothing else of the user's. [onRequest] sees every URL before it is opened (the request-log test).
 */
class HttpsFeedFetcher internal constructor(
    private val limits: FetchLimits,
    private val allowPlainHttp: Boolean,
    private val onRequest: (String) -> kotlin.Unit,
) : FeedFetcher {
    constructor(limits: FetchLimits = FetchLimits(), onRequest: (String) -> kotlin.Unit = {}) : this(limits, false, onRequest)

    override fun fetch(url: String): ByteArray {
        val u = java.net.URI(url).toURL()
        if (u.protocol != "https" && !(allowPlainHttp && u.protocol == "http")) throw IOException("Only HTTPS")
        onRequest(url)
        val c = u.openConnection() as HttpURLConnection
        val deadline = System.nanoTime() + limits.totalMs * 1_000_000
        val watchdog = Timer("rates-deadline", true)
        watchdog.schedule(limits.totalMs) { c.disconnect() }
        try {
            c.connectTimeout = limits.connectMs
            c.readTimeout = limits.readMs
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.requestMethod = "GET"
            c.setRequestProperty("User-Agent", "BookedCalculator")
            c.setRequestProperty("Accept", "application/xml, text/xml")
            val code = c.responseCode
            if (code in 300..399) throw IOException("Redirect refused")
            if (code != 200) throw IOException("Server answered $code")
            val declared = c.contentLengthLong
            if (declared > limits.maxBytes) throw IOException("Feed too large")
            val out = ByteArrayOutputStream()
            c.inputStream.use { inp ->
                val buf = ByteArray(8192)
                while (true) {
                    if (System.nanoTime() > deadline) throw IOException("Took too long")
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > limits.maxBytes) throw IOException("Feed too large")
                }
            }
            if (System.nanoTime() > deadline) throw IOException("Took too long")
            return out.toByteArray()
        } catch (e: IOException) {
            if (System.nanoTime() > deadline) throw IOException("Took too long")
            throw e
        } finally {
            watchdog.cancel()
            c.disconnect()
        }
    }

    companion object {
        internal fun forTests(limits: FetchLimits, onRequest: (String) -> kotlin.Unit = {}) = HttpsFeedFetcher(limits, true, onRequest)
    }
}

/**
 * One update: fetch the feed, validate it whole, then replace the saved snapshot. A failure of any step leaves the
 * saved rates as they were ("Update failed; saved rates kept"). No retries: one call, one request.
 */
class RateUpdater(
    private val fetcher: FeedFetcher,
    private val store: SnapshotFile,
    private val now: () -> Long,
    private val todayInFrankfurt: () -> LocalDate,
    private val history: HistoryFile? = null,
) {
    sealed class Outcome {
        data class Updated(val snapshot: RateSnapshot) : Outcome()
        data class Failed(val reason: String, val kept: RateSnapshot?) : Outcome()
    }

    fun update(): Outcome {
        val bytes = try { fetcher.fetch(FEED_URL) } catch (e: IOException) {
            return Outcome.Failed(e.message ?: "No connection", store.read())
        }
        val days = try { EcbParser.parseDays(bytes, todayInFrankfurt(), now()) } catch (e: EcbParser.Invalid) {
            return Outcome.Failed(e.message ?: "Bad feed", store.read())
        }
        val snap = days.last()
        // the chart's days: kept apart, so a failed history write never costs the new rates
        history?.let { h -> runCatching { h.write(h.read().apply { merge(days.associate { it.date to it.rates }) }) } }
        return try { store.write(snap); Outcome.Updated(snap) } catch (e: IOException) {
            Outcome.Failed("Could not save the rates", store.read())
        }
    }

    companion object {
        /** The last 90 days of rates, today's included (69 KB, 2026-11-18): one request gives the rates and the chart. */
        const val FEED_URL = "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-hist-90d.xml"
        /** Every working day since 1999 (a 643 KB zip), fetched only for the 1Y, 5Y and Max charts. */
        const val HISTORY_URL = "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-hist.zip"
        val FRANKFURT: java.time.ZoneId = java.time.ZoneId.of("Europe/Berlin")
    }
}
