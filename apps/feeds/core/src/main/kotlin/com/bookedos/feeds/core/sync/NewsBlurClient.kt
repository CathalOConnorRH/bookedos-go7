// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

import com.bookedos.feeds.core.feed.Dates

/**
 * NewsBlur's API (newsblur.com/api): POST /api/login with the username and password sets the `newsblur_sessionid`
 * cookie, which is the session (kept by the app, sent as a Cookie header, replaced when refused).
 *
 * - /reader/feeds gives feeds (id, feed_address, feed_title, feed_link) and folders, as `flat_folders` (names, nested
 *   ones joined with " - ") or the nested `folders` list (read as a fallback);
 * - articles are stories, named by `story_hash` ("feed:hash"); /reader/river_stories over every feed, newest first, a
 *   page at a time (NewsBlur decides the page size, a dozen or so), stops at stories no newer than the cursor (the
 *   newest story_timestamp seen, seconds) or after [MAX_PAGES] pages;
 * - /reader/unread_story_hashes and /reader/starred_story_hashes give the id sets; /reader/river_stories?h= and
 *   /reader/starred_stories?h= give whole stories by hash (100 at a time);
 * - marking: mark_story_hashes_as_read (many at once), mark_story_hash_as_unread, mark_story_hash_as_starred and
 *   mark_story_hash_as_unstarred (one story a request).
 */
