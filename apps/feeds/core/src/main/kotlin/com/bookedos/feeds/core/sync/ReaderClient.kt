// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

/**
 * Item ids in the Google Reader API come in two forms: the long form `tag:google.com,2005:reader/item/<16 hex digits>`
 * (stream contents) and the short form, the same 64-bit number in decimal (stream/items/ids). Google's numbers were
 * signed, so a short id may be negative; both forms here read it as the unsigned number. Some servers (The Old Reader)
 * use longer hex ids that are not 64-bit numbers: those are kept as their hex text in both forms.
 *
 * The app keeps the short form: decimal when the id is a 64-bit number, else the server's own text.
 */
object ReaderIds {
    const val PREFIX = "tag:google.com,2005:reader/item/"

    /** The short form of any id the server sent (long or short). */
    fun toShort(id: String): String {
        val t = id.trim()
        if (t.startsWith(PREFIX)) {
            val hex = t.removePrefix(PREFIX)
            if (hex.length in 1..16 && hex.all { Character.digit(it, 16) >= 0 }) return java.lang.Long.toUnsignedString(java.lang.Long.parseUnsignedLong(hex, 16))
            return hex
        }
        if (t.isNotEmpty() && (t.all { it in '0'..'9' } || (t[0] == '-' && t.length > 1 && t.drop(1).all { it in '0'..'9' }))) {
            val n = if (t[0] == '-') t.toLongOrNull() else runCatching { java.lang.Long.parseUnsignedLong(t) }.getOrNull()
            if (n != null) return java.lang.Long.toUnsignedString(n)
        }
        return t
    }

    /** The long form of a short id: 16 zero-padded hex digits for a number, the text itself otherwise. */
    fun toLong(id: String): String {
        val short = toShort(id)
        if (short.isNotEmpty() && short.all { it in '0'..'9' }) {
            val n = runCatching { java.lang.Long.parseUnsignedLong(short) }.getOrNull()
            if (n != null) return PREFIX + java.lang.Long.toHexString(n).padStart(16, '0')
        }
        return PREFIX + short
    }
}

/**
 * The Google Reader API as FreshRSS, Inoreader, BazQux and The Old Reader speak it. [server] is the API's base as the
 * person types it: FreshRSS `https://host/api/greader.php`, Inoreader `https://www.inoreader.com`, The Old Reader
 * `https://theoldreader.com`, BazQux `https://bazqux.com`; `accounts/ClientLogin` and `reader/api/0/...` hang off it.
 *
 * - sign-in: POST accounts/ClientLogin (Email, Passwd) answers lines of key=value; `Auth=` is the session, sent as
 *   `Authorization: GoogleLogin auth=<it>`. A saved session is tried first and replaced when refused;
 * - writes need the token from reader/api/0/token (field T); a "bad token" answer fetches a new one and retries once;
 * - subscription/list gives feeds and their label categories; tag/list adds empty folders when the server has it
 *   (a server without it, or with an error there, is fine);
 * - stream/contents of the reading list pages with `c` (continuation), `n` (at most 100), `ot` (oldest time, seconds);
 *   the cursor is the newest crawl time seen, in seconds;
 * - stream/items/ids lists unread (reading list minus `xt` read) and starred ids, up to 10 000 a page;
 * - stream/items/contents (POST, `i` ids) gives whole items; edit-tag (POST, `i`, `a` add or `r` remove,
 *   user/-/state/com.google/read or starred) marks.
 */
