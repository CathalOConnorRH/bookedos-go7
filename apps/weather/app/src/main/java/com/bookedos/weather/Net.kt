// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather

import com.bookedos.weather.core.Policy
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection

/** A failed request: the HTTP [code] (0 when none came back), [offline] when no network answered, [retryAt] from Retry-After. */
class NetError(val code: Int, msg: String, val offline: Boolean = false, val retryAt: Long? = null, val unanswered: Boolean = false) : IOException(msg)

/** Something that fetches a URL's text; the tests put fixtures behind it. */
fun interface Fetcher {
    @Throws(NetError::class)
    fun get(url: String, accept: String): String
}

/**
 * HTTPS only, 10 s to connect and 10 s to read, the plain user agent "BookedWeather", no cookies, no cache, no
 * redirects (a provider's link to another host is never followed), and at most 2 MB read: a larger answer is refused.
 */
object Http : Fetcher {
    override fun get(url: String, accept: String): String = String(bytes(url, accept), Charsets.UTF_8)

    /** The same request, the answer as bytes (map tiles). */
    fun bytes(url: String, accept: String): ByteArray {
        val u = URL(url)
        if (u.protocol != "https") throw NetError(0, "not https")
        Addresses.working(u.host)?.let { ip -> runCatching { return Addresses.get(u, ip, accept) } }
        try { return direct(u, accept) }
        catch (e: NetError) {
            android.util.Log.w("BookedWeather", "${u.host}: ${e.message} (unanswered ${e.unanswered})")
            if (!e.unanswered) throw e
            // the server's address the system gave did not answer (2026-12-02: one of api.open-meteo.com's two addresses
            // was down for hours and the router kept handing it out): its other addresses, then the error as before
            val ips = Addresses.others(u.host)
            android.util.Log.w("BookedWeather", "${u.host}: trying its other addresses $ips")
            for (ip in ips) try { return Addresses.get(u, ip, accept).also { Addresses.remember(u.host, ip) } }
                catch (x: Exception) { android.util.Log.w("BookedWeather", "${u.host} at $ip: ${x.javaClass.simpleName} ${x.message}") }
            throw e
        }
    }

    private fun direct(u: URL, accept: String): ByteArray {
        val c = try { u.openConnection() as HttpsURLConnection } catch (e: IOException) { throw NetError(0, "open failed", offline = true) }
        try {
            c.connectTimeout = Policy.TIMEOUT_MS
            c.readTimeout = Policy.TIMEOUT_MS
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.setRequestProperty("User-Agent", Policy.USER_AGENT)
            c.setRequestProperty("Accept", accept)
            val code = try { c.responseCode } catch (e: IOException) { throw failure(e) }
            if (code == 429 || code == 503) throw NetError(code, "busy", retryAt = Policy.retryAfter(c.getHeaderField("Retry-After"), System.currentTimeMillis()))
            if (code !in 200..299) { runCatching { c.errorStream?.let { read(it) } }; throw NetError(code, "HTTP $code") }
            return try { read(c.inputStream) } catch (e: NetError) { throw e } catch (e: IOException) { throw failure(e) }
        } finally {
            c.disconnect()
        }
    }

    private fun failure(e: IOException): NetError = when (e) {
        is UnknownHostException -> NetError(0, "no connection", offline = true)
        is ConnectException -> NetError(0, "no connection", offline = true, unanswered = true)
        is SocketTimeoutException -> NetError(0, "timed out", unanswered = e.message?.contains("connect", ignoreCase = true) == true)
        else -> NetError(0, e.javaClass.simpleName)
    }

    internal fun read(s: InputStream): ByteArray = s.use {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = it.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > Policy.MAX_BYTES) throw NetError(0, "answer too large")
        }
        out.toByteArray()
    }
}

/**
 * The default network, watched only while a page is shown (agreed plan 2026-11-30, "Wake"): [start] registers the
 * callback, [stop] removes it; [state] is the immediate check that closes the race with registering. The handle names
 * a network, so repeated callbacks for the same one can be told apart from a new one. Usable means it reaches the
 * internet and the system validated it; an explicit Update tries any network that claims the internet.
 */
interface NetWatch {
    fun state(): Pair<Long?, Boolean>
    fun start(ctx: android.content.Context, onChange: (network: Long?, usable: Boolean) -> Unit)
    fun stop()
}

object SystemNetWatch : NetWatch {
    private var cm: android.net.ConnectivityManager? = null
    private var cb: android.net.ConnectivityManager.NetworkCallback? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun usable(c: android.net.NetworkCapabilities?): Boolean =
        c != null && c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    override fun state(): Pair<Long?, Boolean> {
        val m = cm ?: return null to false
        val n = m.activeNetwork ?: return null to false
        return n.networkHandle to usable(m.getNetworkCapabilities(n))
    }

    override fun start(ctx: android.content.Context, onChange: (Long?, Boolean) -> Unit) {
        stop()
        val m = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        cm = m
        val c = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: android.net.Network, caps: android.net.NetworkCapabilities) {
                val h = n.networkHandle; val u = usable(caps); main.post { if (cb === this) onChange(h, u) }
            }
            override fun onLost(n: android.net.Network) { main.post { if (cb === this) onChange(null, false) } }
        }
        cb = c
        runCatching { m.registerDefaultNetworkCallback(c) }.onFailure { cb = null }
    }

    override fun stop() {
        val c = cb ?: return
        cb = null
        runCatching { cm?.unregisterNetworkCallback(c) }
    }
}