class NewsBlurClient(
    private val http: Http,
    private val user: String,
    private val password: String,
    savedSession: String = "",
    server: String = DEFAULT_SERVER,
) : SyncClient {
    override val kind = "newsblur"
    override var session: String = savedSession; private set
    private val base = Web.base(server)
    private var feedIds: List<String> = emptyList()
    /** the feeds answer the sign-in check already read, used once by [subscriptions] */
    private var cachedFeeds: Map<String, Any?>? = null

    override fun signIn() {
        if (session.isNotEmpty()) {
            val r = http.send(HttpRequest("GET", "$base/reader/feeds?flat=true&update_counts=false", headers()))
            if (r.status in 200..299) {
                val answer = parseJson(r.body, NAME).asObj()
                if (answer["authenticated"] != false) { cachedFeeds = answer; return }
            } else if (r.status != 401 && r.status != 403) Web.check(r, NAME)
        }
        login()
    }

    private fun login() {
        val r = http.send(HttpRequest("POST", "$base/api/login", mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            Web.form(listOf("username" to user, "password" to password))))
        if (r.status == 401 || r.status == 403) throw AuthException(r.status, "$NAME did not accept the username and password")
        Web.check(r, NAME)
        val answer = parseJson(r.body, NAME).asObj()
        if (answer["authenticated"] != true) throw AuthException(r.status, "$NAME did not accept the username and password")
        val cookie = r.headers("Set-Cookie").flatMap { it.split(';') }.map { it.trim() }
            .firstOrNull { it.startsWith("$COOKIE=") }?.removePrefix("$COOKIE=")
        if (cookie.isNullOrEmpty()) throw AuthException(r.status, "$NAME did not send a session")
        session = cookie
    }

    private fun headers(form: Boolean = false): Map<String, String> {
        val h = linkedMapOf("Cookie" to "$COOKIE=$session", "Accept" to "application/json")
        if (form) h["Content-Type"] = "application/x-www-form-urlencoded"
        return h
    }

    private fun call(method: String, url: String, form: List<Pair<String, String>>? = null): HttpResponse {
        if (session.isEmpty()) login()
        var r = http.send(HttpRequest(method, url, headers(form != null), form?.let { Web.form(it) }))
        if (r.status == 401 || r.status == 403) {
            login()
            r = http.send(HttpRequest(method, url, headers(form != null), form?.let { Web.form(it) }))
        }
        return Web.check(r, NAME)
    }

    private fun json(url: String) = parseJson(call("GET", url).body, NAME).asObj()

    override fun subscriptions(): Subscriptions {
        val answer = cachedFeeds ?: json("$base/reader/feeds?flat=true&update_counts=false")
        cachedFeeds = null
        val folderOf = HashMap<String, MutableList<String>>()
        val names = LinkedHashSet<String>()
        val flat = answer.obj("flat_folders")
        if (flat.isNotEmpty()) {
            for ((name, ids) in flat) {
                val n = name.trim()
                if (n.isNotEmpty()) names += n
                for (id in ids.asList()) if (n.isNotEmpty()) folderOf.getOrPut(id.asText()) { ArrayList() } += n
            }
        } else nested(answer.list("folders"), "", folderOf, names)
        val feeds = answer.obj("feeds").values.map { it.asObj() }.mapNotNull { f ->
            val id = f.text("id"); val url = f.text("feed_address")
            if (id.isEmpty() || url.isEmpty()) null
            else RemoteFeed(id, url, f.text("feed_title"), f.text("feed_link"), folderOf[id].orEmpty())
        }
        feedIds = feeds.map { it.remoteId }
        return Subscriptions(feeds, names.toList())
    }

    private fun nested(items: List<Any?>, path: String, folderOf: MutableMap<String, MutableList<String>>, names: MutableSet<String>) {
        for (item in items) {
            if (item is Map<*, *>) for ((k, v) in item) {
                val name = listOf(path, k.toString().trim()).filter { it.isNotEmpty() }.joinToString(" - ")
                if (name.isNotEmpty()) names += name
                nested(v.asList(), name, folderOf, names)
            } else if (path.isNotEmpty()) folderOf.getOrPut(item.asText()) { ArrayList() } += path
        }
    }

    override fun newEntries(cursor: String, max: Int): EntryBatch {
        if (feedIds.isEmpty()) subscriptions()
        if (feedIds.isEmpty()) return EntryBatch(emptyList(), cursor)
        val since = cursor.toLongOrNull()
        val limit = if (since == null) max else HARD_CAP
        val out = ArrayList<RemoteEntry>()
        var newest = since ?: 0L
        val feeds = feedIds.joinToString("") { "&feeds=" + Web.enc(it) }
        var page = 1
        while (page <= MAX_PAGES && out.size < limit) {
            val stories = json("$base/reader/river_stories?order=newest&read_filter=all&page=$page$feeds").list("stories").map { it.asObj() }
            if (stories.isEmpty()) break
            var older = false
            for (s in stories) {
                val t = s.text("story_timestamp").toLongOrNull()
                if (since != null && t != null && t <= since) { older = true; continue }
                out += entryOf(s)
                if (t != null && t > newest) newest = t
            }
            if (older) break
            page++
        }
        return EntryBatch(out.take(limit), if (newest > 0) newest.toString() else cursor)
    }

    override fun states(): RemoteStates {
        val unread = HashSet<String>()
        for ((_, hashes) in json("$base/reader/unread_story_hashes").obj("unread_feed_story_hashes")) {
            for (h in hashes.asList()) {
                // with include_timestamps the server sends [hash, time] pairs; plain hashes otherwise
                val hash = if (h is List<*>) h.firstOrNull().asText() else h.asText()
                if (hash.isNotEmpty()) unread += hash
            }
        }
        val starred = json("$base/reader/starred_story_hashes").list("starred_story_hashes")
            .map { if (it is List<*>) it.firstOrNull().asText() else it.asText() }.filter { it.isNotEmpty() }.toSet()
        return RemoteStates(unread, starred)
    }

    override fun entries(ids: List<String>, starred: Boolean): List<RemoteEntry> = ids.chunked(100).flatMap { chunk ->
        val path = if (starred) "starred_stories" else "river_stories"
        json("$base/reader/$path?" + chunk.joinToString("&") { "h=" + Web.enc(it) }).list("stories").map { entryOf(it.asObj()) }
    }

    override fun setRead(ids: List<String>, read: Boolean) {
        if (read) for (chunk in ids.chunked(100)) call("POST", "$base/reader/mark_story_hashes_as_read", chunk.map { "story_hash" to it })
        else for (id in ids) call("POST", "$base/reader/mark_story_hash_as_unread", listOf("story_hash" to id))
    }

    override fun setStarred(ids: List<String>, starred: Boolean) {
        val path = if (starred) "mark_story_hash_as_starred" else "mark_story_hash_as_unstarred"
        for (id in ids) call("POST", "$base/reader/$path", listOf("story_hash" to id))
    }

    companion object {
        const val DEFAULT_SERVER = "https://www.newsblur.com"
        private const val NAME = "NewsBlur"
        const val COOKIE = "newsblur_sessionid"
        /** pages of river stories one sync reads at most */
        const val MAX_PAGES = 40
        const val HARD_CAP = 5000

        internal fun entryOf(s: Map<String, Any?>): RemoteEntry = RemoteEntry(
            remoteId = s.text("story_hash"), feedRemoteId = s.text("story_feed_id"), url = s.text("story_permalink"),
            title = s.text("story_title"), author = s.text("story_authors"),
            published = s.text("story_timestamp").toLongOrNull()?.times(1000) ?: Dates.parse(s.text("story_date")),
            contentHtml = s.text("story_content"), summaryHtml = "", imageUrl = s.list("image_urls").firstOrNull().asText(),
        )
    }
}
