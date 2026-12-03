// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync

import com.bookedos.feeds.core.feed.Json
import com.bookedos.feeds.core.sync.HttpRequest
import com.bookedos.feeds.core.sync.HttpResponse
import com.bookedos.feeds.core.sync.Http
import java.net.URLDecoder
import java.time.Instant

/**
 * A Feedbin server in memory for the sync tests, answering the API v2 calls the client makes with the same JSON shapes
 * as the recorded fixtures (core/src/test/resources/sync/feedbin), from state a test can change between syncs.
 */
class FakeFeedbin : Http {
    data class Sub(val feedId: Long, var title: String, val url: String, val site: String)
    data class Entry(val id: Long, val feedId: Long, val title: String, val created: Long)

    val subs = mutableListOf<Sub>()
    val tags = mutableMapOf<Long, String>()
    val entries = mutableListOf<Entry>()
    val unread = mutableSetOf<Long>()
    val starred = mutableSetOf<Long>()
    val log = ArrayList<HttpRequest>()
    /** every request answers this status (500: the server is down; 401: the password changed) */
    var failWith: Int? = null
    /** only writes answer this status */
    var failWrites: Int? = null
    var perPage = 100

    /** Three feeds (two tagged), five articles a day apart (4091 the newest), 4091 and 4089 unread, 4090 starred. */
    fun seed(base: Long): FakeFeedbin {
        subs += Sub(47, "Paper Screens Weekly", "https://paperscreens.example/feed.xml", "https://paperscreens.example/")
        subs += Sub(135, "Slow Cooking Notes", "https://slowcooking.example/rss", "https://slowcooking.example")
        subs += Sub(212, "Trail Reports", "https://trails.example/atom.xml", "https://trails.example/")
        tags[47] = "Tech"; tags[135] = "Food"
        entries += Entry(4091, 47, "Why grey is hard", base - 1 * DAY)
        entries += Entry(4090, 135, "Beans, overnight", base - 2 * DAY)
        entries += Entry(4089, 212, "Ridge loop, muddy", base - 3 * DAY)
        entries += Entry(4088, 47, "Refresh rates explained", base - 4 * DAY)
        entries += Entry(4087, 135, "Bread without kneading", base - 5 * DAY)
        unread += listOf(4091L, 4089L); starred += 4090L
        return this
    }

    fun writes(): List<HttpRequest> = log.filter { it.method != "GET" }

    override fun send(request: HttpRequest): HttpResponse {
        log += request
        failWith?.let { return HttpResponse(it, "") }
        val path = request.url.removePrefix("https://api.feedbin.com/v2/")
        if (request.method == "POST") {
            failWrites?.let { return HttpResponse(it, "") }
            val ids = ((Json.parse(request.body!!) as Map<*, *>).values.first() as List<*>).map { (it as Long) }
            when (path) {
                "unread_entries.json" -> unread += ids
                "unread_entries/delete.json" -> unread -= ids.toSet()
                "starred_entries.json" -> starred += ids
                "starred_entries/delete.json" -> starred -= ids.toSet()
                else -> return HttpResponse(404, "")
            }
            return HttpResponse(200, ids.joinToString(",", "[", "]"))
        }
        val query = path.substringAfter('?', "").split('&').filter { it.isNotEmpty() }
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        return when (path.substringBefore('?')) {
            "authentication.json" -> HttpResponse(200, "")
            "subscriptions.json" -> HttpResponse(200, subs.joinToString(",", "[", "]") {
                """{"id":${it.feedId + 1000},"created_at":"2026-01-01T00:00:00.000000Z","feed_id":${it.feedId},"title":"${it.title}","feed_url":"${it.url}","site_url":"${it.site}"}"""
            })
            "taggings.json" -> HttpResponse(200, tags.entries.joinToString(",", "[", "]") { """{"id":${it.key + 5},"feed_id":${it.key},"name":"${it.value}"}""" })
            "unread_entries.json" -> HttpResponse(200, unread.sorted().joinToString(",", "[", "]"))
            "starred_entries.json" -> HttpResponse(200, starred.sorted().joinToString(",", "[", "]"))
            "entries.json" -> entriesAnswer(query)
            else -> HttpResponse(404, "")
        }
    }

    private fun entriesAnswer(q: Map<String, String>): HttpResponse {
        q["ids"]?.let { ids ->
            val want = ids.split(',').map { it.toLong() }.toSet()
            return HttpResponse(200, entries.filter { it.id in want }.joinToString(",", "[", "]", transform = ::json))
        }
        val since = q["since"]?.let { Instant.parse(it).toEpochMilli() }
        val all = entries.filter { since == null || it.created > since }.sortedByDescending { it.created }
        val page = q["page"]?.toInt() ?: 1
        val slice = all.drop((page - 1) * perPage).take(perPage)
        val headers = if (page * perPage < all.size)
            mapOf("Link" to listOf("<https://api.feedbin.com/v2/entries.json?per_page=$perPage&page=${page + 1}" +
                (q["since"]?.let { "&since=$it" } ?: "") + ">; rel=\"next\"")) else emptyMap()
        return HttpResponse(200, slice.joinToString(",", "[", "]", transform = ::json), headers)
    }

    private fun json(e: Entry): String {
        val iso = Instant.ofEpochMilli(e.created).toString()
        return """{"id":${e.id},"feed_id":${e.feedId},"title":"${e.title}","author":"Staff","summary":"About ${e.title}.",""" +
            """"content":"<p>${e.title}, in full. ${"Words. ".repeat(80)}</p>","url":"https://example.org/${e.id}","published":"$iso","created_at":"$iso"}"""
    }

    companion object {
        const val DAY = 86_400_000L
    }
}
