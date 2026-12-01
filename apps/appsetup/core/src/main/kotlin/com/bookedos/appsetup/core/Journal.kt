// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup.core

import java.io.File

/**
 * What this app keeps between runs, in one file replaced whole (written to a .tmp and synced to disk, the old file
 * kept as .bak, then renamed into place; a damaged or missing file falls back to the .bak):
 * - [owned]: every package this app introduced (it was not on the device before), with the version and time. Our own
 *   record, because Android's installer-of-record changes when F-Droid or Aurora updates a package later. Remove
 *   offers only these; a package that was already there and was only updated by this app is never claimed.
 * - [floors]: the newest version known good of each package (an older one is refused from then on). Raised only from
 *   microG's signed list or from an APK that passed its signature check, never from an unsigned answer.
 * - [microgStamp]: the newest microG list timestamp seen.
 * - [run]: the packages of a setup that has not finished (null when none), and [fresh]: those of them that were not
 *   on the device when it started. Both are written before the first install, so a crash between Android installing
 *   a package and this file recording it is reconciled on the next check ([reconcile]).
 */
data class Journal(
    val owned: Map<String, Owned> = emptyMap(),
    val floors: Map<String, Long> = emptyMap(),
    val microgStamp: Long = 0,
    val run: List<String>? = null,
    val fresh: Set<String> = emptySet(),
) {
    data class Owned(val version: Long, val at: Long)

    fun owns(g: Group): Boolean = Catalog.of(g).any { it.id in owned }

    fun seen(r: Release): Journal = copy(floors = floors + (r.pkg.id to maxOf(r.versionCode, floors[r.pkg.id] ?: 0)))

    /** [r] is installed: its floor rises; it is ours only if it was not on the device just before (fresh) or already ours. */
    fun installed(r: Release, at: Long): Journal {
        val j = seen(r)
        return if (r.pkg.id in fresh || r.pkg.id in owned) j.copy(owned = owned + (r.pkg.id to Owned(r.versionCode, at))) else j
    }

    /**
     * Claims a fresh package found on the device only with Android's word that this app installed it ([byUs]): a crash
     * between the install and the journal. One installed some other way after a run stopped is never claimed.
     */
    fun reconcile(device: Map<String, OnDevice>, at: Long, byUs: (String) -> Boolean): Journal {
        val add = fresh.filter { it !in owned && device[it]?.rightKey == true && byUs(it) }
        return if (add.isEmpty()) this else copy(owned = owned + add.associateWith { Owned(device.getValue(it).versionCode, at) })
    }

    /** Starts (or continues) a run of [ids]. */
    fun begin(ids: List<String>): Journal = copy(run = ids, fresh = if (run != null) fresh else emptySet())

    /** Written just before installing [id], which is not on the device at that moment. */
    fun introducing(id: String): Journal = copy(fresh = fresh + id)

    fun finished(): Journal = copy(run = null, fresh = emptySet())

    fun removed(ids: Collection<String>): Journal = copy(owned = owned - ids.toSet())

    fun toJson(): String = Json.write(linkedMapOf(
        "owned" to owned.mapValues { (_, o) -> linkedMapOf("version" to o.version, "at" to o.at) },
        "floors" to floors,
        "microg_stamp" to microgStamp,
        "run" to run,
        "fresh" to fresh.sorted(),
    ))

    companion object {
        fun parse(text: String): Journal {
            val m = Json.parse(text) as? Map<*, *> ?: throw JsonException("journal is not an object")
            val owned = (m["owned"] as? Map<*, *>)?.mapNotNull { (k, v) ->
                val o = v as? Map<*, *> ?: return@mapNotNull null
                (k as String) to Owned(o["version"] as? Long ?: 0, o["at"] as? Long ?: 0)
            }?.toMap() ?: emptyMap()
            val floors = (m["floors"] as? Map<*, *>)?.mapNotNull { (k, v) -> (v as? Long)?.let { (k as String) to it } }?.toMap() ?: emptyMap()
            val run = (m["run"] as? List<*>)?.filterIsInstance<String>()
            val fresh = (m["fresh"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
            return Journal(owned, floors, m["microg_stamp"] as? Long ?: 0, run, fresh)
        }

        private fun bak(f: File) = File(f.path + ".bak")

        /** The journal, else its last good copy; only when neither exists or is readable, a new one. */
        fun read(f: File): Journal {
            for (c in listOf(f, bak(f))) {
                if (!c.exists()) continue
                try { return parse(c.readText()) } catch (_: Exception) {}
            }
            return Journal()
        }

        /**
         * Replaces the journal whole: the new text is synced in a .tmp; the current file becomes the .bak only if it
         * reads (a damaged one never replaces a good .bak); the .tmp is renamed into place and the folder synced, so the
         * renames survive a power cut too. Throws if it could not; the previous journal stays readable.
         */
        fun write(f: File, j: Journal) {
            val dir = f.absoluteFile.parentFile.also { it.mkdirs() }
            val tmp = File(f.path + ".tmp")
            java.io.FileOutputStream(tmp).use { it.write(j.toJson().toByteArray(Charsets.UTF_8)); it.fd.sync() }
            if (f.exists()) {
                val good = try { parse(f.readText()); true } catch (_: Exception) { false }
                if (good) {
                    val b = bak(f)
                    if (b.exists() && !b.delete()) throw java.io.IOException("could not replace the journal's copy")
                    if (!f.renameTo(b)) throw java.io.IOException("could not keep the journal's copy")
                }
            }
            if (!tmp.renameTo(f)) throw java.io.IOException("could not write the journal")
            syncDir(dir)
        }

        private fun syncDir(dir: File) {
            try {
                java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
            } catch (_: Exception) { /* a filesystem that cannot sync a folder: the file itself is synced */ }
        }
    }
}

/** What is on the device for one package, as the package manager says. */
data class OnDevice(val versionCode: Long, val versionName: String, val rightKey: Boolean)

/** One group's state on the first page. */
enum class GroupState { NONE, PARTLY, READY, OTHER_KEY }

object Status {
    fun of(g: Group, device: Map<String, OnDevice>): GroupState {
        val pkgs = Catalog.of(g).map { device[it.id] }
        return when {
            pkgs.any { it != null && !it.rightKey } -> GroupState.OTHER_KEY
            pkgs.all { it != null } -> GroupState.READY
            pkgs.any { it != null } -> GroupState.PARTLY
            else -> GroupState.NONE
        }
    }

    /** "103.5 MB": the size shown before a download, in decimal megabytes like the stores. */
    fun size(bytes: Long): String = when {
        bytes <= 0 -> ""
        bytes >= 1_000_000 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1_000_000.0)
        else -> "${(bytes + 999) / 1000} KB"
    }
}
