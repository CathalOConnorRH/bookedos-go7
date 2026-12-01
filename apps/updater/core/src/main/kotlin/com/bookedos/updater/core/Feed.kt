// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.time.Instant

/** What a release carries. [UNKNOWN] is a kind this updater does not know: parsed, never offered. */
enum class Kind(val word: String) {
    /** Changed files under /system, cumulative since the base image. */
    PATCH("patch"),
    /** A whole system image (zstd), written into the spare system partition. */
    SYSTEM("system"),
    /** Google's modules (a Play system update): listed for later, never installed by this engine. */
    MODULES("modules"),
    UNKNOWN("");

    companion object {
        fun of(word: String): Kind = entries.firstOrNull { it.word == word && it != UNKNOWN } ?: UNKNOWN
    }
}

data class Release(
    val kind: Kind,
    /** What people see, such as 1.0.2. */
    val name: String,
    /** What the device compares: it only ever goes up. */
    val build: Long,
    /** Patch: the base image it applies on top of. System: the base image id it installs. */
    val base: String,
    /** Path of the payload, relative to the feed's folder. */
    val payload: String,
    /** Size and SHA-256 of the payload as it is downloaded (for a system release: the .zst). */
    val size: Long,
    val sha256: String,
    /** YYYY-MM-DD. */
    val date: String,
    /** The approved notes, shown before install. */
    val notes: String,
    /** The lowest installed build that may take this release (0: any). */
    val minBuild: Long = 0,
    /** Where the notes are as a file of their own, relative to the feed's folder (the web updater reads them there). */
    val notesPath: String? = null,
    /** "zstd" for a system release; null for a patch. */
    val compression: String? = null,
    /** A system release: the raw image's size and SHA-256, checked after unpacking and before the boot guard is armed. */
    val unpackedSize: Long = 0,
    val unpackedSha256: String = "",
) {
    /** False for a kind or a compression this updater does not handle: such a release is never offered. */
    val supported: Boolean get() = when (kind) {
        Kind.PATCH -> compression == null
        Kind.SYSTEM -> compression == "zstd" && unpackedSize > 0
        else -> false
    }
}

/**
 * A feed (schema 2): the signed list of releases one device variant gets on one channel, such as
 * go7-lineage-stable. It travels inside an envelope (Envelope) whose signature is checked before these bytes are
 * parsed. The reader is tolerant of fields it does not know, so a later tool can add one without breaking a device,
 * and strict about every field it needs: missing, of the wrong type, malformed or out of range is a refusal.
 * A JSON key given twice is always refused (Json).
 */
data class Feed(
    val feed: String,
    val deviceId: String,
    val variant: String,
    /** Rises with every feed written; a device refuses one older than the last it accepted for this feed. */
    val serial: Long,
    val issued: String,
    val expires: String,
    val releases: List<Release>,
) {
    val issuedMs: Long get() = Instant.parse(issued).toEpochMilli()
    val expiresMs: Long get() = Instant.parse(expires).toEpochMilli()

    companion object {
        const val SCHEMA = 2L
        /** The longest a feed may be valid for (the tool writes 45 days). */
        const val MAX_VALID_MS = 90L * 24 * 3600 * 1000
        val NAME = Regex("[0-9A-Za-z][0-9A-Za-z._-]{0,39}")
        private val FEED = Regex("[a-z0-9][a-z0-9-]{0,63}")
        private val DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        val TIME = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")
        private val PATH = Regex("[0-9A-Za-z][0-9A-Za-z._-]*(/[0-9A-Za-z][0-9A-Za-z._-]*)*")

        /** A path relative to the feed's folder: plain parts only, no "..", no absolute path, no address. */
        fun safePath(p: String): Boolean = p.length <= 256 && PATH.matches(p) && p.split('/').none { it == "." || it == ".." }

        internal fun time(f: Fields, k: String, where: String): String {
            val t = f.string(k)
            if (!TIME.matches(t)) throw JsonException("$where: \"$k\" must be a UTC time such as 2026-11-19T12:00:00Z")
            try { Instant.parse(t) } catch (_: Exception) { throw JsonException("$where: \"$k\" is not a real time") }
            return t
        }

        fun parse(bytes: ByteArray): Feed {
            val top = Fields.of(Json.parse(String(bytes, Charsets.UTF_8)), "feed")
            if (top.long("schema") != SCHEMA) throw JsonException("feed: schema ${top.long("schema")} is not understood")
            val feed = top.string("feed")
            if (!FEED.matches(feed)) throw JsonException("feed: bad feed name")
            val deviceId = top.string("device_id"); val variant = top.string("variant")
            if (!Version.ID.matches(deviceId) || !Version.ID.matches(variant)) throw JsonException("feed: bad device_id or variant")
            val serial = top.long("serial")
            if (serial < 1) throw JsonException("feed: serial must be 1 or more")
            val issued = time(top, "issued", "feed"); val expires = time(top, "expires", "feed")
            val span = Instant.parse(expires).toEpochMilli() - Instant.parse(issued).toEpochMilli()
            if (span <= 0 || span > MAX_VALID_MS) throw JsonException("feed: expires must be after issued, by at most 90 days")
            val seen = HashSet<Long>()
            val releases = top.list("releases").mapIndexed { n, v ->
                val r = release(Fields.of(v, "release $n"), "release $n")
                if (!seen.add(r.build)) throw JsonException("release $n: build ${r.build} is listed twice")
                r
            }
            return Feed(feed, deviceId, variant, serial, issued, expires, releases)
        }

        private fun release(f: Fields, where: String): Release {
            val kind = Kind.of(f.string("kind"))
            val compression = f.stringOrNull("compression")
            var r = Release(
                kind = kind, name = f.string("name"), build = f.long("build"), base = f.string("base"),
                payload = f.string("payload"), size = f.long("size"), sha256 = f.string("sha256"),
                date = f.string("date"), notes = f.string("notes"), minBuild = f.longOr("min_build", 0),
                notesPath = f.stringOrNull("notes_path"), compression = compression,
            )
            if (!NAME.matches(r.name)) throw JsonException("$where: bad name")
            if (r.build < 1) throw JsonException("$where: build must be 1 or more")
            if (!NAME.matches(r.base)) throw JsonException("$where: bad base")
            if (!safePath(r.payload)) throw JsonException("$where: bad payload path")
            if (r.notesPath != null && !safePath(r.notesPath!!)) throw JsonException("$where: bad notes path")
            if (r.size < 1) throw JsonException("$where: size must be 1 or more")
            if (!Bytes.isSha256Hex(r.sha256)) throw JsonException("$where: sha256 must be 64 lowercase hex digits")
            if (!DATE.matches(r.date)) throw JsonException("$where: date must be YYYY-MM-DD")
            if (r.notes.isBlank()) throw JsonException("$where: notes are empty")
            if (r.minBuild < 0 || r.minBuild >= r.build) throw JsonException("$where: min_build must be below build")
            if (kind == Kind.SYSTEM && compression == "zstd") {
                // a system release this updater can install: the raw image's size and hash are required
                r = r.copy(unpackedSize = f.long("unpacked_size"), unpackedSha256 = f.string("unpacked_sha256"))
                if (r.unpackedSize < 1 || r.unpackedSize % 512 != 0L) throw JsonException("$where: unpacked_size must be whole sectors")
                if (!Bytes.isSha256Hex(r.unpackedSha256)) throw JsonException("$where: unpacked_sha256 must be 64 lowercase hex digits")
            }
            return r
        }
    }
}
