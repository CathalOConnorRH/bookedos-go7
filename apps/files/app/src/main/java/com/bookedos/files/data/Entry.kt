// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.data

import java.util.Locale

/** Where an item lives: a path on a local volume, a document in a provider's tree (SAF), or an entry inside a zip. */
sealed class Ref {
    abstract val key: String
    data class Local(val path: String) : Ref() { override val key get() = "l|${enc(path)}" }
    data class Saf(val tree: String, val doc: String) : Ref() { override val key get() = "s|${enc(tree)}|${enc(doc)}" }
    data class InZip(val zip: String, val inner: String) : Ref() { override val key get() = "z|${enc(zip)}|${enc(inner)}" }

    companion object {
        private fun enc(s: String) = java.net.URLEncoder.encode(s, Charsets.UTF_8)
        private fun dec(s: String) = java.net.URLDecoder.decode(s, Charsets.UTF_8)

        /** The inverse of [key], for recents and bookmarks. */
        fun parse(key: String): Ref? {
            val p = key.split('|')
            return try {
                when (p[0]) {
                    "l" -> Local(dec(p[1]))
                    "s" -> Saf(dec(p[1]), dec(p[2]))
                    "z" -> InZip(dec(p[1]), dec(p[2]))
                    else -> null
                }
            } catch (_: Exception) { null }
        }
    }
}

data class Entry(
    val ref: Ref,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    val mime: String,
    /** Items in a folder, -1 when not counted. */
    val items: Int = -1,
    val isLink: Boolean = false,
    /** SAF document flags (DocumentsContract.Document.FLAG_*), 0 for local. */
    val flags: Int = 0,
) {
    val kind: Kind get() = if (isDir) Kind.FOLDER else Mime.kind(name, mime)
    val hidden: Boolean get() = name.startsWith(".")
}

enum class Kind { FOLDER, TEXT, IMAGE, BOOK, ARCHIVE, AUDIO, DOCUMENT, OTHER }

/** File types by extension first (a file manager sees names, and providers often say octet-stream). */
object Mime {
    private val MAP = mapOf(
        "txt" to "text/plain", "md" to "text/markdown", "csv" to "text/csv", "log" to "text/plain", "json" to "application/json",
        "xml" to "text/xml", "html" to "text/html", "htm" to "text/html", "ini" to "text/plain", "conf" to "text/plain",
        "cfg" to "text/plain", "yaml" to "text/plain", "yml" to "text/plain", "srt" to "text/plain", "kt" to "text/plain",
        "java" to "text/plain", "py" to "text/plain", "sh" to "text/plain", "c" to "text/plain", "h" to "text/plain",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif", "webp" to "image/webp",
        "bmp" to "image/bmp", "heic" to "image/heic", "heif" to "image/heif", "avif" to "image/avif",
        "epub" to "application/epub+zip", "pdf" to "application/pdf", "mobi" to "application/x-mobipocket-ebook",
        "azw" to "application/vnd.amazon.ebook", "azw3" to "application/vnd.amazon.ebook", "fb2" to "application/x-fictionbook+xml",
        "cbz" to "application/vnd.comicbook+zip",
        "zip" to "application/zip", "7z" to "application/x-7z-compressed", "rar" to "application/vnd.rar", "gz" to "application/gzip",
        "tar" to "application/x-tar",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "m4b" to "audio/mp4", "ogg" to "audio/ogg", "opus" to "audio/opus",
        "flac" to "audio/flac", "wav" to "audio/wav",
        "doc" to "application/msword", "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "odt" to "application/vnd.oasis.opendocument.text", "rtf" to "application/rtf",
        "xls" to "application/vnd.ms-excel", "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint", "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "apk" to "application/vnd.android.package-archive",
    )

    /** The types BookedReader opens (its LibraryActivity's VIEW filter). */
    val READER = setOf("application/pdf", "application/epub+zip", "application/x-mobipocket-ebook", "application/vnd.amazon.ebook",
        "application/x-fictionbook+xml", "application/vnd.comicbook+zip")

    fun ext(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun of(name: String, given: String? = null): String =
        MAP[ext(name)] ?: given?.takeIf { it.isNotBlank() && it != "application/octet-stream" } ?: "application/octet-stream"

    fun kind(name: String, mime: String): Kind {
        val m = of(name, mime)
        return when {
            m in READER -> Kind.BOOK
            m == "application/zip" || m.contains("compressed") || m == "application/vnd.rar" || m == "application/gzip" || m == "application/x-tar" -> Kind.ARCHIVE
            m.startsWith("image/") -> Kind.IMAGE
            m.startsWith("audio/") -> Kind.AUDIO
            m.startsWith("text/") || m == "application/json" -> Kind.TEXT
            m.startsWith("application/vnd.") || m == "application/msword" || m == "application/rtf" -> Kind.DOCUMENT
            else -> Kind.OTHER
        }
    }

    /** Opened inside BookedFiles: text up to 2 MiB and pictures. */
    fun previewable(name: String, mime: String): Boolean = kind(name, mime) == Kind.TEXT || (kind(name, mime) == Kind.IMAGE)

    fun isZip(name: String) = ext(name) == "zip"
}
