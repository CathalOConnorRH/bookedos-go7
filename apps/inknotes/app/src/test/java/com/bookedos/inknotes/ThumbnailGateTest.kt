// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes

import com.bookedos.inknotes.data.ThumbnailGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The notebook list's picture is written again only when the page changed (2026-09-26). */
class ThumbnailGateTest {

    private val page = Any()

    @Test fun `the first leave always writes`() {
        assertTrue(ThumbnailGate().shouldWrite(page, 7, fileExists = true))
    }

    @Test fun `leaving again with nothing changed does not`() {
        val gate = ThumbnailGate()
        gate.written(page, 7)
        assertFalse(gate.shouldWrite(page, 7, fileExists = true))
    }

    @Test fun `a change, a missing file or a page opened again all write`() {
        val gate = ThumbnailGate()
        gate.written(page, 7)
        assertTrue("an edit or new paper bumps the revision", gate.shouldWrite(page, 8, fileExists = true))
        assertTrue("the picture was deleted", gate.shouldWrite(page, 7, fileExists = false))
        assertTrue("the page was loaded again", gate.shouldWrite(Any(), 7, fileExists = true))
    }

    @Test fun `a write that failed is not remembered`() {
        val gate = ThumbnailGate()
        // written() is only called after a successful write, so nothing recorded means try again
        assertTrue(gate.shouldWrite(page, 7, fileExists = false))
        assertTrue(gate.shouldWrite(page, 7, fileExists = false))
    }
}
