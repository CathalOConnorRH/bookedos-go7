// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator.core

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.LocalDate
import java.util.Collections

/** The saved snapshot (atomic replace, interrupted writes), the updater, and the fetcher's limits. */
class RatesTest {
    private lateinit var dir: File
    private val today = LocalDate.of(2026, 11, 15)
    private fun fixture(name: String) = javaClass.getResourceAsStream("/ecb/$name")!!.readBytes()
    private val snapA = RateSnapshot(LocalDate.of(2026, 11, 12), mapOf("USD" to BigDecimal("1.08"), "JPY" to BigDecimal("160")), 5L)

    @Before fun setUp() { dir = Files.createTempDirectory("rates").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    @Test fun codecRoundTrip() {
        val back = SnapshotCodec.decode(SnapshotCodec.encode(snapA))!!
        assertEquals(snapA.date, back.date)
        assertEquals(snapA.rates, back.rates)
        assertEquals(5L, back.fetchedAtMillis)
    }

    @Test fun cutOffFileIsNeverReadAsAShortOne() {
        val text = SnapshotCodec.encode(snapA)
        for (cut in listOf(text.length - 7, text.lastIndexOf("JPY"), 10, 0)) assertNull("cut at $cut", SnapshotCodec.decode(text.substring(0, cut)))
    }

    @Test fun interruptedCacheWriteKeepsTheOldSnapshot() {
        SnapshotFile(dir).write(snapA)
        val newer = snapA.copy(date = LocalDate.of(2026, 11, 13), rates = mapOf("USD" to BigDecimal("1.09")))
        val crashing = SnapshotFile(dir) { throw IOException("power cut before the rename") }
        try { crashing.write(newer) } catch (_: IOException) {}
        assertEquals(snapA.date, SnapshotFile(dir).read()!!.date)
        // a half-written temporary file left behind is ignored, and the next write replaces it
        File(dir, "rates.txt.tmp").writeText("bookedcalculator-rates 1\nsource ECB\ndate 2026-11-1")
        assertEquals(snapA.date, SnapshotFile(dir).read()!!.date)
        SnapshotFile(dir).write(newer)
        assertEquals(newer.date, SnapshotFile(dir).read()!!.date)
        assertFalse(File(dir, "rates.txt.tmp").exists())
    }

    @Test fun updaterReplacesOnlyWithAValidSnapshot() {
        val store = SnapshotFile(dir).also { it.write(snapA) }
        val good = RateUpdater({ fixture("normal.xml") }, store, { 9L }, { today }).update()
        assertTrue(good is RateUpdater.Outcome.Updated)
        assertEquals(29, store.read()!!.rates.size)

        val bad = RateUpdater({ fixture("duplicate.xml") }, store, { 10L }, { today }).update()
        assertTrue(bad is RateUpdater.Outcome.Failed)
        assertEquals("USD listed twice", (bad as RateUpdater.Outcome.Failed).reason)
        assertEquals("saved rates kept", 29, bad.kept!!.rates.size)

        val offline = RateUpdater({ throw IOException("No connection") }, store, { 11L }, { today }).update()
        assertEquals(29, (offline as RateUpdater.Outcome.Failed).kept!!.rates.size)
    }

    @Test fun onlyTheFeedUrlIsEverFetched() {
        val log = Collections.synchronizedList(ArrayList<String>())
        val store = SnapshotFile(dir)
        val fetchers = listOf<FeedFetcher>(
            FeedFetcher { log += it; fixture("normal.xml") },
            FeedFetcher { log += it; fixture("malformed-rate.xml") },
            FeedFetcher { log += it; throw IOException("timeout") },
        )
        for (f in fetchers) repeat(2) { RateUpdater(f, store, { 1L }, { today }).update() }
        assertEquals(6, log.size)
        assertEquals(setOf(RateUpdater.FEED_URL), log.toSet())
        assertEquals("https://www.ecb.europa.eu/stats/eurofxref/eurofxref-hist-90d.xml", RateUpdater.FEED_URL)
    }
}

/** HttpsFeedFetcher against a server on this machine (plain HTTP, allowed only by the test constructor). */
class FetcherTest {
    private lateinit var server: HttpServer
    private val seen = Collections.synchronizedList(ArrayList<String>())
    private val headers = Collections.synchronizedList(ArrayList<Map<String, List<String>>>())
    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun route(path: String, h: (com.sun.net.httpserver.HttpExchange) -> kotlin.Unit) = server.createContext(path) { ex ->
            seen += ex.requestURI.path; headers += ex.requestHeaders.toMap(); h(ex); ex.close()
        }
        route("/feed") { ex -> val b = "hello".toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.write(b) }
        route("/big") { ex -> ex.sendResponseHeaders(200, 0); val chunk = ByteArray(64 * 1024); repeat(40) { ex.responseBody.write(chunk) } }
        route("/redirect") { ex -> ex.responseHeaders.add("Location", url("/elsewhere")); ex.sendResponseHeaders(302, -1) }
        route("/elsewhere") { ex -> ex.sendResponseHeaders(200, -1) }
        route("/missing") { ex -> ex.sendResponseHeaders(404, -1) }
        route("/slow") { ex -> ex.sendResponseHeaders(200, 0); repeat(30) { ex.responseBody.write('x'.code); ex.responseBody.flush(); Thread.sleep(100) } }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private fun fail(f: FeedFetcher, u: String): String? = try { f.fetch(u); null } catch (e: IOException) { e.message }

    @Test fun fetchesWithAPlainUserAgentAndNothingElse() {
        val f = HttpsFeedFetcher.forTests(FetchLimits())
        assertEquals("hello", String(f.fetch(url("/feed"))))
        val h = headers.single()
        assertEquals(listOf("BookedCalculator"), h["User-agent"])
        assertNull(h["Cookie"])
        assertEquals(listOf("/feed"), seen)
    }

    @Test fun sizeCapStopsTheDownload() {
        assertEquals("Feed too large", fail(HttpsFeedFetcher.forTests(FetchLimits()), url("/big")))
    }

    @Test fun redirectsAreRefusedNotFollowed() {
        assertEquals("Redirect refused", fail(HttpsFeedFetcher.forTests(FetchLimits()), url("/redirect")))
        assertEquals(listOf("/redirect"), seen)
    }

    @Test fun errorsAreReported() {
        assertEquals("Server answered 404", fail(HttpsFeedFetcher.forTests(FetchLimits()), url("/missing")))
    }

    @Test fun totalDeadline() {
        val start = System.nanoTime()
        assertEquals("Took too long", fail(HttpsFeedFetcher.forTests(FetchLimits(totalMs = 600)), url("/slow")))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2500)
    }

    @Test fun productionFetcherIsHttpsOnly() {
        val log = ArrayList<String>()
        assertEquals("Only HTTPS", fail(HttpsFeedFetcher(onRequest = { log += it }), url("/feed")))
        assertTrue("nothing was requested", log.isEmpty() && seen.isEmpty())
    }
}
