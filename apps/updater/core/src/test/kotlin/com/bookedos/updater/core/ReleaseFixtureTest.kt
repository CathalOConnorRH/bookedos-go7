// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * The two halves meet here: release-fixture/ was written by the release tool (tools/release/bookedos_release.py
 * make-fixture: bundle built from a v2 identity, notes approved, test recorded, a root-signed key list naming a test
 * release key, the stable feed signed with that key, all with openssl), and this code must accept it end to end.
 * Only the public halves of the throwaway test keys are in the fixture.
 */
class ReleaseFixtureTest {
    companion object {
        fun res(name: String): ByteArray = ReleaseFixtureTest::class.java.getResourceAsStream("/release-fixture/$name")!!.use { it.readBytes() }
        val roots get() = listOf(Verifier.publicKey(res("test-root.pub.pem")))
        val version get() = Version.parse(String(res("version.json")))
        @Suppress("UNCHECKED_CAST")
        val channel get() = Channel.parse(Json.parse(String(res("channel.json"))) as Map<String, Any?>)!!
        val keys get() = res("v2/keys.json")
        val feed get() = res("v2/go7/lineage/go7-lineage-stable.json")
        const val BUILD = 2026112001L
        val bundle get() = res("v2/go7/lineage/releases/$BUILD/go7-bookedos-1.0.2-patch.zip")
    }

    @Test
    fun theToolsSiteVerifiesAndParses() {
        assertTrue(version.v2)
        val v = Trust.check(keys, feed, roots, version, channel, Floors(), Kit.NOW, Kit.STABLE)
        assertEquals(Verifier.fingerprint(Verifier.publicKey(res("test-release.pub.pem"))), v.signer)
        assertEquals(1L, v.keyDoc.serial); assertEquals(listOf("release-1"), v.keyDoc.active.map { it.id })
        val f = v.feed
        assertEquals(Kit.STABLE, f.feed); assertEquals(2L, f.serial); assertEquals("go7", f.deviceId); assertEquals("lineage", f.variant)
        assertEquals("2026-11-20T12:00:00Z", f.issued); assertEquals("2027-01-04T12:00:00Z", f.expires)
        val r = f.releases.single()
        assertEquals(Kind.PATCH, r.kind); assertEquals("1.0.2", r.name); assertEquals(BUILD, r.build); assertEquals("lineage-1.0.1", r.base)
        assertEquals("releases/$BUILD/go7-bookedos-1.0.2-patch.zip", r.payload); assertEquals("releases/$BUILD/notes.md", r.notesPath)
        assertEquals("Test release.\n\n- A sample tool, for the engine's own tests.\n- Café check: accents survive.", r.notes)
        assertEquals(r.size, bundle.size.toLong()); assertEquals(r.sha256, Bytes.sha256Hex(bundle))
        assertEquals(r.notes + "\n", String(res("v2/go7/lineage/releases/$BUILD/notes.md")))
        assertEquals(r, Selector.pick(version.installed(), f))
        assertEquals(null, Selector.pick(version.copy(build = BUILD).installed(), f))
        // the serial-named copies are the same envelopes
        assertEquals(String(feed), String(res("v2/go7/lineage/feeds/go7-lineage-stable.2.json")))
        assertEquals(String(keys), String(res("v2/keys/1.json")))
    }

    @Test
    fun aChangedFeedOrAnotherRootIsRefused() {
        @Suppress("UNCHECKED_CAST")
        val env = Json.parse(String(feed)) as Map<String, Any?>
        val signed = String(Base64.getDecoder().decode(env["signed"] as String)).replace("1.0.2", "1.9.9")
        val changed = Json.write(env + ("signed" to Base64.getEncoder().encodeToString(signed.toByteArray()))).toByteArray()
        assertThrows(Untrusted::class.java) { Trust.check(keys, changed, roots, version, channel, Floors(), Kit.NOW) }
        assertThrows(Untrusted::class.java) { Trust.check(keys, feed, listOf(Kit.pair().public), version, channel, Floors(), Kit.NOW) }
        assertThrows(Untrusted::class.java) { Trust.check(feed, feed, roots, version, channel, Floors(), Kit.NOW) }      // a feed is no key list
        assertThrows(Untrusted::class.java) { Trust.check(keys, keys, roots, version, channel, Floors(), Kit.NOW) }      // nor a key list a feed
    }

    @Test
    fun theToolsBundleAppliesAndUndoes() {
        val work = T.tempDir("fixture")
        val zip = File(work, "bundle.zip").apply { writeBytes(bundle) }
        val root = File(work, "root")
        T.write(root, "/system/bin/sample-tool", "old")
        T.write(root, "/system/app/Retired/Retired.apk", "retired")
        val before = T.tree(root)
        val meta = ArrayList<String>()
        val a = PatchApplier(DirFsOps(root) { f, mode, uid, gid, label -> meta.add("${f.name} ${Integer.toOctalString(mode)} $uid:$gid $label") })
        PatchBundle.open(zip).use { b ->
            assertEquals(BUILD, b.build); assertEquals("lineage-1.0.1", b.base); assertEquals(listOf("com.bookedos.sample"), b.compile)
            assertEquals(
                listOf("/system/app/Retired/Retired.apk", "/system/bin/sample-tool", "/system/etc/bookedos/sample.conf", "/system/etc/bookedos/version.json"),
                b.files.map { it.path },
            )
            a.apply(b)
        }
        assertEquals("#!/system/bin/sh\necho sample\n", T.read(root, "/system/bin/sample-tool"))
        assertFalse(File(root, "system/app/Retired/Retired.apk").exists())
        // the identity carried forward: only name and build changed
        assertEquals(version.copy(name = "1.0.2", build = BUILD), Version.parse(T.read(root, "/system/etc/bookedos/version.json")))
        assertTrue(meta.toString(), "sample-tool.bookedos-new 755 0:2000 u:object_r:system_file:s0" in meta)
        a.undo()
        assertEquals(before, T.tree(root))
    }
}
