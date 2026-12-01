// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.mobi

import com.bookedos.reader.engine.model.Block
import com.bookedos.reader.engine.model.Meta
import com.bookedos.reader.engine.model.Resources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A MOBI book through the shared HTML parser: the format's own page marks are the book's structure, not its styling. */
class MobiDocTest {

    private fun shape(blocks: List<Block>) = blocks.joinToString(" ") { if (it is Block.PageBreak) "|" else (it as Block.Paragraph).text }

    @Test fun pageMarksBreakPagesWithThePublisherStylesOnOrOff() {
        val book = MobiBook("<html><body><p>a</p><mbp:pagebreak/><p>b</p><mbp:pagebreak><p>c</p></body></html>", Meta(), Resources.NONE, false, emptyList())
        for (styles in listOf(true, false)) assertEquals("styles $styles", "a | b | c", shape(MobiDoc.of(book, styles).chapters[0].blocks))
    }

    @Test fun aliceKeepsItsPageBreaksWithThePublisherStylesOff() {
        val book = Mobi.open(TestDocs.file("alice.mobi"))
        val on = MobiDoc.of(book, true).chapters[0].blocks.count { it is Block.PageBreak }
        val off = MobiDoc.of(book, false).chapters[0].blocks.count { it is Block.PageBreak }
        assertTrue("breaks with styles on: $on", on > 10)
        assertEquals(on, off)
    }
}
