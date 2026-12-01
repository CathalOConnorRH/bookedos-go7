// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.net.URL

/**
 * What the USB handoff's content call tells the web updater page about an offer: everything it needs to fetch the
 * payload from the public host and stage it, and never more than [PREVIEW_BYTES] of notes, so the reply stays far
 * under the Binder limit whatever the feed carries (the page reads the full notes from [Release.notesPath]).
 * The tablet chose the feed and checked the key list and the feed; the page never does either.
 */
object Offer {
    const val PREVIEW_BYTES = 8192

    data class Preview(val text: String, val cut: Boolean)

    /** At most [PREVIEW_BYTES] bytes of UTF-8, cut between characters. */
    fun preview(notes: String, max: Int = PREVIEW_BYTES): Preview {
        if (notes.toByteArray(Charsets.UTF_8).size <= max) return Preview(notes, false)
        var bytes = 0
        var i = 0
        while (i < notes.length) {
            val cp = notes.codePointAt(i)
            val n = when { cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }
            if (bytes + n > max) break
            bytes += n
            i += Character.charCount(cp)
        }
        return Preview(notes.substring(0, i), true)
    }

    /** A path on the public host ("v2/go7/lineage/..."), from a full address under it. */
    fun hostPath(url: String): String = URL(url).path.trimStart('/')

    /** The reply for an offer (or for "up to date" when [r] is null), as plain values for a Bundle. */
    fun reply(channel: Channel, v: Version, feed: Feed, r: Release?): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>(
            "result" to if (r == null) "up_to_date" else "offer",
            "feed" to feed.feed,
            "feed_serial" to feed.serial,
            "feed_url" to channel.feedUrl(v, feed.feed),
            "feed_path" to hostPath(channel.feedUrl(v, feed.feed)),
            "keys_url" to channel.keysUrl(),
            "keys_path" to hostPath(channel.keysUrl()),
            "installed_name" to v.name,
            "installed_build" to v.build,
        )
        if (r != null) {
            val p = preview(r.notes)
            m += linkedMapOf(
                "kind" to r.kind.word, "name" to r.name, "build" to r.build,
                "payload_url" to channel.payloadUrl(v, r), "payload_path" to hostPath(channel.payloadUrl(v, r)),
                "size" to r.size, "sha256" to r.sha256,
                "notes_path" to r.notesPath?.let { hostPath("${channel.feedDir(v)}/$it") },
                "notes_preview" to p.text, "notes_cut" to p.cut,
                "staging_id" to Staging.id(r), "staging_dir" to "${Staging.ROOT}/${Staging.id(r)}",
                "chunk_size" to Staging.CHUNK, "chunks" to Staging.sizes(r.size).size.toLong(),
            )
        }
        return m
    }
}
