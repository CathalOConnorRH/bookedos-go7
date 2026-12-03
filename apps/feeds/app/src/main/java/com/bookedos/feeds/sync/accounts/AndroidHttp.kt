// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync.accounts

import com.bookedos.feeds.core.sync.Http
import com.bookedos.feeds.core.sync.HttpRequest
import com.bookedos.feeds.core.sync.HttpResponse
import com.bookedos.feeds.core.sync.SyncException
import com.bookedos.feeds.sync.Net
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * The sync clients' network: HttpURLConnection, 30 s timeouts, gzip, a 32 MB cap, the app's user agent. Error statuses
 * come back as answers (with the error body); only a failed connection throws. Nothing here is logged: requests carry
 * passwords and sessions.
 */
object AndroidHttp : Http {
    private const val CAP = 32 * 1024 * 1024

    override fun send(request: HttpRequest): HttpResponse {
        val c = URL(request.url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = request.method
            c.connectTimeout = 30_000; c.readTimeout = 30_000
            c.instanceFollowRedirects = true
            c.useCaches = false
            c.setRequestProperty("User-Agent", Net.AGENT)
            c.setRequestProperty("Accept-Encoding", "gzip")
            for ((k, v) in request.headers) c.setRequestProperty(k, v)
            val body = request.body
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val code = c.responseCode
            val raw = (if (code >= 400) c.errorStream else c.inputStream)
            val text = raw?.let { s ->
                val input = if ("gzip".equals(c.contentEncoding, true)) GZIPInputStream(s) else s
                val out = ByteArrayOutputStream()
                input.use {
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = it.read(buf); if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > CAP) throw SyncException(code, "the answer is larger than 32 MB")
                    }
                }
                out.toString(Charsets.UTF_8.name())
            }.orEmpty()
            val headers = c.headerFields.filterKeys { it != null }.mapValues { it.value.toList() }
            return HttpResponse(code, text, headers)
        } finally {
            c.disconnect()
        }
    }
}
