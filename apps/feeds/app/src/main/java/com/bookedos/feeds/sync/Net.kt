// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** One HTTP answer: [status] 200 with bytes, 304 not modified, or an error status. [url] is where it ended after redirects. */
class Answer(val status: Int, val url: String, val bytes: ByteArray, val contentType: String?, val etag: String, val lastModified: String)

class NetError(val status: Int, message: String) : IOException(message)

/** The network as the refresh sees it; tests answer from fixtures. */
fun interface Fetcher {
    fun get(url: String, etag: String, lastModified: String): Answer
}

/**
 * HttpURLConnection with what feeds need: conditional GET (ETag, Last-Modified), gzip, redirects across http and https
 * (HttpURLConnection follows only same-protocol ones) up to 6, 20 s timeouts, a 12 MB cap, and a plain user agent.
 */
object Net : Fetcher {
    const val AGENT = "Feeds/0.1 (BookedOS; e-ink RSS reader)"
    /** A site's cookies from the sign-in web view (SignInScreen), sent only to that site; set by the app at start. */
    @Volatile var cookies: (String) -> String? = { null }
    private const val CAP = 12 * 1024 * 1024

    override fun get(url: String, etag: String, lastModified: String): Answer {
        var target = url
        repeat(7) {
            val c = URL(target).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 20_000; c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", AGENT)
                c.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/feed+json, application/xml;q=0.9, text/xml;q=0.9, text/html;q=0.8, */*;q=0.5")
                c.setRequestProperty("Accept-Encoding", "gzip")
                if (etag.isNotEmpty()) c.setRequestProperty("If-None-Match", etag)
                if (lastModified.isNotEmpty()) c.setRequestProperty("If-Modified-Since", lastModified)
                try { cookies(target)?.takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("Cookie", it) } } catch (_: Exception) {}
                val code = c.responseCode
                if (code in 300..399 && code != 304) {
                    val loc = c.getHeaderField("Location") ?: throw NetError(code, "redirect without a place")
                    target = URL(URL(target), loc).toString(); return@repeat
                }
                if (code == 304) return Answer(304, target, ByteArray(0), c.contentType, etag, lastModified)
                if (code !in 200..299) throw NetError(code, "the server answered $code")
                val raw = c.inputStream
                val input = if ("gzip".equals(c.contentEncoding, true)) GZIPInputStream(raw) else raw
                val out = ByteArrayOutputStream()
                input.use { s ->
                    val buf = ByteArray(16384)
                    while (true) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > CAP) throw NetError(0, "larger than 12 MB") }
                }
                return Answer(code, target, out.toByteArray(), c.contentType, c.getHeaderField("ETag") ?: "", c.getHeaderField("Last-Modified") ?: "")
            } finally { c.disconnect() }
        }
        throw NetError(0, "too many redirects")
    }
}
