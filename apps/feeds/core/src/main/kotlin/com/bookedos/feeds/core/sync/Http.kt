// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

import java.io.IOException
import java.net.URLEncoder
import java.util.Base64

/** One HTTP request a sync client makes. [body] is sent as is (form or JSON text); null means no body. */
data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
)

/** One HTTP answer: its status, its body as text and its headers (names matched without regard to case). */
class HttpResponse(val status: Int, val body: String, headers: Map<String, List<String>> = emptyMap()) {
    private val byName: Map<String, List<String>> = headers.entries.associate { it.key.lowercase() to it.value }

    /** The first value of the header [name], or null. */
    fun header(name: String): String? = byName[name.lowercase()]?.firstOrNull()

    /** Every value of the header [name] (Set-Cookie may come more than once). */
    fun headers(name: String): List<String> = byName[name.lowercase()].orEmpty()
}

/**
 * The network as a sync client sees it: one request in, one answer out. The app answers with HttpURLConnection; tests
 * answer from recorded JSON. Implementations return error statuses as answers and throw only when there was no answer
 * at all (no connection, a timeout).
 */
fun interface Http {
    fun send(request: HttpRequest): HttpResponse
}

/** A service answered with an error, or with something the client could not read. [status] is 0 when there was no status. */
open class SyncException(val status: Int, message: String) : IOException(message)

/** The service did not accept the sign-in (wrong user, password or key, or an expired session). */
class AuthException(status: Int, message: String) : SyncException(status, message)

/** Small helpers the clients share: encoding, auth headers, Link headers, JSON bodies. */
object Web {
    /** Percent-encodes one query or form value (UTF-8, spaces as +). */
    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** An application/x-www-form-urlencoded body; a key may repeat. */
    fun form(pairs: List<Pair<String, String>>): String = pairs.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }

    /** The HTTP Basic Authorization value for [user] and [password]. */
    fun basic(user: String, password: String): String =
        "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))

    /**
     * A server address as typed by a person, made usable: spaces trimmed, https:// added when no scheme was given, any
     * trailing slash removed.
     */
    fun base(typed: String): String {
        val t = typed.trim().trimEnd('/')
        return if ("://" in t) t else "https://$t"
    }

    /** The rel="next" address in an RFC 8288 Link header, or null. */
    fun nextLink(link: String?): String? {
        if (link.isNullOrBlank()) return null
        for (part in splitLinks(link)) {
            val url = part.substringAfter('<', "").substringBefore('>', "")
            val params = part.substringAfter('>', "").split(';').map { it.trim() }
            if (url.isNotEmpty() && params.any { p ->
                    p.startsWith("rel", ignoreCase = true) && p.substringAfter('=').trim().trim('"').split(' ').any { it.equals("next", true) }
                }) return url
        }
        return null
    }

    private fun splitLinks(link: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var start = 0
        for (i in link.indices) {
            when (link[i]) {
                '<' -> depth++
                '>' -> depth--
                ',' -> if (depth == 0) { out += link.substring(start, i); start = i + 1 }
            }
        }
        out += link.substring(start)
        return out
    }

    /** A JSON string literal for [s]. */
    fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append(String.format("\\u%04x", c.code))
            else -> sb.append(c)
        }
        return sb.append('"').toString()
    }

    /** A JSON array of ids: whole numbers as numbers, anything else as strings. */
    fun idArray(ids: Collection<String>): String =
        ids.joinToString(",", "[", "]") { if (it.isNotEmpty() && it.all { c -> c in '0'..'9' }) it else quote(it) }

    /**
     * Throws when [r] is not a success: [AuthException] for 401 and 403, [SyncException] otherwise, naming [service]
     * in plain words. Returns [r] when it is.
     */
    fun check(r: HttpResponse, service: String): HttpResponse {
        if (r.status in 200..299) return r
        if (r.status == 401 || r.status == 403) throw AuthException(r.status, "$service did not accept the sign-in (${r.status})")
        throw SyncException(r.status, "$service answered ${r.status}")
    }
}
