// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The install or restart in flight (agreed design, point 6, and the sign-off's finding 2). */
class PendingTest {
    private val t0 = 1_763_300_000_000L
    private val install = Marker("a1", Marker.INSTALL, t0, "0.0.3")
    private val restart = Marker("r1", Marker.RESTART, t0, "0.0.3")

    @Test fun answerNamingTheIdEndsItWithItsError() {
        assertEquals(Outcome.Done("The update's files do not match its file list"),
            Pending.reconcile(install, mapOf("handled" to "a1", "error" to "The update's files do not match its file list", "state" to "idle"), t0 + 5_000))
        assertEquals(Outcome.Done(null), Pending.reconcile(install, mapOf("handled" to "a1", "state" to "restart"), t0 + 5_000))
    }

    @Test fun successHiddenByALaterDailyAnswerIsStillSeen() {
        // the engine installed, published "restart", then answered the daily job: handled names the daily request
        assertEquals(Outcome.Done(null), Pending.reconcile(install, mapOf("handled" to "daily-9", "state" to "restart"), t0 + 60_000))
    }

    @Test fun anOlderIdleStatusKeepsWaiting() {
        assertEquals(Outcome.Keep, Pending.reconcile(install, mapOf("handled" to "old", "state" to "idle"), t0 + 60_000))
        assertEquals(Outcome.Keep, Pending.reconcile(install, null, t0 + 60_000))
    }

    @Test fun rollbackOrConfirmingEndsAnInstall() {
        assertEquals(Outcome.Done(null), Pending.reconcile(install, mapOf("state" to "confirming"), t0 + 1))
        assertEquals(Outcome.Done(null), Pending.reconcile(install, mapOf("state" to "idle", "rolled_back" to mapOf("name" to "0.0.3")), t0 + 1))
    }

    @Test fun pastTheDeadlineItIsDropped() {
        val o = Pending.reconcile(install, mapOf("state" to "idle"), t0 + Marker.INSTALL_MS + 1)
        assertTrue(o is Outcome.Expired)
        assertEquals("The install did not finish. Try again.", (o as Outcome.Expired).message)
        assertTrue(Pending.reconcile(restart, mapOf("state" to "restart"), t0 + Marker.RESTART_MS + 1) is Outcome.Expired)
    }

    @Test fun aClockThatJumpedBackDropsIt() {
        assertTrue(Pending.reconcile(install, mapOf("state" to "idle"), t0 - 10 * 60_000) is Outcome.Expired)
    }

    @Test fun restartEndsWhenTheStateMovesOn() {
        assertEquals(Outcome.Keep, Pending.reconcile(restart, mapOf("state" to "restart"), t0 + 10_000))
        assertEquals(Outcome.Done(null), Pending.reconcile(restart, mapOf("state" to "confirming"), t0 + 10_000))
        assertEquals(Outcome.Done("Nothing is waiting for a restart"), Pending.reconcile(restart, mapOf("handled" to "r1", "error" to "Nothing is waiting for a restart", "state" to "idle"), t0 + 1_000))
    }

    @Test fun markerSurvivesAWriteAndRead() {
        val f = File(Files.createTempDirectory("pending").toFile(), "pending.json")
        Pending.write(f, install)
        assertEquals(install, Pending.read(f))
        f.writeText("{broken")
        assertEquals(null, Pending.read(f))
    }
}
