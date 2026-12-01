// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.data.StatusItem
import com.bookedos.reader.data.StatusLayout
import com.bookedos.reader.data.StatusZone
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PanelClean
import com.bookedos.reader.ui.Quiet
import com.bookedos.reader.ui.ReaderActivity
import com.bookedos.reader.ui.SettingsActivity
import com.bookedos.reader.ui.StatusConfigurator
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Pictures of the reading opt-ins (app/build/shots), at the Go 7's size and density, light and dark: Settings' Reading
 * section with Keep the page on and Quiet while reading (before and after Do Not Disturb access), the Keep the page on
 * choices, the status line settings with the clock chosen and its Updates row, and the menu's "Return to home" bar under
 * E-Ink Settings' edge strip in both readers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OptInShotsTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun paper(dark: Boolean) = if (dark) Color.BLACK else Color.WHITE

    private var granted = false
    private val zen = object : Quiet.Zen { override fun granted() = granted; override fun set(on: Boolean) {}; override fun remove() {} }

    @Before fun setUp() { Quiet.reset(); Quiet.zenFor = { zen }; PanelClean.reset(); Prefs(ctx).statusLayout = StatusLayout.default(); Prefs(ctx).cleanEvery = 0 }
    @After fun tearDown() { Quiet.zenFor = null; Quiet.reset(); Reading.reset(); FakeLibby.reset(); Design.setDark(false); LibbyReadTestSupport.putBack(ctx) }

    /** Settings' body, its whole length (the Reading section is below the fold on the Go 7). */
    private fun settings(name: String, dark: Boolean) {
        Prefs(ctx).darkMode = dark
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val body = all(a.window.decorView).filterIsInstance<ScrollView>().first().getChildAt(0) as LinearLayout
        assertTrue(Shots.save(body, name, 1264, 0, paper(dark)).length() > 0)
        Prefs(ctx).darkMode = false
    }

    @Test fun settingsReadingSection() {
        granted = false
        settings("optin-settings-light", false)
        settings("optin-settings-dark", true)
        granted = true; Prefs(ctx).quietWhileReading = true; Prefs(ctx).keepPageOnMinutes = 30
        settings("optin-settings-on-light", false)
        settings("optin-settings-on-dark", true)
    }

    /** Settings with Auto Clean Screen on (the switch and the 1 to 10 slider under it) and off, dark and light. */
    @Test fun settingsAutoCleanScreen() {
        try {
            Prefs(ctx).cleanEvery = 8
            settings("autoclean-settings-light", false)
            settings("autoclean-settings-dark", true)
            Prefs(ctx).cleanEvery = 0
            settings("autoclean-settings-off-dark", true)
        } finally { Prefs(ctx).cleanEvery = 0; Prefs(ctx).darkMode = false }
    }

    @Test fun keepThePageOnChoices() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        var v: View = all(a.window.decorView).first { it is TextView && it.text.toString() == "Keep the page on" }
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick()
        val d = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(Shots.save(d.window!!.decorView, "optin-keep-on-dialog", 1100, 900).length() > 0)
    }

    @Test fun theClocksUpdatesInTheStatusLineSettings() {
        for (dark in listOf(false, true)) {
            Design.setDark(dark)
            val a = Robolectric.buildActivity(Activity::class.java).setup().get()
            val prefs = Prefs(a); prefs.statusLayout = StatusLayout.default().move(StatusItem.BATTERY, StatusZone.TOP_RIGHT); prefs.clockWithTurns = dark
            val c = StatusConfigurator(a, prefs, onClose = {}) {}
            assertTrue(Shots.save(c.sheet, "optin-status-clock-${if (dark) "dark" else "light"}", 1264, 1680, paper(dark)).length() > 0)
        }
        Prefs(ctx).clockWithTurns = false
    }

    @Test fun returnToHomeUnderTheEdgeStrip() {
        for (dark in listOf(false, true)) {
            Prefs(ctx).darkMode = dark
            val id = Reading.addBook(ctx, page = 3, pages = 28)
            val a = Reading.open(ctx, id, FakeBook(drawText = true))
            a.onKeyDown(KeyEvent.KEYCODE_MENU, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU)); Reading.settle(a)
            val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            assertTrue(Shots.save(root, "optin-reader-menu-${if (dark) "dark" else "light"}", root.width, root.height, paper(dark)).length() > 0)
            a.finish()
        }
        Prefs(ctx).darkMode = false
    }

    @Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi", shadows = [FakeLibbyWebView::class])
    @Test fun returnToHomeUnderTheEdgeStripInTheLibbyWindow() {
        val a = FakeLibby.open(ctx).get()
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU))
        val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        assertTrue(Shots.save(root, "optin-libby-menu-light", root.width, root.height).length() > 0)
    }
}
