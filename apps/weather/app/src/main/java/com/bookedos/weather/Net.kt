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
class NetError(val code: Int, msg: String, val offline: Boolean = false, val retryAt: Long? = null) : IOException(msg)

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
        is UnknownHostException, is ConnectException -> NetError(0, "no connection", offline = true)
        is SocketTimeoutException -> NetError(0, "timed out")
        else -> NetError(0, e.javaClass.simpleName)
    }

    private fun read(s: InputStream): ByteArray = s.use {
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
