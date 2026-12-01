// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.ui.LibraryActivity
import org.junit.Assert.assertEquals
import org.junit.Test

/** A loan's download on the shelf (2026-10-31: "Downloading" stayed with nothing running, after no Wi-Fi). */
class ShelfOfflineStateTest {
    private fun rec(wanted: Boolean, stored: Boolean) = LibbyStore.Offline("1", wanted, stored, "", 0L, 0L)

    @Test fun downloadingOnlyWhileOneRuns() {
        assertEquals(-1, LibraryActivity.offlineState(null, null))
        assertEquals(-1, LibraryActivity.offlineState(rec(wanted = false, stored = true), null))
        assertEquals(100, LibraryActivity.offlineState(rec(wanted = true, stored = true), null))
        assertEquals(0, LibraryActivity.offlineState(rec(wanted = true, stored = false), 0))
        assertEquals(40, LibraryActivity.offlineState(rec(wanted = true, stored = false), 40))
        assertEquals("asked for, nothing running: no line", -1, LibraryActivity.offlineState(rec(wanted = true, stored = false), null))
    }
}
