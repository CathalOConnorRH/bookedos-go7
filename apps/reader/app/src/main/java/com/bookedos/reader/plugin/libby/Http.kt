// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The plugin's one door to the network, an interface so the tests can put a fake behind it: nothing in the test suite
 * ever reaches Libby. JSON in and out; files for downloads.
 */
interface Http {
    class Request(val method: String, val url: String, val headers: Map<String, String> = emptyMap(), val json: String? = null)
    /** [location] is the Location header of a redirect, which [send] does not follow. */
    class Response(val code: Int, val body: String, val location: String? = null)

    fun send(r: Request): Response

    /** [url] into [dest], following redirects, with no account header; [progress] gets bytes so far and the total (-1). */
    fun download(url: String, dest: File, progress: (Long, Long) -> Unit)

    companion object {
        /**
         * [input] into [dest], where the server said it is [total] bytes (its Content-Length; -1 when it did not). A body
         * that ends short of that, or runs past it, is a cut or garbled download rather than a book: it is refused, so
         * half a file is never added to the library.
         */
        fun save(input: InputStream, dest: File, total: Long, progress: (Long, Long) -> Unit): Long {
            var done = 0L
            FileOutputStream(dest).use { o ->
                val buf = ByteArray(64 * 1024); var n: Int
                while (input.read(buf).also { n = it } > 0) { o.write(buf, 0, n); done += n; progress(done, total) }
            }
            if (total > 0 && done != total) throw LibbyApi.LibbyError(0, "", "The download stopped part way. Try again.")
            return done
        }
    }
}

/** The real one: HttpURLConnection, https only (the app allows plain http for a home Calibre server, this never needs it). */
class UrlHttp(private val userAgent: String) : Http {

    override fun send(r: Http.Request): Http.Response {
        require(r.url.startsWith("https://")) { "Libby is only reached over https" }
        val c = (URL(r.url).openConnection() as HttpURLConnection).apply {
            requestMethod = r.method
            connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = false
            setRequestProperty("User-Agent", userAgent)
            r.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (r.json != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write(r.json.toByteArray()) }
            }
        }
        try {
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val body = stream?.use { String(it.readBytes()) } ?: ""
            return Http.Response(code, body, c.getHeaderField("Location"))
        } finally { c.disconnect() }
    }

    override fun download(url: String, dest: File, progress: (Long, Long) -> Unit) {
        var u = url; var hops = 0
        while (true) {
            require(u.startsWith("https://")) { "Libby downloads are only fetched over https" }
            val c = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = false
                setRequestProperty("User-Agent", userAgent); setRequestProperty("Accept", "*/*")
            }
            try {
                val code = c.responseCode
                if (code in 300..399 && hops < 5) { u = c.getHeaderField("Location") ?: error("a redirect without a location"); hops++; continue }
                if (code !in 200..299) throw LibbyApi.LibbyError(code, "", "The download was refused (HTTP $code).")
                c.inputStream.use { i -> Http.save(i, dest, c.contentLengthLong, progress) }
                return
            } finally { c.disconnect() }
        }
    }
}
