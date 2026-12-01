// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Hex and SHA-256 helpers (java.util.HexFormat is missing on older Android, so hex is done here). */
object Bytes {
    private const val DIGITS = "0123456789abcdef"

    fun hex(b: ByteArray): String {
        val out = StringBuilder(b.size * 2)
        for (x in b) { out.append(DIGITS[(x.toInt() shr 4) and 15]); out.append(DIGITS[x.toInt() and 15]) }
        return out.toString()
    }

    fun isSha256Hex(s: String): Boolean = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }

    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    fun sha256Hex(b: ByteArray): String = hex(sha256(b))

    fun sha256Hex(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        return hex(md.digest())
    }

    fun sha256Hex(f: File): String = f.inputStream().use { sha256Hex(it) }
}
