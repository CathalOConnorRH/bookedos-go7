// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

import com.bookedos.feeds.core.feed.Dates
import java.time.Instant

/**
 * Feedbin's API v2 (github.com/feedbin/feedbin-api): HTTP Basic sign-in with the account's email and password.
 *
 * - subscriptions.json and taggings.json give the feeds and their tags (folders); a feed's remote id is its feed_id,
 *   which entries name;
 * - entries.json pages through articles (newest created first, 100 a page, the next page in the Link header); `since`
 *   asks for those created after the cursor, which is the newest created_at seen, kept as epoch milliseconds;
 * - unread_entries.json and starred_entries.json give the id sets;
 * - marking: POST unread_entries.json (unread) and starred_entries.json (star); read and unstar use Feedbin's POST
 *   aliases unread_entries/delete.json and starred_entries/delete.json, the documented form of DELETE for clients
 *   that cannot send a body with DELETE (Android's HttpURLConnection among them). At most 1000 ids a request.
 */
class FeedbinClient(
    private val http: Http,
    private val user: String,
    private val password: String,
    server: String = DEFAULT_SERVER,
) : SyncClient {
    override val kind = "feedbin"
    override val session = ""
    private val api = Web.base(server) + "/v2"

    private fun request(method: String, url: String, body: String? = null): HttpResponse {
        val headers = linkedMapOf("Authorization" to Web.basic(user, password), "Accept" to "application/json")
        if (body != null) headers["Content-Type"] = "application/json; charset=utf-8"
        return Web.check(http.send(HttpRequest(method, url, headers, body)), NAME)
    }

    private fun json(url: String) = parseJson(request("GET", url).body, NAME)

    override fun signIn() {
        request("GET", "$api/authentication.json")
    }

    override fun subscriptions(): Subscriptions {
        val tags = HashMap<String, MutableList<String>>()
        val folders = LinkedHashSet<String>()
        for (t in json("$api/taggings.json").asList()) {
            val m = t.asObj(); val name = m.text("name").trim()
            if (name.isEmpty()) continue
            folders += name
            tags.getOrPut(m.text("feed_id")) { ArrayList() } += name
        }
        val feeds = json("$api/subscriptions.json").asList().map { it.asObj() }.map { s ->
            val feedId = s.text("feed_id")
            RemoteFeed(feedId, s.text("feed_url"), s.text("title"), s.text("site_url"), tags[feedId].orEmpty())
        }.filter { it.remoteId.isNotEmpty() && it.url.isNotEmpty() }
        return Subscriptions(feeds, folders.toList())
    }

    override fun newEntries(cursor: String, max: Int): EntryBatch {
        val since = cursor.toLongOrNull()
        val limit = if (since == null) max else HARD_CAP
        var url: String? = "$api/entries.json?per_page=100&mode=extended" + (since?.let { "&since=" + Web.enc(iso(it)) } ?: "")
        val out = ArrayList<RemoteEntry>()
        var newest = since ?: 0L
        while (url != null && out.size < limit) {
            val r = request("GET", url)
            for (e in parseJson(r.body, NAME).asList()) {
                val m = e.asObj()
                out += entryOf(m)
                Dates.parse(m.text("created_at"))?.let { if (it > newest) newest = it }
            }
            url = Web.nextLink(r.header("Link"))
        }
        return EntryBatch(out.take(limit), if (newest > 0) newest.toString() else cursor)
    }

    override fun states(): RemoteStates = RemoteStates(
        json("$api/unread_entries.json").asList().map { it.asText() }.toSet(),
        json("$api/starred_entries.json").asList().map { it.asText() }.toSet(),
    )

    override fun entries(ids: List<String>, starred: Boolean): List<RemoteEntry> =
        ids.chunked(100).flatMap { chunk -> json("$api/entries.json?mode=extended&ids=" + chunk.joinToString(",")).asList().map { entryOf(it.asObj()) } }

    override fun setRead(ids: List<String>, read: Boolean) {
        for (chunk in ids.chunked(1000)) {
            val body = "{\"unread_entries\":${Web.idArray(chunk)}}"
            request("POST", if (read) "$api/unread_entries/delete.json" else "$api/unread_entries.json", body)
        }
    }

    override fun setStarred(ids: List<String>, starred: Boolean) {
        for (chunk in ids.chunked(1000)) {
            val body = "{\"starred_entries\":${Web.idArray(chunk)}}"
            request("POST", if (starred) "$api/starred_entries.json" else "$api/starred_entries/delete.json", body)
        }
    }

    companion object {
        const val DEFAULT_SERVER = "https://api.feedbin.com"
        private const val NAME = "Feedbin"
        /** most new articles one sync takes after the first */
        const val HARD_CAP = 5000

        internal fun iso(ms: Long): String = Instant.ofEpochMilli(ms).toString()

        internal fun entryOf(m: Map<String, Any?>): RemoteEntry {
            val images = m.obj("images")
            val image = images.obj("size_1").text("cdn_url").ifEmpty { images.text("original_url") }
            return RemoteEntry(
                remoteId = m.text("id"), feedRemoteId = m.text("feed_id"), url = m.text("url"), title = m.text("title"),
                author = m.text("author"), published = Dates.parse(m.text("published")) ?: Dates.parse(m.text("created_at")),
                contentHtml = m.text("content"), summaryHtml = m.text("summary"), imageUrl = image,
            )
        }
    }
}
