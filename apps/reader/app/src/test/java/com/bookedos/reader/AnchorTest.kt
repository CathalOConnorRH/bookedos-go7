// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import com.bookedos.reader.engine.Book
import org.junit.Assert.assertEquals
import org.junit.Test

/** The text anchor a page is remembered by: plain words the engine's search will match exactly. */
class AnchorTest {
    @Test fun `first run of three plain words, capped at eight`() {
        assertEquals("why your cat grins like that", Book.Anchors.anchorOf("speak first, “why your cat grins like that?”\n“It’s a Cheshire cat,” said the Duchess"))
        assertEquals("one two three four five six seven eight", Book.Anchors.anchorOf("one two three four five six seven eight nine ten."))
    }
    @Test fun `falls back to the longest two-word run, then to raw text`() {
        assertEquals("Chapter One", Book.Anchors.anchorOf("I. Chapter One. II."))
        assertEquals("Alice.", Book.Anchors.anchorOf("Alice."))
        assertEquals("", Book.Anchors.anchorOf("   "))
    }
    @Test fun `apostrophes stay inside words`() {
        assertEquals("I didn't know that Cheshire cats always grinned", Book.Anchors.anchorOf("“I didn't know that Cheshire cats always grinned;"))
    }
}
