// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** A provider in memory, with switches for what it cannot do and for a permission lost half way. */
class FakeTree(override val caps: ProviderCaps) : TreeBackend {
    class Doc(val parent: String, var name: String, var bytes: ByteArray = ByteArray(0))
    val docs = LinkedHashMap<String, Doc>()
    private var next = 0
    var revokeAfterBytes: Int = -1
    var corruptOnRead = false

    fun names(parent: String = "root") = docs.values.filter { it.parent == parent }.map { it.name }.sorted()

    override fun exists(parent: String, name: String) = docs.values.any { it.parent == parent && it.name.equals(name, ignoreCase = true) }
    override fun createFile(parent: String, name: String, mime: String): String { val id = "d${next++}"; docs[id] = Doc(parent, name); return id }
    override fun createFolder(parent: String, name: String): String = createFile(parent, name, "vnd.android.document/directory")
    override fun openWrite(doc: String): OutputStream {
        val d = docs[doc] ?: throw IllegalArgumentException("gone")
        return object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (revokeAfterBytes in 0 until size() + len) { d.bytes = toByteArray(); throw SecurityException("Permission Denial") }
                super.write(b, off, len); d.bytes = toByteArray()
            }
        }
    }
    override fun openRead(doc: String): InputStream {
        val b = docs[doc]?.bytes ?: throw IllegalArgumentException("gone")
        return ByteArrayInputStream(if (corruptOnRead) b.copyOf().also { if (it.isNotEmpty()) it[0] = (it[0] + 1).toByte() } else b)
    }
    override fun rename(doc: String, name: String): String { if (!caps.rename) throw UnsupportedOperationException(); docs.getValue(doc).name = name; return doc }
    override fun delete(doc: String) { if (!caps.delete) throw UnsupportedOperationException(); docs.remove(doc) }
}

class TreeCopyTest {
    private val full = ProviderCaps(write = true, createFolder = true, rename = true, delete = true, reread = true)
    private val data = ByteArray(700_000) { (it * 31).toByte() }
    private fun src(): () -> InputStream = { ByteArrayInputStream(data) }

    @Test fun stagedThenNamedAndChecked() {
        val t = FakeTree(full)
        t.createFile("root", "a.bin", "x")
        val r = TreeCopy.copyIn(src(), t, "root", "a.bin", "application/octet-stream")
        assertTrue(r.verified)
        assertEquals("a (2).bin", r.name)
        assertEquals(listOf("a (2).bin", "a.bin"), t.names())
        assertEquals(Hash.of(ByteArrayInputStream(data)).first, r.hash)
    }

    @Test fun withoutRenameWritesStraightToTheName() {
        val t = FakeTree(full.copy(rename = false))
        val r = TreeCopy.copyIn(src(), t, "root", "a.bin", "x")
        assertEquals(listOf("a.bin"), t.names())
        assertTrue(r.verified)
    }

    @Test fun withoutRereadIsMarkedNotChecked() {
        val t = FakeTree(full.copy(reread = false))
        assertFalse(TreeCopy.copyIn(src(), t, "root", "a.bin", "x").verified)
    }

    @Test fun mismatchOnReadBackIsRemoved() {
        val t = FakeTree(full).apply { corruptOnRead = true }
        assertThrows(VerifyException::class.java) { TreeCopy.copyIn(src(), t, "root", "a.bin", "x") }
        assertEquals(emptyList<String>(), t.names())
    }

    @Test fun permissionRevokedMidJobLeavesNothing() {
        val t = FakeTree(full).apply { revokeAfterBytes = 300_000 }
        val e = assertThrows(FilesException::class.java) { TreeCopy.copyIn(src(), t, "root", "a.bin", "x") }
        assertEquals("Access lost", e.message)
        assertEquals(emptyList<String>(), t.names())
    }

    @Test fun withoutDeleteAFailureSaysAPartialCopyIsLeft() {
        val t = FakeTree(full.copy(delete = false)).apply { revokeAfterBytes = 300_000 }
        val e = assertThrows(PartialLeftException::class.java) { TreeCopy.copyIn(src(), t, "root", "a.bin", "x") }
        assertEquals("Failed; partial copy left", e.message)
        assertEquals(1, t.names().size)
    }

    @Test fun readOnlyRefused() {
        assertThrows(PolicyException::class.java) { TreeCopy.copyIn(src(), FakeTree(full.copy(write = false)), "root", "a", "x") }
    }

    @Test fun intoLocalStorageStagedCheckedAndNamed() {
        World().use { w ->
            w.write(w.volA.resolve("in/a.bin"), "taken")
            val b = LocalTreeBackend(w.policy)
            val r = TreeCopy.copyIn(src(), b, w.volA.resolve("in").toString(), "a.bin", "x")
            assertTrue(r.verified)
            assertEquals("a (2).bin", r.name)
            assertEquals(r.hash, Hash.of(w.volA.resolve("in/a (2).bin")).first)
            assertTrue(w.parts().isEmpty())
            assertThrows(PolicyException::class.java) { TreeCopy.copyIn(src(), b, w.outside.toString(), "a.bin", "x") }
        }
    }

    @Test fun cancelRemovesPartial() {
        val t = FakeTree(full)
        val c = CancelToken().apply { cancel() }
        assertThrows(CancelledException::class.java) { TreeCopy.copyIn(src(), t, "root", "a.bin", "x", c) }
        assertEquals(emptyList<String>(), t.names())
    }
}
