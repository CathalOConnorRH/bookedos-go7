// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.feed

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Bytes to text for feeds and OPML files: a byte order mark first, then the XML declaration's encoding, then the HTTP
 * content type's charset, else UTF-8. Bytes that are not valid UTF-8 when nothing named an encoding are read as
 * windows-1252, which is what such feeds nearly always are. ISO-8859-1 is read as windows-1252 too (a superset that
 * gives curly quotes instead of control characters), as browsers do.
 */
internal object Decoding {
    private val WINDOWS_1252: Charset = Charset.forName("windows-1252")
    private val DECL_ENCODING = Regex("""^\s*<\?xml[^>]*?encoding\s*=\s*["']([A-Za-z0-9._:-]+)["']""")
    private val CT_CHARSET = Regex("""charset\s*=\s*["']?([A-Za-z0-9._:-]+)""", RegexOption.IGNORE_CASE)

    fun decode(bytes: ByteArray, contentType: String?): String {
        bom(bytes)?.let { (cs, skip) -> return String(bytes, skip, bytes.size - skip, cs) }
        // UTF-16 without a byte order mark shows itself by the zero byte next to the first '<'.
        if (bytes.size >= 4) {
            if (bytes[0].toInt() == 0 && bytes[1].toInt() == '<'.code) return String(bytes, Charsets.UTF_16BE)
            if (bytes[0].toInt() == '<'.code && bytes[1].toInt() == 0) return String(bytes, Charsets.UTF_16LE)
        }
        // The declaration is ASCII in every ASCII-compatible encoding, so a Latin-1 view of the start is enough.
        val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.ISO_8859_1)
        val declared = DECL_ENCODING.find(head)?.groupValues?.get(1)
        val fromHeader = contentType?.let { CT_CHARSET.find(it)?.groupValues?.get(1) }
        for (name in listOfNotNull(declared, fromHeader)) {
            // A declaration of UTF-16 on bytes that are plainly single-byte (we got here without a BOM) is a lie.
            if (name.lowercase().startsWith("utf-16") || name.lowercase().startsWith("utf-32")) continue
            val cs = charset(name) ?: continue
            return if (cs == Charsets.UTF_8) utf8OrLegacy(bytes) else String(bytes, cs)
        }
        return utf8OrLegacy(bytes)
    }

    private fun bom(b: ByteArray): Pair<Charset, Int>? = when {
        b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() -> Charsets.UTF_8 to 3
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
        else -> null
    }

    private fun charset(name: String): Charset? {
        val n = name.lowercase()
        if (n == "iso-8859-1" || n == "latin1" || n == "latin-1" || n == "us-ascii" || n == "ascii") return WINDOWS_1252
        return try {
            Charset.forName(name)
        } catch (_: Exception) {
            null
        }
    }

    private fun utf8OrLegacy(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        String(bytes, WINDOWS_1252)
    }
}
