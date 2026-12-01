// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.bookedos.clock.engine.Clocks
import com.bookedos.clock.engine.RingService
import com.bookedos.clock.engine.Scheduler
import com.bookedos.clock.engine.Timers
import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Days
import com.bookedos.clock.model.Now
import com.bookedos.clock.model.Store
import com.bookedos.clock.ui.CityRowSheet
import com.bookedos.clock.ui.Design
import com.bookedos.clock.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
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
import java.util.TimeZone

/** The page geometry and the layout of Alarms, Clock and Timer (plan sections 2 and 6), on the Go 7's 595 x 790 dp. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-xhdpi")
class LayoutTest {

    @get:Rule val tmp = TemporaryFolder()
    private lateinit var act: MainActivity
    private lateinit var store: Store
    private var clock = Now(1_794_765_360_000L, 3_600_000L, 4)

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        Clocks.fake = { clock }
        store = Store.forTest(File(tmp.root, "clock.json"))
        RingService.forgetForTest()
        act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
    }

    @After fun tearDown() { Clocks.fake = null; Store.reset(); RingService.forgetForTest() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun open(tab: Int) { act.show(tab); idle() }

    private fun shown(): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(act.window.decorView)
        return out
    }
    private fun texts() = shown().filterIsInstance<TextView>().map { it.text.toString() }
    private fun tap(label: String) {
        val v = shown().filterIsInstance<TextView>().first { it.text.toString() == label }
        (if (v.isClickable) v else v.parent as View).performClick(); idle()
    }
    private fun dp(v: Float) = Design.dp(act, v)

    // ------------------------------------------------------------------ geometry

    @Test fun headerActionAreaAndTabsHaveTheirHeights() {
        open(MainActivity.TAB_ALARMS)
        val title = shown().filterIsInstance<TextView>().first { it.text.toString() == "Alarms" && it.textSize > dp(20f) }
        assertEquals("header 56 dp", dp(56f), (title.parent as View).height)
        val add = shown().filterIsInstance<TextView>().first { it.text.toString() == "Add alarm" }
        val slot = add.parent.parent.parent as View          // label, pill, action row, the fixed slot
        assertEquals("action area 64 dp", dp(64f), slot.height)
        val tabLabel = shown().filterIsInstance<TextView>().first { it.text.toString() == "Stopwatch" }
        val bar = tabLabel.parent.parent as View
        assertEquals("tab bar 64 dp", dp(64f), bar.height)
        val xy = IntArray(2); slot.getLocationInWindow(xy); val bxy = IntArray(2); bar.getLocationInWindow(bxy)
        assertEquals("the action area sits right above the tabs (and their hairline)", bxy[1], xy[1] + slot.height + 1)
    }

    // ------------------------------------------------------------------ alarms

    @Test fun noAlarmsSaysSoOnceWithTheActionOnly() {
        open(MainActivity.TAB_ALARMS)
        val t = texts()
        assertEquals(t.toString(), 1, t.count { it.contains("alarm", ignoreCase = true) && it != "Alarms" && it != "Add alarm" })
        assertTrue("No alarms" in t)
        assertTrue("Add alarm" in t)
        assertFalse("no header +", shown().any { it.contentDescription == "add" })
    }

    @Test fun rowsAre88dpWithTheirOwnOnOffAndDoNotMoveWhenSwitched() {
        Scheduler.save(act, Alarm(1, 7, 0, Days.WEEKDAYS, label = "Wake up"))
        Scheduler.save(act, Alarm(2, 8, 30, Days.WEEKEND, enabled = false))
        open(MainActivity.TAB_ALARMS)
        val t = texts()
        assertTrue(t.toString(), "NEXT ALARM" in t && "Weekdays · Wake up" in t)
        val onOff = shown().filterIsInstance<Design.OnOff>()
        assertEquals(listOf("On", "Off"), onOff.map { it.text.toString() })
        assertEquals(dp(48f), onOff[0].height)
        val row1 = onOff[0].parent as View
        assertEquals(dp(88f), row1.height)
        onOff[1].performClick(); idle()
        assertTrue(store.alarm(2)!!.enabled)
        val after = shown().filterIsInstance<Design.OnOff>()
        assertSame("rows kept, not rebuilt", onOff[0], after[0]); assertSame(onOff[1], after[1])
        assertEquals("same order", listOf("On", "On"), after.map { it.text.toString() })
        onOff[0].performClick(); idle()
        assertFalse(store.alarm(1)!!.enabled)
        assertEquals("still first", "7:00", shown().filterIsInstance<TextView>().first { it.text.matches(Regex("\\d+:\\d\\d")) }.text.toString())
    }

    @Test fun manyAlarmsPageAndThePageButtonsTurnThem() {
        for (h in 0 until 12) Scheduler.save(act, Alarm(h + 1L, h, 0, Days.ALL))
        open(MainActivity.TAB_ALARMS)
        assertTrue(texts().any { it.startsWith("1 of ") })
        assertTrue(act.onKeyDown(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN))); idle()
        assertTrue(texts().toString(), texts().any { it.startsWith("2 of ") })
        assertFalse("volume keys are not taken", act.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
    }

    // ------------------------------------------------------------------ clock

    @Test fun worldRowsSayDayAndOffsetAndAreKeptAcrossMinutes() {
        store.setCities(listOf("Europe/London", "Asia/Tokyo", "America/Los_Angeles"))
        open(MainActivity.TAB_CLOCK)
        val t = texts()
        assertTrue(t.toString(), "Add city" in t)
        assertTrue(t.toString(), t.any { it.matches(Regex("(Today|Tomorrow) · \\+5 h")) })
        assertTrue(t.toString(), t.any { it.matches(Regex("(Today|Tomorrow) · \\+14 h")) })
        assertTrue(t.toString(), t.any { it.matches(Regex("(Today|Yesterday) · -3 h")) })
        val london = shown().filterIsInstance<TextView>().first { it.text.toString() == "London" }.parent.parent as View
        act.page().render(); idle()                             // the next minute
        val again = shown().filterIsInstance<TextView>().first { it.text.toString() == "London" }.parent.parent as View
        assertSame("updated in place, not rebuilt", london, again)
        london.performClick(); idle()
        assertTrue(texts().toString(), texts().containsAll(listOf("Remove", "Time zone", "Where")))
        tap("Remove")
        assertEquals(listOf("Asia/Tokyo", "America/Los_Angeles"), store.cities)
    }

    @Test fun theLocalTimeIsLargeAndCentred() {
        open(MainActivity.TAB_CLOCK)
        val time = shown().filterIsInstance<TextView>().maxBy { it.textSize }
        assertTrue("76 to 88 sp", time.textSize >= Design.dpf(act, 76f) * 0.99f && time.textSize <= Design.dpf(act, 88f) * 1.01f)
        val display = time.parent.parent as View
        assertTrue("190 to 220 dp: ${display.height}", display.height in dp(190f)..dp(220f))
        assertTrue(texts().any { it == "No world clocks" })
    }

    // ------------------------------------------------------------------ timer

    @Test fun presetsAreAThreeByTwoGridAndTheLastCustomTimeTakesThreeMinutesPlace() {
        open(MainActivity.TAB_TIMER)
        val grid = listOf("1 min", "3 min", "5 min", "10 min", "15 min", "30 min")
        assertTrue(texts().toString(), texts().containsAll(grid))
        val p = grid.map { g -> shown().filterIsInstance<TextView>().first { it.text.toString() == g } }
        assertEquals("two rows", 2, p.map { it.parent }.distinct().size)
        Timers.start(act, 7 * 60_000L); Timers.reset(act); idle()
        assertTrue(texts().toString(), texts().containsAll(listOf("1 min", "7 min", "5 min", "10 min", "15 min", "30 min")))
        assertFalse("3 min" in texts())
        assertFalse("no step buttons", shown().any { it.contentDescription == "add" || it.contentDescription == "minus" })
    }

    @Test fun runningShowsEndsAndCancelAsksFirst() {
        open(MainActivity.TAB_TIMER)
        tap("5 min"); tap("Start")
        assertTrue(store.timer.running)
        val t = texts()
        assertTrue(t.toString(), t.any { it.startsWith("Ends ") } && "Pause" in t && "Cancel" in t && "5:00" in t)
        tap("Cancel")
        assertTrue("asks: ${texts()}", "Cancel the timer?" in texts() && "Keep" in texts())
        assertTrue(store.timer.running)
        tap("Keep"); assertTrue(store.timer.running)
        tap("Pause")
        assertTrue(texts().containsAll(listOf("Paused", "Resume", "Reset")))
        tap("Reset"); assertTrue("Reset the timer?" in texts())
        tap("Reset")
        assertTrue(store.timer.idle)
    }

    @Test fun timeIsUpStaysUntilDone() {
        Timers.start(act, 60_000L)
        clock = clock.copy(wall = clock.wall + 60_000L, elapsed = clock.elapsed + 60_000L)
        Timers.finish(act)
        open(MainActivity.TAB_TIMER)
        assertTrue(texts().toString(), texts().containsAll(listOf("Time is up", "Done", "Restart")))
        tap("Done")
        assertTrue(store.timer.idle)
        assertNotNull(texts().firstOrNull { it == "Start" })
    }

    @Test fun expiredAfterARestartSaysSo() {
        store.setTimer(store.timer.copy(durationMs = 60_000L, finishedAt = clock.wall - 5_000L, expired = true))
        open(MainActivity.TAB_TIMER)
        assertTrue(texts().toString(), "Expired" in texts() && texts().any { it.contains("while the device was off") })
    }

    @Test fun startIsDisabledAtZero() {
        open(MainActivity.TAB_TIMER)
        val f = shown().filterIsInstance<android.widget.EditText>().first { it.contentDescription == "Minutes" }
        f.requestFocus(); idle()
        f.text.append("0"); idle(); f.text.append("0"); idle()
        val h = shown().filterIsInstance<android.widget.EditText>().first { it.contentDescription == "Hours" }
        assertEquals("00", h.text.toString())
        val start = shown().filterIsInstance<TextView>().first { it.text.toString() == "Start" }.parent as View
        assertFalse(start.isEnabled)
        start.performClick(); idle()
        assertFalse(store.timer.running)
    }

    @Test fun aSheetTakesTheFocusFromThePageUnderIt() {
        open(MainActivity.TAB_ALARMS)
        tap("Add alarm")
        val column = (act.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(0)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, column.importantForAccessibility)
        assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, (column as ViewGroup).descendantFocusability)
        act.closeSheet(); idle()
        assertEquals(ViewGroup.FOCUS_AFTER_DESCENDANTS, column.descendantFocusability)
    }
}
