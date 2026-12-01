// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** The four-part download against a local server: whole, continued from partial parts, and a server without ranges. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadTest {
    private val data = Random(7).nextBytes(20_000_017)
    private val requests = AtomicInteger()
    private var ranges = true
    /** A minimal HTTP/1.0 server: GET with an optional single Range, one request per connection. */
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { ss ->
        Thread {
            while (!ss.isClosed) {
                val sock = try { ss.accept() } catch (_: Exception) { break }
                Thread {
                    sock.use { so ->
                        val inp = so.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        var range: String? = null
                        while (true) { val l = inp.readLine() ?: break; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) range = l.substringAfter(":").trim() }
                        requests.incrementAndGet()
                        val out = so.getOutputStream()
                        if (range != null && ranges) {
                            val (a, b) = range!!.removePrefix("bytes=").split("-").let { it[0].toLong() to (it[1].ifEmpty { "${data.size - 1}" }.toLong()) }
                            out.write("HTTP/1.0 206 Partial Content\r\nContent-Length: ${b - a + 1}\r\nContent-Range: bytes $a-$b/${data.size}\r\n\r\n".toByteArray())
                            out.write(data, a.toInt(), (b - a + 1).toInt())
                        } else {
                            out.write("HTTP/1.0 200 OK\r\nContent-Length: ${data.size}\r\n\r\n".toByteArray()); out.write(data)
                        }
                        out.flush()
                    }
                }.start()
            }
        }.apply { isDaemon = true; start() }
    }
    private val url = "http://127.0.0.1:${server.localPort}/f.apk"
    private val dir = Files.createTempDirectory("dl").toFile()

    @After fun tearDown() { server.close() }

    @Test fun fourPartsMakeTheWholeFile() {
        val dest = File(dir, "a.apk")
        var last = 0L
        Device.downloadParallel(url, dest, data.size.toLong(), { done, _ -> last = done }, { false })
        assertArrayEquals(data, dest.readBytes())
        assertEquals(data.size.toLong(), last)
        assertEquals(4, requests.get())
        assertTrue(dir.listFiles()!!.all { it.name == "a.apk" })
    }

    @Test fun partialPartsAreContinued() {
        val dest = File(dir, "b.apk")
        val step = (data.size + 3) / 4
        File(dest.path + ".part0").writeBytes(data.copyOfRange(0, 1_000_000))                 // part 0 begun
        File(dest.path + ".part2").writeBytes(data.copyOfRange(2 * step, 3 * step))           // part 2 whole
        Device.downloadParallel(url, dest, data.size.toLong(), { _, _ -> }, { false })
        assertArrayEquals(data, dest.readBytes())
        assertEquals("part 2 was not fetched again", 3, requests.get())
    }

    @Test fun aServerWithoutRangesFallsBackToOneConnection() {
        ranges = false
        val dest = File(dir, "c.apk")
        Device.downloadParallel(url, dest, data.size.toLong(), { _, _ -> }, { false })
        assertArrayEquals(data, dest.readBytes())
        assertTrue(dir.listFiles()!!.none { it.name.contains(".part") })
    }
}