class ReaderClient(
    private val http: Http,
    server: String,
    private val user: String,
    private val password: String,
    savedSession: String = "",
) : SyncClient {
    override val kind = "greader"
    override var session: String = savedSession; private set
    private val base = Web.base(server)
    private val api = "$base/reader/api/0"
    private var token: String = ""

    override fun signIn() {
        if (session.isNotEmpty()) {
            val r = http.send(HttpRequest("GET", "$api/user-info?output=json", authHeaders()))
            if (r.status in 200..299) return
            if (r.status != 401 && r.status != 403) Web.check(r, NAME)
        }
        login()
    }

    private fun login() {
        val body = Web.form(listOf("Email" to user, "Passwd" to password, "client" to "Feeds", "accountType" to "HOSTED_OR_GOOGLE", "service" to "reader"))
        val r = http.send(HttpRequest("POST", "$base/accounts/ClientLogin", mapOf("Content-Type" to "application/x-www-form-urlencoded"), body))
        if (r.status == 401 || r.status == 403) throw AuthException(r.status, "$NAME did not accept the user and password")
        Web.check(r, NAME)
        val auth = r.body.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("Auth=") }?.removePrefix("Auth=")
        if (auth.isNullOrEmpty()) throw AuthException(r.status, "$NAME did not send a sign-in")
        session = auth
        token = ""
    }

    private fun authHeaders(): Map<String, String> = mapOf("Authorization" to "GoogleLogin auth=$session")

    /** A request with the session; one sign-in again when the session was refused. */
    private fun call(method: String, url: String, form: List<Pair<String, String>>? = null): HttpResponse {
        if (session.isEmpty()) login()
        var r = send(method, url, form)
        if (r.status == 401 && r.header("X-Reader-Google-Bad-Token")?.equals("true", true) == true && form != null) {
            token = ""
            r = send(method, url, form)
        } else if (r.status == 401 || r.status == 403) {
            login()
            r = send(method, url, form)
        }
        return Web.check(r, NAME)
    }

    private fun send(method: String, url: String, form: List<Pair<String, String>>?): HttpResponse {
        val headers = LinkedHashMap(authHeaders())
        var body: String? = null
        if (form != null) {
            headers["Content-Type"] = "application/x-www-form-urlencoded"
            body = Web.form(form + ("T" to writeToken()))
        }
        return http.send(HttpRequest(method, url, headers, body))
    }

    private fun writeToken(): String {
        if (token.isEmpty()) {
            val r = http.send(HttpRequest("GET", "$api/token", authHeaders()))
            token = Web.check(r, NAME).body.trim()
        }
        return token
    }

    private fun json(url: String) = parseJson(call("GET", url).body, NAME)

    override fun subscriptions(): Subscriptions {
        val folders = LinkedHashSet<String>()
        val feeds = json("$api/subscription/list?output=json").asObj().list("subscriptions").map { it.asObj() }.mapNotNull { s ->
            val id = s.text("id")
            if (id.isEmpty()) return@mapNotNull null
            val labels = s.list("categories").map { it.asObj() }.mapNotNull { labelOf(it.text("id"), it.text("label")) }
            folders += labels
            RemoteFeed(id, s.text("url").ifEmpty { id.removePrefix("feed/") }, s.text("title"), s.text("htmlUrl"), labels)
        }
        // tag/list is optional: some servers lack it or answer an error; empty folders are a nicety.
        try {
            for (t in json("$api/tag/list?output=json").asObj().list("tags")) {
                val m = t.asObj()
                val type = m.text("type")
                if (type.isNotEmpty() && type != "folder") continue
                labelOf(m.text("id"), "")?.let { folders += it }
            }
        } catch (e: AuthException) {
            throw e
        } catch (_: SyncException) {
        }
        return Subscriptions(feeds, folders.toList())
    }

    private fun labelOf(id: String, label: String): String? {
        val i = id.indexOf("/label/")
        if (i < 0) return null
        // FreshRSS files every feed without a category under its own default one, "Uncategorized": that is no folder
        // (seen 2026-12-02 against a real FreshRSS: it came across as a folder). Miniflux's "All" is handled the same way.
        return label.ifEmpty { id.substring(i + 7) }.trim().ifEmpty { null }?.takeUnless { it.equals(DEFAULT_LABEL, ignoreCase = true) }
    }

    override fun newEntries(cursor: String, max: Int): EntryBatch {
        val since = cursor.toLongOrNull()
        val limit = if (since == null) max else HARD_CAP
        val out = ArrayList<RemoteEntry>()
        var newest = since ?: 0L
        var continuation = ""
        do {
            val n = minOf(PAGE, limit - out.size)
            var url = "$api/stream/contents/$READING_LIST?output=json&n=$n"
            if (since != null) url += "&ot=$since"
            if (continuation.isNotEmpty()) url += "&c=" + Web.enc(continuation)
            val page = json(url).asObj()
            val items = page.list("items")
            for (it in items) {
                val m = it.asObj()
                out += entryOf(m)
                crawlSeconds(m)?.let { s -> if (s > newest) newest = s }
            }
            continuation = page.text("continuation")
        } while (continuation.isNotEmpty() && items.isNotEmpty() && out.size < limit)
        return EntryBatch(out, if (newest > 0) newest.toString() else cursor)
    }

    override fun states(): RemoteStates {
        val (unread, uDone) = ids("s=$READING_LIST&xt=$READ")
        val (starred, sDone) = ids("s=$STARRED")
        return RemoteStates(unread, starred, uDone, sDone)
    }

    private fun ids(query: String): Pair<Set<String>, Boolean> {
        val out = LinkedHashSet<String>()
        var continuation = ""
        do {
            var url = "$api/stream/items/ids?output=json&n=$IDS_PAGE&$query"
            if (continuation.isNotEmpty()) url += "&c=" + Web.enc(continuation)
            val page = json(url).asObj()
            val refs = page.list("itemRefs")
            for (r in refs) ReaderIds.toShort(r.asObj().text("id")).takeIf { it.isNotEmpty() }?.let { out += it }
            continuation = page.text("continuation")
        } while (continuation.isNotEmpty() && refs.isNotEmpty() && out.size < IDS_CAP)
        return out to continuation.isEmpty()
    }

    override fun entries(ids: List<String>, starred: Boolean): List<RemoteEntry> = ids.chunked(BATCH).flatMap { chunk ->
        val r = call("POST", "$api/stream/items/contents?output=json", chunk.map { "i" to ReaderIds.toLong(it) })
        parseJson(r.body, NAME).asObj().list("items").map { entryOf(it.asObj()) }
    }

    override fun setRead(ids: List<String>, read: Boolean) = edit(ids, READ, read)

    override fun setStarred(ids: List<String>, starred: Boolean) = edit(ids, STARRED, starred)

    private fun edit(ids: List<String>, tag: String, add: Boolean) {
        for (chunk in ids.chunked(BATCH)) {
            call("POST", "$api/edit-tag", chunk.map { "i" to ReaderIds.toLong(it) } + ((if (add) "a" else "r") to tag))
        }
    }

    companion object {
        /** FreshRSS's default category: feeds in it are in no folder */
        const val DEFAULT_LABEL = "Uncategorized"
        private const val NAME = "The server"
        const val READING_LIST = "user/-/state/com.google/reading-list"
        const val READ = "user/-/state/com.google/read"
        const val STARRED = "user/-/state/com.google/starred"
        /** items a stream/contents page asks for (Inoreader's most) */
        const val PAGE = 100
        const val IDS_PAGE = 10000
        const val IDS_CAP = 50000
        const val BATCH = 100
        const val HARD_CAP = 5000

        internal fun crawlSeconds(m: Map<String, Any?>): Long? =
            m.text("crawlTimeMsec").toLongOrNull()?.div(1000)
                ?: m.text("timestampUsec").toLongOrNull()?.div(1_000_000)
                ?: m["published"].asLong()

        internal fun entryOf(m: Map<String, Any?>): RemoteEntry {
            val link = m.list("canonical").firstOrNull().asObj().text("href")
                .ifEmpty { m.list("alternate").firstOrNull().asObj().text("href") }
            val content = m.obj("content").text("content")
            val summary = m.obj("summary").text("content")
            val image = m.list("enclosure").map { it.asObj() }
                .firstOrNull { it.text("type").startsWith("image/") }?.text("href")
                ?: m.obj("visual").text("url")
            return RemoteEntry(
                remoteId = ReaderIds.toShort(m.text("id")), feedRemoteId = m.obj("origin").text("streamId"), url = link,
                title = m.text("title"), author = m.text("author"), published = m["published"].asLong()?.times(1000),
                contentHtml = content.ifEmpty { summary }, summaryHtml = if (content.isNotEmpty()) summary else "", imageUrl = image,
            )
        }
    }
}
