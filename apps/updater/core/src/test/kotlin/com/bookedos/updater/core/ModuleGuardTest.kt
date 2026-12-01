// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Plan 8.2: a tethering module that is not the project's is refused, by what the file is, not by its name. */
class ModuleGuardTest {
    private val work = T.tempDir("module")
    private val ourKey = "project key bytes".toByteArray()
    private val ourSha1 = Bytes.hex(MessageDigest.getInstance("SHA-1").digest(ourKey))

    private fun zip(vararg entries: Pair<String, ByteArray>, stored: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in entries) {
                val e = ZipEntry(name)
                if (stored) {
                    e.method = ZipEntry.STORED; e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
                    e.crc = java.util.zip.CRC32().apply { update(data) }.value
                }
                z.putNextEntry(e); z.write(data); z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun apex(name: String, key: ByteArray, compressed: Boolean = false): ByteArray {
        val mf = byteArrayOf(0x0a, name.length.toByte()) + name.toByteArray() + byteArrayOf(0x10, 0x01)
        val inner = zip("apex_manifest.pb" to mf, "apex_payload.img" to ByteArray(4096), "apex_pubkey" to key)
        return if (compressed) zip("original_apex" to inner, stored = true) else inner
    }

    @Test
    fun readsTheIdentityFromInside() {
        for (c in listOf(false, true)) {
            val id = ModuleGuard.identity(apex("com.android.tzdata", ourKey, c).inputStream())
            assertEquals("com.android.tzdata", id.name)
            assertEquals(ourSha1, id.keySha1)
        }
    }

    @Test
    fun refusesAForeignTetheringWhateverItIsCalled() {
        for (c in listOf(false, true)) {
            assertThrows(JsonException::class.java) { ModuleGuard.check("/system/apex/x.apex", apex("com.android.tethering", "google".toByteArray(), c).inputStream(), ourSha1) }
            ModuleGuard.check("/system/apex/x.apex", apex("com.android.tethering", ourKey, c).inputStream(), ourSha1)
            ModuleGuard.check("/system/apex/com.google.android.tethering.apex", apex("com.android.wifi", "google".toByteArray(), c).inputStream(), ourSha1)
        }
        assertThrows(JsonException::class.java) { ModuleGuard.check("/system/apex/x.apex", "not a zip".toByteArray().inputStream(), ourSha1) }
    }

    @Test
    fun aPatchBundleCarryingGooglesTetheringCannotBeOpened() {
        val bad = T.Entry("/system/apex/com.google.android.tethering.capex", "replace", apex("com.android.tethering", "google".toByteArray(), true))
        assertThrows(JsonException::class.java) { PatchBundle.open(T.bundle(File(work, "bad.zip"), 7, "a17-1", listOf(bad))) }
        val other = T.Entry("/system/apex/com.google.android.tzdata6.apex", "replace", apex("com.android.tzdata", "google".toByteArray()))
        PatchBundle.open(T.bundle(File(work, "ok.zip"), 7, "a17-1", listOf(other))).close()
    }

    /** The real files, when this machine has them: Google's stock CP4A tethering is refused, ours passes. */
    @Test
    fun theRealTetheringFiles() {
        val base = File(System.getProperty("bookedos.gsiDownloads") ?: "../../../downloads/gsi")
        val stock = File(base, "m5/stock/com.google.android.tethering-cp4a.capex")
        val ours = File(base, "apexbuild-cp4a/boox-tethering-cp4a.capex")
        assumeTrue(stock.isFile && ours.isFile)
        assertThrows(JsonException::class.java) { stock.inputStream().use { ModuleGuard.check(stock.path, it) } }
        assertEquals(ModuleGuard.TETHER_MODULE, ours.inputStream().use { ModuleGuard.check(ours.path, it) }.name)
    }
}
