// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

import com.bookedos.feeds.core.feed.Json
import com.bookedos.feeds.core.feed.JsonException

/** A subscription on a service, in the common shape every client maps to. */
data class RemoteFeed(
    /** the service's own id for the feed (Feedbin feed_id, Reader API "feed/..." stream id, Miniflux id, NewsBlur id) */
    val remoteId: String,
    /** the feed's own address */
    val url: String,
    val title: String,
    /** the site's page, or "" */
    val siteUrl: String,
    /** folder (tag, label, category) names the feed is in; the app files it in the first */
    val folders: List<String>,
)

/** An article on a service, in the common shape every client maps to. */
data class RemoteEntry(
    /** the service's own id for the article (for the Reader API, the short decimal form when it has one) */
    val remoteId: String,
    /** [RemoteFeed.remoteId] of its feed */
    val feedRemoteId: String,
    val url: String,
    val title: String,
    val author: String,
    /** epoch milliseconds, or null */
    val published: Long?,
    /** the full text as HTML, or "" */
    val contentHtml: String,
    /** the short text as HTML, or "" */
    val summaryHtml: String,
    /** a picture for lists, or "" */
    val imageUrl: String,
)

/** Every subscription, and every folder name (some may be empty). */
data class Subscriptions(val feeds: List<RemoteFeed>, val folders: List<String>)

/** New articles and the cursor to ask from next time (an opaque string the app keeps). */
data class EntryBatch(val entries: List<RemoteEntry>, val cursor: String)

/**
 * The service's read and star state: ids of unread and starred articles. When a set is not [unreadComplete] or
 * [starredComplete] (the service had more than a client asks for), an id missing from it says nothing. [entries] are
 * whole articles that came along with the ids (Miniflux has no ids-only listing), so the app need not ask for them again.
 */
data class RemoteStates(
    val unread: Set<String>,
    val starred: Set<String>,
    val unreadComplete: Boolean = true,
    val starredComplete: Boolean = true,
    val entries: List<RemoteEntry> = emptyList(),
)

/**
 * One account on one sync service. Every call is a blocking request (or a few); the app calls them off the main thread.
 * Calls throw [AuthException] when the service refuses the sign-in and [SyncException] for other failures.
 */
interface SyncClient {
    /** "feedbin", "greader", "miniflux" or "newsblur": the `kind` of the account row */
    val kind: String

    /** A sign-in the app may keep and pass back next time to skip signing in again ("" when the service needs none). */
    val session: String

    /** Signs in (or checks the saved sign-in still works). */
    fun signIn()

    fun subscriptions(): Subscriptions

    /**
     * Articles added since [cursor] ("" on the first sync: the newest [max] only). Later syncs return what is new, at
     * most a few thousand per call; the returned cursor resumes after them.
     */
    fun newEntries(cursor: String, max: Int): EntryBatch

    fun states(): RemoteStates

    /** Whole articles by id (to fill in unread or [starred] ones the first sync did not bring). */
    fun entries(ids: List<String>, starred: Boolean = false): List<RemoteEntry>

    fun setRead(ids: List<String>, read: Boolean)

    fun setStarred(ids: List<String>, starred: Boolean)
}

// ---------------------------------------------------------------------------------------------- reading JSON answers

internal fun parseJson(text: String, service: String): Any? = try {
    Json.parse(text)
} catch (e: JsonException) {
    throw SyncException(0, "$service sent an answer that is not JSON (${e.message})")
}

@Suppress("UNCHECKED_CAST")
internal fun Any?.asObj(): Map<String, Any?> = this as? Map<String, Any?> ?: emptyMap()

internal fun Any?.asList(): List<Any?> = this as? List<Any?> ?: emptyList()

/** A value as text: strings as they are, numbers without a fraction as whole numbers, null and others as "". */
internal fun Any?.asText(): String = when (this) {
    null -> ""
    is String -> this
    is Long -> toString()
    is Double -> if (this == Math.floor(this) && !isInfinite() && Math.abs(this) < 1e18) toLong().toString() else toString()
    is Boolean -> toString()
    else -> ""
}

internal fun Any?.asLong(): Long? = when (this) {
    is Long -> this
    is Double -> toLong()
    is String -> trim().toLongOrNull()
    else -> null
}

internal fun Map<String, Any?>.text(key: String): String = this[key].asText()

internal fun Map<String, Any?>.obj(key: String): Map<String, Any?> = this[key].asObj()

internal fun Map<String, Any?>.list(key: String): List<Any?> = this[key].asList()

/** Newest first by number when both ids are whole numbers, else as text. For picking which missing articles to fetch first. */
val NEWEST_ID_FIRST: Comparator<String> = Comparator { a, b ->
    val x = a.toBigIntegerOrNull(); val y = b.toBigIntegerOrNull()
    if (x != null && y != null) y.compareTo(x) else b.compareTo(a)
}
