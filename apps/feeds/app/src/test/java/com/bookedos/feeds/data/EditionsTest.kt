// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.data

import androidx.test.core.app.ApplicationProvider
import com.bookedos.feeds.core.ParsedFeed
import com.bookedos.feeds.core.ParsedItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

/** The Edition's timing and membership (the Feeds design, finding 4). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditionsTest {
    private lateinit var store: Store
    private lateinit var ed: Editions
    private var feed = 0L
    private var n = 0
    private val at630 = 390

    private fun time(day: Int, h: Int, m: Int = 0) = Calendar.getInstance().apply { clear(); set(2026, Calendar.DECEMBER, day, h, m) }.timeInMillis
    private fun arrive(count: Int, now: Long) = store.ingest(feed, ParsedFeed("F", "", "", "", "", List(count) { n++; ParsedItem("a$n", "https://f.test/$n", "", "Story $n", "", now, null, "", "<p>x</p>", "", emptyList(), emptyList()) }, "rss"),
        "", "", now, { it }, { it }, { false })

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Denver"))
        store = Store(Db.memory(ApplicationProvider.getApplicationContext()).writableDatabase)
        ed = Editions(store)
        feed = store.addFeed("https://f.test/feed", "F", now = time(1, 8))
    }

    @Test fun theTargetIsTheLatestTimeAtOrBeforeNow() {
        assertEquals(time(2, 6, 30), ed.due(time(2, 9), at630))
        assertEquals(time(1, 6, 30), ed.due(time(2, 6, 0), at630))
        assertEquals(time(3, 6, 30), ed.next(time(2, 9), at630))
    }

    @Test fun anIssueHoldsWhatArrivedSinceTheLastOne() {
        arrive(3, time(1, 20))
        val first = ed.makeIfDue(time(2, 6, 31), at630)
        assertNotNull(first); assertEquals(3, first!!.count)
        assertNull("made once per target", ed.makeIfDue(time(2, 9), at630))
        arrive(2, time(2, 12))
        val second = ed.makeIfDue(time(3, 7), at630)
        assertEquals(2, second!!.count)
    }

    @Test fun aTabletAsleepAtTheTimeCatchesUpAndSaysWhen() {
        arrive(2, time(1, 20))
        val e = ed.makeIfDue(time(2, 11, 15), at630)!!
        assertEquals(time(2, 6, 30), e.target)
        assertEquals(time(2, 11, 15), e.made)
    }

    @Test fun nothingNewMakesNoIssue() {
        assertNull(ed.makeIfDue(time(2, 7), at630))
        arrive(1, time(2, 8))
        assertNotNull("the next one still gathers from the same start", ed.makeIfDue(time(3, 7), at630))
    }

    @Test fun movingTheTimeLaterInTheDayNeverMakesABackDatedIssue() {
        arrive(2, time(1, 20))
        assertNotNull(ed.makeIfDue(time(2, 9), at630))                // today 6:30 AM made
        arrive(1, time(2, 10))
        // at noon the time moves to 5 PM: the due target is yesterday 5 PM, before today's issue: not made
        assertNull(ed.makeIfDue(time(2, 12), 17 * 60))
        assertNotNull(ed.makeIfDue(time(2, 17, 5), 17 * 60))          // today 5 PM is new
    }

    @Test fun aRetryAfterACrashKeepsTheBoundary() {
        arrive(2, time(1, 20))
        // a crash after the boundary was stored and before the issue was built
        store.db.execSQL("INSERT INTO editions(target, boundary, ready) VALUES (?, ?, 0)", arrayOf<Any>(time(2, 6, 30), store.meta("seq")!!.toLong()))
        arrive(3, time(2, 6, 40))                                     // more arrives before the retry
        val e = ed.makeIfDue(time(2, 7), at630)!!
        assertEquals("only what arrived before the stored boundary", 2, e.count)
        assertTrue(ed.makeIfDue(time(3, 7), at630)!!.count == 3)
    }
}
