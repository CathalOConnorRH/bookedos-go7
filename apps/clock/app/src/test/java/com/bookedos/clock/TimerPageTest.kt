// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.os.Looper
import android.view.View
import android.widget.EditText
import com.bookedos.clock.model.Store
import com.bookedos.clock.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File

/** The timer's length, typed on the keyboard into its three fields, or picked from the quick lengths. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TimerPageTest {

    @get:Rule val tmp = TemporaryFolder()
    private lateinit var act: MainActivity
    private lateinit var store: Store

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        store = Store.forTest(File(tmp.root, "clock.json"))
        act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        act.show(MainActivity.TAB_TIMER); idle()
    }

    @After fun tearDown() = Store.reset()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun find(text: String, how: Int = View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION): View {
        // the whole window: Start lives in the action area above the tabs, not in the page (plan section 6)
        val found = ArrayList<View>(); act.window.decorView.findViewsWithText(found, text, how); return found.first()
    }
    private fun field(desc: String) = find(desc) as EditText
    private fun shown() = listOf("Hours", "Minutes", "Seconds").joinToString(":") { field(it).text.toString() }
    private fun type(keys: String) {
        for (k in keys) {
            val f = listOf("Hours", "Minutes", "Seconds").map { field(it) }.firstOrNull { it.hasFocus() } ?: field("Hours")
            f.text.append(k.toString()); idle()
        }
    }
    private fun start() { (find("Start", View.FIND_VIEWS_WITH_TEXT).parent as View).performClick(); idle() }

    @Test fun showsTheLastLengthFirst() = assertEquals("00:05:00", shown())

    @Test fun tenMinutesTypedInTheMinutes() {
        field("Minutes").requestFocus(); idle()
        type("10")
        assertEquals("00:10:00", shown())
        assertTrue("moved on to the seconds", field("Seconds").hasFocus())
        start()
        assertTrue(store.timer.running)
        assertEquals(600_000L, store.timer.durationMs)
    }

    @Test fun anHourAndAHalfFromTheHours() {
        field("Hours").requestFocus(); idle()
        type("0130")
        assertEquals("01:30:00", shown())
    }

    @Test fun theQuickLengthsStillWork() {
        find("15 min").performClick(); idle()
        assertEquals("00:15:00", shown())
        start()
        assertEquals(900_000L, store.timer.durationMs)
    }

    @Test fun afterARunTheFieldsShowItsLengthAgain() {
        find("1 min").performClick(); idle(); start()
        com.bookedos.clock.engine.Timers.reset(act); idle()
        assertEquals("00:01:00", shown())
    }
}