/**
 * A server's other addresses, for when the one the system's lookup gave does not answer. The system's own list first,
 * then one DNS-over-HTTPS lookup at Cloudflare's 1.1.1.1 (it sees the server's name, never the place). The request then
 * goes to that address with the server's name for TLS (SNI) and the certificate checked against the name, exactly as a
 * normal request; an address that worked is used first for the next half hour.
 */
object Addresses {
    private const val KEEP_MS = 30 * 60_000L
    private val good = HashMap<String, Pair<String, Long>>()

    fun working(host: String): String? = synchronized(good) { good[host]?.takeIf { System.currentTimeMillis() < it.second }?.first }
    fun remember(host: String, ip: String) = synchronized(good) { good[host] = ip to System.currentTimeMillis() + KEEP_MS }

    fun others(host: String): List<String> {
        val sys = runCatching { java.net.InetAddress.getAllByName(host).filterIsInstance<java.net.Inet4Address>().map { it.hostAddress!! } }.getOrDefault(emptyList())
        val doh = runCatching { doh(host) }.getOrDefault(emptyList())
        // the system's first address is the one that just failed; every other address the system or the public lookup knows
        return (sys.drop(1) + doh.filter { it != sys.firstOrNull() } + sys.take(1)).distinct()
    }

    private fun doh(host: String): List<String> {
        val c = URL("https://1.1.1.1/dns-query?name=" + java.net.URLEncoder.encode(host, "UTF-8") + "&type=A").openConnection() as HttpsURLConnection
        try {
            c.connectTimeout = 5_000; c.readTimeout = 5_000; c.useCaches = false; c.instanceFollowRedirects = false
            c.setRequestProperty("Accept", "application/dns-json")
            if (c.responseCode != 200) return emptyList()
            val body = String(Http.read(c.inputStream), Charsets.UTF_8)
            return Regex("\"type\"\\s*:\\s*1\\s*,[^}]*\"data\"\\s*:\\s*\"(\\d+\\.\\d+\\.\\d+\\.\\d+)\"").findAll(body).map { it.groupValues[1] }.toList()
        } finally { c.disconnect() }
    }

    /** One GET to [ip] for [u]'s host: TLS with the host name (SNI) and the certificate checked for it, HTTP/1.1. */
    fun get(u: URL, ip: String, accept: String): ByteArray {
        val host = u.host
        val raw = java.net.Socket()
        try {
            raw.connect(java.net.InetSocketAddress(ip, if (u.port > 0) u.port else 443), 5_000)
            raw.soTimeout = Policy.TIMEOUT_MS
            val ssl = (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory).createSocket(raw, host, 443, true) as javax.net.ssl.SSLSocket
            ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS"; serverNames = listOf(javax.net.ssl.SNIHostName(host)) }
            ssl.startHandshake()
            val path = (u.path.ifEmpty { "/" }) + (u.query?.let { "?$it" } ?: "")
            ssl.outputStream.write(("GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: ${Policy.USER_AGENT}\r\nAccept: $accept\r\n" +
                "Accept-Encoding: identity\r\nConnection: close\r\n\r\n").toByteArray())
            ssl.outputStream.flush()
            return Response.parse(ssl.inputStream)
        } catch (e: NetError) { throw e
        } catch (e: IOException) { throw NetError(0, "address $ip: ${e.javaClass.simpleName}")
        } finally { runCatching { raw.close() } }
    }
}

/** An HTTP/1.1 answer read off a socket: the status, the headers, a body by length, in chunks or to the end. */
object Response {
    fun parse(input: InputStream): ByteArray {
        val s = java.io.BufferedInputStream(input)
        fun line(): String { val b = ByteArrayOutputStream(); while (true) { val c = s.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) b.write(c) }; return b.toString("ISO-8859-1") }
        val status = line().split(" ")
        val code = status.getOrNull(1)?.toIntOrNull() ?: throw NetError(0, "no status")
        val headers = HashMap<String, String>()
        while (true) { val l = line(); if (l.isEmpty()) break; val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
        if (code == 429 || code == 503) throw NetError(code, "busy", retryAt = Policy.retryAfter(headers["retry-after"], System.currentTimeMillis()))
        if (code !in 200..299) throw NetError(code, "HTTP $code")
        val out = ByteArrayOutputStream()
        fun take(n: Int) { var left = n; val buf = ByteArray(16 * 1024); while (left > 0) { val r = s.read(buf, 0, minOf(buf.size, left)); if (r < 0) throw NetError(0, "cut short"); out.write(buf, 0, r); left -= r; if (out.size() > Policy.MAX_BYTES) throw NetError(0, "answer too large") } }
        when {
            headers["transfer-encoding"]?.contains("chunked", true) == true -> while (true) {
                val n = line().substringBefore(';').trim().toIntOrNull(16) ?: throw NetError(0, "bad chunk")
                if (n == 0) break
                take(n); line()
            }
            headers["content-length"] != null -> take(headers["content-length"]!!.toInt())
            else -> { val buf = ByteArray(16 * 1024); while (true) { val r = s.read(buf); if (r < 0) break; out.write(buf, 0, r); if (out.size() > Policy.MAX_BYTES) throw NetError(0, "answer too large") } }
        }
        return out.toByteArray()
    }
}
