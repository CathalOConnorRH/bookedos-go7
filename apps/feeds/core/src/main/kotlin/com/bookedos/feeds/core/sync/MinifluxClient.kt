// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

import com.bookedos.feeds.core.feed.Dates

/**
 * Miniflux's REST API (miniflux.app/docs/api.html) on the server the person types. Sign-in is an API key
 * (`X-Auth-Token`) when one is given, else HTTP Basic with the user and password.
 *
 * - /v1/feeds gives feeds with their category; /v1/categories adds empty ones. Miniflux files every feed in a
 *   category and makes one named "All" for each user: feeds in a category of that name are kept out of folders;
 * - new articles: the first sync takes the newest by id (order=id, direction=desc, limit and offset); later ones ask
 *   after_entry_id=cursor oldest first, so a long absence resumes where it stopped. The cursor is the highest id seen;
 * - state: Miniflux has no ids-only listing, so unread (status=unread) and starred (starred=true) articles come whole,
 *   250 a page, and the app may keep them;
 * - marking read: PUT /v1/entries {entry_ids, status}; starring: PUT /v1/entries/{id}/bookmark toggles, so each
 *   article's current state is read first (GET /v1/entries/{id}) and only those that differ are toggled.
 */
class MinifluxClient(
    private val http: Http,
    server: String,
    private val apiKey: String,
    private val user: String = "",
    private val password: String = "",
) : SyncClient {
    override val kind = "miniflux"
    override val session = ""
    private val api = Web.base(server) + "/v1"

    private fun request(method: String, url: String, body: String? = null): HttpResponse {
        val headers = LinkedHashMap<String, String>()
        if (apiKey.isNotEmpty()) headers["X-Auth-Token"] = apiKey else headers["Authorization"] = Web.basic(user, password)
        headers["Accept"] = "application/json"
        if (body != null) headers["Content-Type"] = "application/json"
        return Web.check(http.send(HttpRequest(method, url, headers, body)), NAME)
    }

    private fun json(url: String) = parseJson(request("GET", url).body, NAME)

    override fun signIn() {
        request("GET", "$api/me")
    }

    override fun subscriptions(): Subscriptions {
        val folders = LinkedHashSet<String>()
        for (c in json("$api/categories").asList()) folderOf(c.asObj().text("title"))?.let { folders += it }
        val feeds = json("$api/feeds").asList().map { it.asObj() }.mapNotNull { f ->
            val id = f.text("id"); val url = f.text("feed_url")
            if (id.isEmpty() || url.isEmpty()) return@mapNotNull null
            val folder = folderOf(f.obj("category").text("title"))
            folder?.let { folders += it }
            RemoteFeed(id, url, f.text("title"), f.text("site_url"), listOfNotNull(folder))
        }
        return Subscriptions(feeds, folders.toList())
    }

    private fun folderOf(title: String): String? = title.trim().takeIf { it.isNotEmpty() && it != DEFAULT_CATEGORY }

    override fun newEntries(cursor: String, max: Int): EntryBatch {
        val after = cursor.toLongOrNull()
        val out = ArrayList<RemoteEntry>()
        var newest = after ?: 0L
        if (after == null) {
            var offset = 0
            while (out.size < max) {
                val n = minOf(PAGE, max - out.size)
                val page = entriesPage("$api/entries?order=id&direction=desc&limit=$n&offset=$offset")
                out += page; offset += page.size
                if (page.size < n) break
            }
        } else {
            var from: Long = after
            while (out.size < HARD_CAP) {
                val page = entriesPage("$api/entries?order=id&direction=asc&limit=$PAGE&after_entry_id=$from")
                out += page
                val top = page.maxOfOrNull { it.remoteId.toLongOrNull() ?: 0L } ?: from
                if (page.size < PAGE || top <= from) break
                from = top
            }
        }
        for (e in out) e.remoteId.toLongOrNull()?.let { if (it > newest) newest = it }
        return EntryBatch(out, if (newest > 0) newest.toString() else cursor)
    }

    private fun entriesPage(url: String): List<RemoteEntry> = json(url).asObj().list("entries").map { entryOf(it.asObj()) }

    override fun states(): RemoteStates {
        val (unread, uDone) = all("status=unread")
        val (starred, sDone) = all("starred=true")
        val byId = LinkedHashMap<String, RemoteEntry>()
        (unread + starred).forEach { byId[it.remoteId] = it }
        return RemoteStates(unread.map { it.remoteId }.toSet(), starred.map { it.remoteId }.toSet(), uDone, sDone, byId.values.toList())
    }

    private fun all(filter: String): Pair<List<RemoteEntry>, Boolean> {
        val out = ArrayList<RemoteEntry>()
        var offset = 0
        while (true) {
            val page = json("$api/entries?$filter&order=id&direction=desc&limit=$STATE_PAGE&offset=$offset").asObj()
            val entries = page.list("entries").map { entryOf(it.asObj()) }
            out += entries; offset += entries.size
            val total = page["total"].asLong() ?: 0L
            if (entries.isEmpty() || offset >= total) return out to true
            if (out.size >= STATE_CAP) return out to false
        }
    }

    override fun entries(ids: List<String>, starred: Boolean): List<RemoteEntry> =
        ids.mapNotNull { it.toLongOrNull() }.map { entryOf(json("$api/entries/$it").asObj()) }

    override fun setRead(ids: List<String>, read: Boolean) {
        for (chunk in ids.chunked(500)) {
            request("PUT", "$api/entries", "{\"entry_ids\":${Web.idArray(chunk)},\"status\":${Web.quote(if (read) "read" else "unread")}}")
        }
    }

    override fun setStarred(ids: List<String>, starred: Boolean) {
        for (n in ids.mapNotNull { it.toLongOrNull() }) {
            val now = json("$api/entries/$n").asObj()["starred"] == true
            if (now != starred) request("PUT", "$api/entries/$n/bookmark")
        }
    }

    companion object {
        private const val NAME = "Miniflux"
        const val DEFAULT_CATEGORY = "All"
        const val PAGE = 100
        const val STATE_PAGE = 250
        const val STATE_CAP = 5000
        const val HARD_CAP = 2000

        internal fun entryOf(m: Map<String, Any?>): RemoteEntry {
            val image = m.list("enclosures").map { it.asObj() }.firstOrNull { it.text("mime_type").startsWith("image/") }?.text("url").orEmpty()
            return RemoteEntry(
                remoteId = m.text("id"), feedRemoteId = m.text("feed_id").ifEmpty { m.obj("feed").text("id") }, url = m.text("url"),
                title = m.text("title"), author = m.text("author"), published = Dates.parse(m.text("published_at")),
                contentHtml = m.text("content"), summaryHtml = "", imageUrl = image,
            )
        }
    }
}
