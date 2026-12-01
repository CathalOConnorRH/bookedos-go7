// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files

import com.bookedos.files.data.Kind
import com.bookedos.files.data.Mime
import com.bookedos.files.data.Ref
import com.bookedos.files.ui.Natural
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogicTest {

    @Test fun refKeysRoundTrip() {
        val refs = listOf(
            Ref.Local("/storage/emulated/0/Books/A | B #1.epub"),
            Ref.Saf("content://com.android.externalstorage.documents/tree/primary%3ADocs", "primary:Docs/x|y.pdf"),
            Ref.InZip("/storage/emulated/0/a.zip", "dir/b.txt"),
        )
        for (r in refs) assertEquals(r, Ref.parse(r.key))
        assertNull(Ref.parse("q|x"))
        assertNull(Ref.parse("garbage"))
    }

    @Test fun kindsByExtension() {
        assertEquals(Kind.BOOK, Mime.kind("Dune.EPUB", "application/octet-stream"))
        assertEquals(Kind.BOOK, Mime.kind("a.pdf", ""))
        assertEquals(Kind.BOOK, Mime.kind("a.mobi", ""))
        assertEquals(Kind.TEXT, Mime.kind("notes.md", ""))
        assertEquals(Kind.IMAGE, Mime.kind("x.jpeg", ""))
        assertEquals(Kind.ARCHIVE, Mime.kind("x.zip", ""))
        assertEquals(Kind.OTHER, Mime.kind("x.bin", "application/octet-stream"))
        assertEquals("text/plain", Mime.of("readme", "text/plain"))
        assertTrue(Mime.of("a.epub") in Mime.READER)
    }

    @Test fun naturalOrder() {
        val names = listOf("File 10.txt", "file 2.txt", "File 1.txt", "a", "B", "File 02.txt")
        assertEquals(listOf("a", "B", "File 1.txt", "file 2.txt", "File 02.txt", "File 10.txt"), names.sortedWith(Natural))
    }
}
