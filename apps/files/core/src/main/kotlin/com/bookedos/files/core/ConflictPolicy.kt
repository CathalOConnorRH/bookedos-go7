// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

/** What to do when a name is already taken where things are going. Keep both is the default. */
enum class Clash { KEEP_BOTH, REPLACE, SKIP }

/**
 * Name clashes. Keep both gives "name (2).ext", then (3) and on; a name that already ends in "(n)" goes on from n.
 * Replace is offered only for one single file over one single file, and the engine moves the old file to Trash
 * before the new one is published, so nothing is lost by choosing it.
 */
object ConflictPolicy {

    private val DOUBLE = listOf(".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst")
    private val NUMBERED = Regex("""^(.*) \((\d{1,6})\)$""")

    /** The base and extension of a file name ("report", ".pdf"); a folder, or a name that is only a dot-name, has none. */
    fun split(name: String, isDir: Boolean): Pair<String, String> {
        if (isDir) return name to ""
        val lower = name.lowercase()
        DOUBLE.firstOrNull { lower.endsWith(it) && name.length > it.length }?.let { return name.dropLast(it.length) to name.takeLast(it.length) }
        val dot = name.lastIndexOf('.')
        return if (dot <= 0 || dot == name.length - 1) name to "" else name.substring(0, dot) to name.substring(dot)
    }

    /**
     * The first free "name (n)" for [name]. [taken] is asked of the real folder (it may ignore case, as Android's
     * shared storage and FAT cards do), and also covers names this same job has already chosen.
     */
    fun keepBothName(name: String, isDir: Boolean, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val (base0, ext) = split(name, isDir)
        val m = NUMBERED.matchEntire(base0)
        val base = m?.groupValues?.get(1) ?: base0
        var n = (m?.groupValues?.get(2)?.toIntOrNull() ?: 1) + 1
        while (n < 100_000) {
            val candidate = fit(base, " ($n)$ext")
            if (!taken(candidate)) return candidate
            n++
        }
        throw FilesException("No free name")
    }

    /** Shortens [base] so base + tail stays within 255 UTF-8 bytes, never splitting a character. */
    private fun fit(base: String, tail: String): String {
        var b = base
        while ((b + tail).toByteArray(Charsets.UTF_8).size > 255 && b.isNotEmpty()) {
            b = b.dropLast(1)
            if (b.isNotEmpty() && b.last().isHighSurrogate()) b = b.dropLast(1)
        }
        return b + tail
    }

    /** Replace is for one file over one file only. */
    fun canReplace(itemCount: Int, sourceIsDir: Boolean, targetIsDir: Boolean): Boolean = itemCount == 1 && !sourceIsDir && !targetIsDir
}
