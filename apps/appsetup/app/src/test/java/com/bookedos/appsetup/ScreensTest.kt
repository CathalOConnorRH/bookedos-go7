// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.appsetup.Work.Phase
import com.bookedos.appsetup.Work.Row
import com.bookedos.appsetup.Work.Step
import com.bookedos.appsetup.core.Catalog
import com.bookedos.appsetup.core.Group
import com.bookedos.appsetup.core.Journal
import com.bookedos.appsetup.core.OnDevice
import com.bookedos.appsetup.core.Release
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Every page of App stores & microG at the Go 7's size (1264 x 1680, 340 dpi) in light, dark and font scale 1.3, into
 * build/screens. On each: no colour, every tap target at least 48 dp and on screen, no text cut off or below the
 * action row. And the back path: every page's arrow returns to the first page, which closes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    private lateinit var ctx: Context

    private val gms = Release(Catalog.GMS, 252432036, "0.3.18.252432", "u", "x", 108_520_063)
    private val vending = Release(Catalog.VENDING, 84022636, "0.3.18.40226", "u", "x", 4_212_484)
    private val aurora = Release(Catalog.AURORA, 76, "4.8.4", "u", null, 9_360_088)
    private val fdroid = Release(Catalog.FDROID, 2000053, "2.0.3", "u", null, 12_774_751)
    private val play = listOf(gms, vending, aurora)
    private val all = play + fdroid

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Work.resetForTest(); Work.initForTest(ctx)
        Work.deviceForTest = emptyMap()
        File(ctx.filesDir, "journal.json").delete()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun start(): ActivityController<MainActivity> = Robolectric.buildActivity(MainActivity::class.java).setup().also { idle() }
    private fun views(v: View): List<View> = if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else listOf(v)
    private fun tap(a: MainActivity, desc: String) { views(a.window.decorView).first { it.contentDescription == desc && it.isShown }.performClick(); idle() }

    private fun shoot(a: MainActivity, name: String) {
        idle()
        val root = a.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File("build/screens").apply { mkdirs() }.let { File(it, "$name.png").outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) } }
        var coloured = 0
        for (y in 0 until bmp.height step 2) for (x in 0 until bmp.width step 2) {
            val p = bmp.getPixel(x, y)
            if (maxOf(Color.red(p), Color.green(p), Color.blue(p)) - minOf(Color.red(p), Color.green(p), Color.blue(p)) > 12) coloured++
        }
        assertEquals("$name has colour pixels", 0, coloured)
        val d = a.resources.displayMetrics.density
        val screen = Rect(0, 0, root.width, root.height)
        // the body ends where the action row starts: nothing may be drawn past it
        val actionTop = views(root).filterIsInstance<com.bookedos.ui.ActionRow>().firstOrNull { it.isShown }?.let { r -> Rect().also { r.getGlobalVisibleRect(it) }.top } ?: root.height
        for (v in views(root).filter { it.isShown }) {
            val r = Rect(); v.getGlobalVisibleRect(r)
            if (v.isClickable) {
                assertTrue("$name: '${v.contentDescription}' is ${v.height / d} dp high", v.height >= (48 * d).toInt() - 1)
                assertTrue("$name: '${v.contentDescription}' is off screen", screen.contains(r))
            }
            if (v is TextView && v.text.isNotEmpty() && v.layout != null) {
                val l = v.layout
                assertTrue("$name: text cut off: '${v.text.take(40)}'", l.getEllipsisCount(l.lineCount - 1) == 0)
                assertTrue("$name: text taller than its view: '${v.text.take(40)}'", l.height <= v.height - v.paddingTop - v.paddingBottom + 2)
                val xy = IntArray(2); v.getLocationInWindow(xy)
                if (v.parent !is com.bookedos.ui.ActionRow && (v.parent as? View)?.parent !is com.bookedos.ui.ActionRow)
                    assertTrue("$name: '${v.text.take(40)}' runs under the action row", xy[1] + v.height <= actionTop + 2)
            }
        }
    }

    private fun journal(j: Journal) = Journal.write(File(ctx.filesDir, "journal.json"), j)
    private fun on(vararg rs: Release) = rs.associate { it.pkg.id to OnDevice(it.versionCode, it.versionName, true) }

    private fun all(prefix: String) {
        var c = start(); val a0 = c.get()
        shoot(a0, "$prefix-01-home-empty")
        Work.setForTest(Phase.CHECKING, groups = listOf(Group.MICROG, Group.AURORA)); a0.open(MainActivity.Page.CONFIRM); shoot(a0, "$prefix-02-checking")
        Work.setForTest(Phase.READY, play, listOf(Group.MICROG, Group.AURORA), play.associate { it.pkg.id to Row(Step.WAITING) }); shoot(a0, "$prefix-03-confirm-play")
        Work.setForTest(Phase.READY, all, Group.entries, all.associate { it.pkg.id to Row(Step.WAITING) }); shoot(a0, "$prefix-04-confirm-both")
        Work.setForTest(Phase.FAILED, groups = listOf(Group.FDROID), message = "This Wi-Fi needs you to sign in. Open Wi-Fi in Settings, sign in, then try again."); shoot(a0, "$prefix-05-check-failed")
        Work.setForTest(Phase.RUNNING, all, Group.entries, mapOf(gms.pkg.id to Row(Step.INSTALLED),
            vending.pkg.id to Row(Step.INSTALLING), aurora.pkg.id to Row(Step.DOWNLOADING, 3_744_035, 9_360_088), fdroid.pkg.id to Row(Step.WAITING)))
        a0.open(MainActivity.Page.PROGRESS); shoot(a0, "$prefix-06-installing")
        Work.setForTest(Phase.FAILED, all, Group.entries, mapOf(gms.pkg.id to Row(Step.INSTALLED),
            vending.pkg.id to Row(Step.INSTALLED), aurora.pkg.id to Row(Step.STOPPED, reason = "Stopped"), fdroid.pkg.id to Row(Step.WAITING)),
            message = "The download stopped (HTTP 503). Try again: it continues where it stopped."); shoot(a0, "$prefix-07-stopped")
        Work.setForTest(Phase.DONE, all, Group.entries, all.associate { it.pkg.id to Row(Step.INSTALLED) }); shoot(a0, "$prefix-08-installed")
        tap(a0, "Next"); shoot(a0, "$prefix-09-finish")
        c.pause().stop().destroy()

        Work.resetForTest(); Work.initForTest(ctx)
        Work.deviceForTest = on(*all.toTypedArray()); journal(all.fold(Journal().begin(all.map { it.pkg.id })) { j, r -> j.introducing(r.pkg.id).installed(r, 1) }.finished())
        c = start(); shoot(c.get(), "$prefix-10-home-all-set")
        tap(c.get(), "Remove"); shoot(c.get(), "$prefix-11-remove")
        views(c.get().window.decorView).first { it.contentDescription == "Remove" && it.isShown }.performClick(); idle()
        shoot(c.get(), "$prefix-12-remove-confirm")
        Work.setForTest(Phase.READY, emptyList(), Group.entries, updates = true); c.get().open(MainActivity.Page.CONFIRM); shoot(c.get(), "$prefix-13-up-to-date")
        c.pause().stop().destroy()

        Work.resetForTest(); Work.initForTest(ctx)
        Work.deviceForTest = on(gms, vending); journal(Journal().begin(listOf(gms.pkg.id, vending.pkg.id, aurora.pkg.id)).introducing(gms.pkg.id).installed(gms, 1).introducing(vending.pkg.id).installed(vending, 1))
        c = start(); shoot(c.get(), "$prefix-14-home-unfinished")
        c.pause().stop().destroy()

        Work.resetForTest(); Work.initForTest(ctx)
        Work.deviceForTest = on(fdroid) + (gms.pkg.id to OnDevice(1, "26.1", false)); journal(Journal())
        c = start(); shoot(c.get(), "$prefix-15-home-other-copy")
        c.pause().stop().destroy()
    }

    /** First-time setup's step: choose, Skip with the way back later, or Install and go on while it runs; back returns to setup. */
    private fun setup(prefix: String) {
        var c = Robolectric.buildActivity(SetupStepActivity::class.java).setup().also { idle() }
        val a = c.get()
        shoot(a, "$prefix-20-setup-choose")
        tap(a, "Skip"); shoot(a, "$prefix-21-setup-skipped")
        tap(a, "Next")
        assertTrue("Next ends the step", a.isFinishing); assertEquals(android.app.Activity.RESULT_OK, shadowOf(a).resultCode)
        c.pause().stop().destroy()

        c = Robolectric.buildActivity(SetupStepActivity::class.java).setup().also { idle() }
        val b = c.get()
        Work.setForTest(Phase.FAILED, groups = listOf(Group.FDROID), message = "No internet connection. Connect to Wi-Fi, then try again.")
        b.open(MainActivity.Page.CONFIRM); shoot(b, "$prefix-22-setup-no-wifi")
        Work.setForTest(Phase.RUNNING, all, Group.entries, all.associate { it.pkg.id to Row(Step.WAITING) })
        b.open(MainActivity.Page.QUEUED); shoot(b, "$prefix-23-setup-installing")
        b.navigateBack()
        assertTrue("back leaves the step", b.isFinishing); assertEquals(android.app.Activity.RESULT_CANCELED, shadowOf(b).resultCode)
        c.pause().stop().destroy()

        // everything already there: the step passes straight on
        Work.resetForTest(); Work.initForTest(ctx); Work.deviceForTest = on(*all.toTypedArray())
        c = Robolectric.buildActivity(SetupStepActivity::class.java).setup().also { idle() }
        assertTrue("nothing to offer", c.get().isFinishing); assertEquals(android.app.Activity.RESULT_OK, shadowOf(c.get()).resultCode)
        c.pause().stop().destroy()
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-340dpi") fun setupLight() = setup("light")
    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-night-340dpi", fontScale = 1.3f) fun setupLarge() = setup("large")

    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-340dpi") fun light() = all("light")
    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-night-340dpi") fun dark() = all("dark")
    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-night-340dpi", fontScale = 1.3f) fun largeFont() = all("large")

    /** Every page's arrow goes to the first page; there the arrow closes. Going back never stops a run. */
    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-night-340dpi") fun backPath() {
        val c = start(); val a = c.get()
        for (p in listOf(MainActivity.Page.CONFIRM, MainActivity.Page.FINISH, MainActivity.Page.REMOVE)) {
            a.open(p); tap(a, "Back to App stores & microG"); assertEquals(MainActivity.Page.HOME, a.page)
        }
        Work.setForTest(Phase.RUNNING, play, listOf(Group.MICROG), play.associate { it.pkg.id to Row(Step.WAITING) })
        a.open(MainActivity.Page.PROGRESS); a.navigateBack(); idle()
        assertEquals(MainActivity.Page.HOME, a.page)
        assertEquals("leaving the page does not stop the run", Phase.RUNNING, Work.phase)
        assertTrue(!a.isFinishing)
        tap(a, "Back"); assertTrue(a.isFinishing)
    }
}
