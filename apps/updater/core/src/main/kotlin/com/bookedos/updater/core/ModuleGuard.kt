// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Plan 8.2: Google's own tethering module never reaches this device through a BookedOS update. Our tethering is the
 * project-built one (tools/gsi/build-tethering.py) signed with our APEX key. A module is identified from inside the
 * file (apex_manifest.pb's name, the SHA-1 of apex_pubkey), never by its file name; a .capex is read through its
 * original_apex. The release tool applies the same rule (tools/release/bookedos_release.py check_module).
 */
object ModuleGuard {
    const val TETHER_MODULE = "com.android.tethering"
    const val PROJECT_TETHER_KEY_SHA1 = "123da96d3b7899505f8808fde9b79e58bc117208"
    private val APEX_FILE = Regex("\\.c?apex$")

    fun isModule(path: String) = APEX_FILE.containsMatchIn(path)

    data class Identity(val name: String, val keySha1: String)

    /** Reads the module's identity from a stream of the .apex or .capex; throws [JsonException] if it cannot. */
    fun identity(input: InputStream): Identity {
        val zip = ZipInputStream(input)
        var manifest: ByteArray? = null
        var key: ByteArray? = null
        while (true) {
            val e = zip.nextEntry ?: break
            when (e.name) {
                "original_apex" -> return identity(zip)
                "apex_manifest.pb" -> manifest = zip.readBytes()
                "apex_pubkey" -> key = zip.readBytes()
            }
            if (manifest != null && key != null) break
        }
        if (manifest == null || key == null) throw JsonException("not a readable APEX (no manifest or key)")
        val name = manifestName(manifest) ?: throw JsonException("APEX manifest has no module name")
        return Identity(name, Bytes.hex(MessageDigest.getInstance("SHA-1").digest(key)))
    }

    /** Refuses a tethering module that is not signed with the project key. */
    fun check(path: String, input: InputStream, projectKey: String = PROJECT_TETHER_KEY_SHA1): Identity {
        val id = try { identity(input) } catch (e: JsonException) { throw JsonException("$path: ${e.message}") }
        if (id.name == TETHER_MODULE && id.keySha1 != projectKey)
            throw JsonException("$path: a tethering module signed with key ${id.keySha1.take(12)}, not the project key")
        return id
    }

    /** Field 1 (name) of apex_manifest.pb. */
    private fun manifestName(mf: ByteArray): String? {
        var i = 0
        fun varint(): Long {
            var v = 0L; var s = 0
            while (true) {
                val c = mf[i++].toInt() and 0xff
                v = v or ((c and 0x7f).toLong() shl s); s += 7
                if (c < 0x80) return v
            }
        }
        while (i < mf.size) {
            val tag = varint().toInt()
            when (tag and 7) {
                0 -> varint()
                1 -> i += 8
                2 -> {
                    val n = varint().toInt()
                    if (tag ushr 3 == 1) return String(mf, i, n, Charsets.UTF_8)
                    i += n
                }
                5 -> i += 4
                else -> return null
            }
        }
        return null
    }
}
