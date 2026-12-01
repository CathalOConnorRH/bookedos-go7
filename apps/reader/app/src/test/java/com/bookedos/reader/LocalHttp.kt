// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A small HTTP server on this machine for tests that go through the app's own HttpURLConnection code (the JDK's own
 * server is not on the unit tests' Android classpath). Answers GET by the longest registered path prefix; counts the
 * requests to each; holds a path's answer while its latch in [held] is up.
 */
class LocalHttp : AutoCloseable {
    class Answer(val code: Int, val type: String, val body: () -> ByteArray)

    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val routes = ConcurrentHashMap<String, Answer>()
    private val count = ConcurrentHashMap<String, AtomicInteger>()
    val held = ConcurrentHashMap<String, CountDownLatch>()
    val base: String get() = "http://127.0.0.1:${socket.localPort}"

    fun serve(prefix: String, type: String, code: Int = 200, body: () -> ByteArray) { routes[prefix] = Answer(code, type, body) }
    fun hits(prefix: String) = count[prefix]?.get() ?: 0

    init {
        Thread {
            while (!socket.isClosed) {
                val s = try { socket.accept() } catch (_: Exception) { break }
                Thread {
                    s.use { c ->
                        val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val line = input.readLine() ?: return@use
                        while (true) { val h = input.readLine() ?: break; if (h.isEmpty()) break }
                        val path = line.split(' ').getOrNull(1) ?: "/"
                        val key = routes.keys.filter { path.startsWith(it) }.maxByOrNull { it.length }
                        val out = c.getOutputStream()
                        if (key == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                        count.getOrPut(key) { AtomicInteger() }.incrementAndGet()
                        held[key]?.await(10, TimeUnit.SECONDS)
                        val a = routes[key]!!; val b = a.body()
                        out.write("HTTP/1.1 ${a.code} X\r\nContent-Type: ${a.type}\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(b); out.flush()
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    override fun close() { held.values.forEach { it.countDown() }; socket.close() }
}
