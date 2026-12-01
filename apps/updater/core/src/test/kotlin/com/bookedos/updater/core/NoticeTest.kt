// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NoticeTest {
    private fun status(state: String, pending: String? = null, rolled: Map<String, Any?>? = null): Map<String, Any?> =
        mapOf("state" to state, "pending" to pending?.let { mapOf("name" to it) }, "rolled_back" to rolled)

    @Test
    fun nothingToTell() {
        assertNull(Notice.line(null, null))
        assertNull(Notice.line(status("idle"), null))
    }

    @Test
    fun anUpdateIsThere() {
        assertEquals("BookedOS 17.0.5 is available", Notice.line(status("idle"), "17.0.5"))
        assertEquals("BookedOS 17.0.5 is available", Notice.line(null, "17.0.5"))
    }

    @Test
    fun aRestartComesBeforeAnOffer() {
        assertEquals("BookedOS 17.0.5 is ready: restart to finish", Notice.line(status("restart", pending = "17.0.5"), "17.0.5"))
    }

    @Test
    fun quietWhileTheEngineConfirms() {
        assertNull(Notice.line(status("confirming", pending = "17.0.5"), "17.0.6"))
    }

    @Test
    fun anUndoComesFirst() {
        assertEquals("The update to BookedOS 17.0.5 was undone",
            Notice.line(status("idle", rolled = mapOf("build" to 5L, "reason" to "health", "name" to "17.0.5")), "17.0.5"))
        assertEquals("The update to BookedOS 17.0.5 was interrupted",
            Notice.line(status("idle", rolled = mapOf("build" to 5L, "reason" to "interrupted", "name" to "17.0.5")), null))
        assertEquals("The update was undone", Notice.line(status("idle", rolled = mapOf("build" to 5L, "reason" to "starts", "name" to null)), null))
    }
}
