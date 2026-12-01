// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime

/**
 * The settings page reads the bridge's state file and button log through ChangedFile (2026-09-26 sweep): it must
 * hand back exactly what a fresh read would, and read again whenever the bridge has written, however the write is
 * done (the bridge renames a new `state` into place and appends to `btn_log`).
 */
class ChangedFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private var parses = 0
    private fun stateOf(f: File) = ChangedFile(f, emptyMap()) { lines -> parses++; parseBridgeState(lines) }

    /** The bridge's way: write a tmp file and rename it over the old one. */
    private fun bridgeWrite(f: File, text: String, mtime: FileTime? = null) {
        val t = File(f.parentFile, f.name + ".tmp"); t.writeText(text)
        if (mtime != null) Files.setLastModifiedTime(t.toPath(), mtime)
        Files.move(t.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    @Test
    fun unchangedFileIsNotReadAgain() {
        val f = tmp.newFile("state"); bridgeWrite(f, "fg=com.a\ntouch_lock=0\n")
        val w = stateOf(f)
        val first = w.read()
        assertEquals(mapOf("fg" to "com.a", "touch_lock" to "0"), first)
        assertSame(first, w.read()); assertSame(first, w.read())
        assertEquals(1, parses)
    }

    @Test
    fun renamedInPlaceWithTheSameSizeAndTimeIsStillSeen() {
        val f = tmp.newFile("state"); val t0 = FileTime.fromMillis(1_700_000_000_000)
        bridgeWrite(f, "cold=12\nwarm=3\n", t0)
        val w = stateOf(f)
        assertEquals("12", w.read()["cold"])
        bridgeWrite(f, "cold=13\nwarm=3\n", t0)   // same length, same time: only the inode tells them apart
        assertEquals("13", w.read()["cold"])
        assertEquals(2, parses)
    }

    @Test
    fun rewrittenInPlaceIsSeen() {
        val f = tmp.newFile("state"); f.writeText("fg=com.a\n")
        val w = stateOf(f)
        assertEquals("com.a", w.read()["fg"])
        f.writeText("fg=com.bb\n")   // same file, new size
        assertEquals("com.bb", w.read()["fg"])
    }

    @Test
    fun appendedLogIsSeen() {
        val f = tmp.newFile("btn_log"); f.writeText("1.0 upper tap\n")
        val w = ChangedFile(f, emptyList(), ::parseBtnLog)
        assertEquals(listOf("1.0 upper tap"), w.read())
        f.appendText("2.0 both held\n")
        assertEquals(listOf("2.0 both held", "1.0 upper tap"), w.read())
    }

    @Test
    fun missingFileReadsEmptyUntilItAppears() {
        val f = File(tmp.root, "state")
        val w = stateOf(f)
        assertEquals(emptyMap<String, String>(), w.read())
        bridgeWrite(f, "fg=com.a\n")
        assertEquals("com.a", w.read()["fg"])
        f.delete()
        assertEquals(emptyMap<String, String>(), w.read())
    }

    @Test
    fun parsesAsTheOldReadDid() {
        // the page's old read: readLines().associate { substringBefore('=') to substringAfter('=', "") }
        val lines = listOf("fg=com.a", "class=", "junk", "k=v=w", "")
        assertEquals(lines.associate { it.substringBefore('=') to it.substringAfter('=', "") }, parseBridgeState(lines))
        // and btn_log's: readLines().takeLast(14).reversed()
        val log = (1..20).map { "$it.0 press $it" }
        assertEquals(log.takeLast(14).reversed(), parseBtnLog(log))
    }
}
