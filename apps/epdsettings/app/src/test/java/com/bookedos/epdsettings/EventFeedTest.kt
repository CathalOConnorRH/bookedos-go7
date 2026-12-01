// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

/**
 * The event feed is kept small by the heartbeat (trimEventFeed), not at service start (2026-10-09 audit). The bridge
 * tails the feed from where it last read and, when the file comes back shorter, carries on from its new end, so a line
 * written after a cut and before the bridge's next look was never read: the start used to cut and then write SERVICE_UP,
 * NIGHT, ROTATION and the front window straight away, and on those boots the bridge heard none of them.
 */
class EventFeedTest {
    @get:Rule val tmp = TemporaryFolder()

    private val limit = 200_000L
    private val quiet = 10_000L

    /** A feed past the limit, in whole lines as the service writes them. */
    private fun bigFeed(): File = tmp.newFile("events").also { f ->
        val line = "1760000000000 HEARTBEAT\n"
        f.writeText(line.repeat((limit / line.length + 10).toInt()))
    }

    /** The bridge's tail as epdbridge.c's events_tick has it at b0ce2c1: from the end at first, and from the new end when the file shrinks. */
    private class Tail(private val f: File) {
        private var pos = -1L
        fun look(): List<String> {
            if (!f.exists()) return emptyList()
            val size = f.length()
            if (pos < 0 || size < pos) pos = size
            if (size == pos) return emptyList()
            val out = mutableListOf<String>()
            RandomAccessFile(f, "r").use { r -> r.seek(pos); while (true) { val l = r.readLine() ?: break; out += l; pos = r.filePointer } }
            return out
        }
    }

    @Test
    fun notCutRightAfterALine() {
        // the first heartbeat runs a moment after the start's own lines: the feed is not cut then, nor while lines flow
        val f = bigFeed(); val before = f.length()
        assertFalse(trimEventFeed(f, limit, idleMs = 40, quietMs = quiet))
        assertFalse(trimEventFeed(f, limit, idleMs = quiet - 1, quietMs = quiet))
        assertEquals(before, f.length())
    }

    @Test
    fun notCutUnderTheLimit() {
        val f = tmp.newFile("events"); f.writeText("1760000000000 SERVICE_UP keyguard=1\n")
        assertFalse(trimEventFeed(f, limit, idleMs = 60_000, quietMs = quiet))
        assertEquals("1760000000000 SERVICE_UP keyguard=1\n", f.readText())
    }

    @Test
    fun cutWhenPastTheLimitAndQuiet() {
        val f = bigFeed()
        assertTrue(trimEventFeed(f, limit, idleMs = quiet, quietMs = quiet))
        assertEquals(0L, f.length())
        assertFalse("an empty feed is not cut again", trimEventFeed(f, limit, idleMs = 60_000, quietMs = quiet))
    }

    @Test
    fun missingFeedIsLeftMissing() {
        val f = File(tmp.root, "events")
        assertFalse(trimEventFeed(f, limit, idleMs = 60_000, quietMs = quiet))
        assertFalse(f.exists())
    }

    @Test
    fun startLinesReachTheBridge() {
        val f = bigFeed(); val bridge = Tail(f)
        bridge.look()   // the bridge is up first, at the end of the old feed
        // the service starts: no cut any more, its lines go after the old ones
        f.appendText("1760000000001 SERVICE_UP keyguard=1\n1760000000002 NIGHT 1\n")
        assertEquals(listOf("1760000000001 SERVICE_UP keyguard=1", "1760000000002 NIGHT 1"), bridge.look())
    }

    @Test
    fun theOldStartCutLostTheStartLines() {
        // what the start did until 2026-10-09: cut, then write before the bridge looked again
        val f = bigFeed(); val bridge = Tail(f)
        bridge.look()
        f.writeText("")
        f.appendText("1760000000001 SERVICE_UP keyguard=1\n1760000000002 NIGHT 1\n")
        assertEquals(emptyList<String>(), bridge.look())
    }

    @Test
    fun aQuietCutLosesNothing() {
        // the heartbeat's way: cut once the bridge has read everything; its own line waits a second, and the bridge
        // (which looks every pass of its loop) has seen the empty file by then
        val f = bigFeed(); val bridge = Tail(f)
        bridge.look()
        assertTrue(trimEventFeed(f, limit, idleMs = quiet, quietMs = quiet))
        assertEquals(emptyList<String>(), bridge.look())
        f.appendText("1760000000003 HEARTBEAT\n")
        assertEquals(listOf("1760000000003 HEARTBEAT"), bridge.look())
    }
}
