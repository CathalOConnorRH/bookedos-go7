// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup.core

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.jar.JarFile

/** One APK to fetch: [sha256] and [size] come from a signed index (microG) or are null / 0 until the download. */
data class Release(val pkg: Pkg, val versionCode: Long, val versionName: String, val url: String, val sha256: String?, val size: Long)

class SourceException(message: String) : Exception(message)

fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun sha256(f: File): String = f.inputStream().use { sha256(it) }

fun sha256(input: InputStream): String {
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(64 * 1024)
    while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
    return md.digest().joinToString("") { "%02x".format(it) }
}

/**
 * microG's repository, F-Droid's index v2 format: entry.jar (signed with the repository key) names index-v2.json with
 * its SHA-256 and size; the index lists each version's file with its SHA-256 and size. So every byte installed from
 * microG traces back to the pinned key, and the timestamp stops an older signed index from being replayed.
 */
object MicrogIndex {
    data class Entry(val timestamp: Long, val indexName: String, val indexSha256: String, val indexSize: Long)

    /** Reads entry.json from [jar] only if it is signed by [key]; refuses an entry older than [notBefore]. */
    fun entry(jar: File, key: String = Catalog.MICROG_KEY, notBefore: Long = 0): Entry {
        val text = JarFile(jar, true).use { jf ->
            val e = jf.getJarEntry("entry.json") ?: throw SourceException("microG's list has no entry.json")
            val bytes = jf.getInputStream(e).use { it.readBytes() }      // read in full: the signature is checked as it is read
            val certs = e.certificates ?: throw SourceException("microG's list is not signed")
            val keys = certs.filterIsInstance<X509Certificate>().map { sha256(it.encoded) }
            if (key.lowercase(Locale.US) !in keys) throw SourceException("microG's list is signed with a key this device does not know")
            String(bytes, Charsets.UTF_8)
        }
        val root = Json.parse(text)
        val f = Fields.of(root, "entry.json")
        val index = Fields.of((root as Map<*, *>)["index"], "entry.json index")
        val stamp = f.long("timestamp")
        if (stamp < notBefore) throw SourceException("microG's list is older than one this device has already seen")
        return Entry(stamp, index.string("name"), index.string("sha256").lowercase(Locale.US), index.long("size"))
    }

    /** Checks [index] against [entry] and returns the newest acceptable release of each of [wanted]. */
    fun releases(entry: Entry, index: ByteArray, wanted: List<Pkg>, sdk: Int, floors: Map<String, Long> = emptyMap(),
                 base: String = Catalog.MICROG_REPO): List<Release> {
        if (index.size.toLong() != entry.indexSize || sha256(index) != entry.indexSha256)
            throw SourceException("microG's app list did not match its signature")
        @Suppress("UNCHECKED_CAST")
        val packages = (Json.parse(String(index, Charsets.UTF_8)) as? Map<String, Any?>)?.get("packages") as? Map<String, Any?>
            ?: throw SourceException("microG's app list has no packages")
        return wanted.map { pkg ->
            val versions = ((packages[pkg.id] as? Map<*, *>)?.get("versions") as? Map<*, *>)?.values ?: emptyList()
            val floor = maxOf(pkg.floor, floors[pkg.id] ?: 0)
            versions.mapNotNull { v ->
                val m = v as? Map<*, *> ?: return@mapNotNull null
                val file = m["file"] as? Map<*, *> ?: return@mapNotNull null
                val man = m["manifest"] as? Map<*, *> ?: return@mapNotNull null
                val code = man["versionCode"] as? Long ?: return@mapNotNull null
                val min = ((man["usesSdk"] as? Map<*, *>)?.get("minSdkVersion") as? Long) ?: 1
                val name = file["name"] as? String ?: return@mapNotNull null
                if (code < floor || min > sdk || name.contains("..")) return@mapNotNull null
                Release(pkg, code, (man["versionName"] as? String ?: "$code").removePrefix("v"), base + "/" + name.removePrefix("/"),
                    (file["sha256"] as? String)?.lowercase(Locale.US), file["size"] as? Long ?: 0)
            }.maxByOrNull { it.versionCode } ?: throw SourceException("microG's list has no usable version of ${pkg.name}")
        }
    }
}

/**
 * F-Droid's own client and Aurora Store come from f-droid.org. Its full signed index is 73 MB, too much for this device
 * to read for two apps, so the version comes from F-Droid's package API (over HTTPS) and the APK is trusted only for
 * its pinned signing key, its package name and the exact version asked for, never below the floor.
 */
object FdroidApi {
    fun release(json: String, pkg: Pkg, floors: Map<String, Long> = emptyMap(), repo: String = Catalog.FDROID_REPO): Release {
        val m = Json.parse(json) as? Map<*, *> ?: throw SourceException("F-Droid's answer for ${pkg.name} was not readable")
        if (m["packageName"] != pkg.id) throw SourceException("F-Droid answered for a different app")
        val code = m["suggestedVersionCode"] as? Long ?: throw SourceException("F-Droid gave no version of ${pkg.name}")
        if (code < maxOf(pkg.floor, floors[pkg.id] ?: 0)) throw SourceException("F-Droid offered an older ${pkg.name} than this device has already seen")
        val name = (m["packages"] as? List<*>)?.mapNotNull { it as? Map<*, *> }?.firstOrNull { it["versionCode"] == code }?.get("versionName") as? String ?: "$code"
        return Release(pkg, code, name, "$repo/${pkg.id}_$code.apk", null, 0)
    }
}
