// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync

import com.bookedos.feeds.core.extract.Extract
import com.bookedos.feeds.core.feed.FeedParser
import com.bookedos.feeds.core.html.Sanitize
import com.bookedos.feeds.data.Pictures
import com.bookedos.feeds.data.Store
import java.io.IOException

/** What a refresh is doing, for the Home screen's status line. */
data class Progress(val done: Int, val total: Int, val phase: String)

/**
 * One refresh of the local account (the Feeds design, M2): it holds the store's refresh
 * lock for its whole run (renewed as it goes, so a long run never lapses into a second one), so a manual refresh and the
 * scheduled job never run at once (the second returns null). Each feed: a conditional GET; 304 touches the feed; 200 is
 * parsed and ingested in one transaction; a failure is recorded and the feed backs off. Then, on an unmetered network:
 * the webpage text of new unread articles in summary-only or webpage-text feeds (a link post's linked page), and the
 * list pictures of unread articles; last, the picture budget and pruning of old text.
 */
class Refresher(
    private val store: Store,
    private val net: Fetcher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pictures: Pictures? = null,
    private val progress: (Progress) -> Unit = {},
) {
    class Result(val feeds: Int, val fresh: Int, val failed: Int, val texts: Int)

    /** Null when another refresh holds the lock. [owner] must be unique per run. */
    fun run(owner: String, all: Boolean, aheadTexts: Boolean, mutedWords: List<String>, budgetBytes: Long = 500L * 1024 * 1024): Result? {
        if (!store.takeRefresh(owner, clock())) return null
        try {
            val feeds = store.due(clock(), all)
            var fresh = 0; var failed = 0
            feeds.forEachIndexed { i, f ->
                progress(Progress(i, feeds.size, "feeds"))
                store.renewRefresh(owner, clock())
                if (!store.exists(f.id)) return@forEachIndexed          // unsubscribed while the refresh ran
                try {
                    val (etag, lm) = store.conditional(f.id)
                    val a = net.get(f.url, etag, lm)
                    if (a.status == 304) store.fetched(f.id, clock(), null)
                    else {
                        val parsed = FeedParser.parse(a.bytes, a.url, a.contentType)
                        val muted = (mutedWords + f.muted.split(',')).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                        fresh += store.ingest(f.id, parsed, a.etag, a.lastModified, clock(),
                            toSummary = { Sanitize.summary(it) }, toText = { Sanitize.plainText(it) },
                            isMuted = { t -> val low = t.lowercase(); muted.any { it in low } })
                    }
                } catch (e: Exception) {
                    failed++
                    try { store.fetched(f.id, clock(), (e.message ?: e.javaClass.simpleName).take(200)) } catch (_: Exception) {}
                }
            }
            var texts = 0
            if (aheadTexts) {
                val wanted = store.textsWanted(60)
                wanted.forEachIndexed { i, (id, url) ->
                    progress(Progress(i, wanted.size, "texts"))
                    store.renewRefresh(owner, clock())
                    try {
                        val a = net.get(url, "", "")
                        val x = Extract.webpageText(text(a), a.url)
                        store.putText(id, x.html, x.usable, x.leadImageUrl, clock()); texts++
                    } catch (_: IOException) {
                        // the network, not the page: tried again by a later refresh or when the article opens
                    } catch (_: Exception) { store.putText(id, "", false, "", clock()) }
                }
                pictures?.let { pics ->
                    val wantedPics = store.picturesWanted(100)
                    wantedPics.forEachIndexed { i, (id, url) ->
                        progress(Progress(i, wantedPics.size, "pictures")); store.renewRefresh(owner, clock())
                        pics.fetch(url, id)
                    }
                }
            }
            try { store.prune(clock()); pictures?.evict(budgetBytes) } catch (_: Exception) {}
            store.setMeta("last_refresh", clock().toString())
            progress(Progress(feeds.size, feeds.size, "done"))
            return Result(feeds.size, fresh, failed, texts)
        } finally { store.releaseRefresh(owner) }
    }

    companion object {
        /** A page's text in its own character set: the HTTP header's, else the page's meta charset, else UTF-8. */
        fun text(a: Answer): String {
            val header = a.contentType?.substringAfter("charset=", "")?.substringBefore(';')?.trim()?.trim('"').orEmpty()
            val sniff = Regex("<meta[^>]+charset=[\"']?([A-Za-z0-9_-]+)", RegexOption.IGNORE_CASE)
                .find(String(a.bytes, 0, minOf(a.bytes.size, 4096), Charsets.ISO_8859_1))?.groupValues?.get(1).orEmpty()
            val cs = listOf(header, sniff).firstNotNullOfOrNull { n -> if (n.isEmpty()) null else try { charset(n) } catch (_: Exception) { null } } ?: Charsets.UTF_8
            return String(a.bytes, cs)
        }
    }
}
