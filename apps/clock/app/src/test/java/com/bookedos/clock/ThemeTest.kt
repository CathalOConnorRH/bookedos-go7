// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import com.bookedos.clock.model.Store
import com.bookedos.clock.ui.Design
import com.bookedos.clock.ui.MainActivity
import com.bookedos.clock.ui.RingActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File

/** The app follows Dark theme (plan section 2): ink and paper swap, the chrome with them, the bar icons light on black. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThemeTest {

    @get:Rule val tmp = TemporaryFolder()

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        Store.forTest(File(tmp.root, "clock.json"))
    }

    @After fun tearDown() { Store.reset(); Design.setDark(false) }

    private fun colorOf(v: View) = (v.background as ColorDrawable).color
    private fun lightBars(a: android.app.Activity) = a.window.insetsController!!.systemBarsAppearance and
        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS != 0

    @Test @Config(qualifiers = "notnight") fun dayIsInkOnPaper() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertFalse(Design.dark)
        assertEquals(0xFFFFFFFF.toInt(), Design.PAPER)
        assertEquals(0xFF0A0A09.toInt(), Design.INK)
        assertEquals(Design.PAPER, colorOf((a.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)))
        assertTrue("dark icons on the white page", lightBars(a))
    }

    @Test @Config(qualifiers = "night") fun nightIsWhiteOnBlack() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(Design.dark)
        assertEquals(0xFF000000.toInt(), Design.PAPER)
        assertEquals(0xFFFFFFFF.toInt(), Design.INK)
        assertTrue("the chrome and the hairlines have their own dark values",
            Design.CHROME != 0xFFFAFAF8.toInt() && Design.HAIRLINE != 0xFFE4E2DD.toInt())
        assertEquals(Design.PAPER, colorOf((a.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)))
        assertFalse("light icons on the black page", lightBars(a))
        assertEquals(0xFF000000.toInt(), (a.window.decorView.background as? ColorDrawable)?.color ?: 0xFF000000.toInt())
    }

    @Test @Config(qualifiers = "night") fun theRingScreenFollowsToo() {
        val r = Robolectric.buildActivity(RingActivity::class.java).setup().get()
        assertTrue(Design.dark)
        assertFalse(lightBars(r))
    }
}
