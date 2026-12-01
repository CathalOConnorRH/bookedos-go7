// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock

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
 * Every page of Blocker at the Go 7's size (1264 x 1680, 340 dpi) in light, dark and font scale 1.3, into
 * build/screens. On each: no colour, every tap target at least 48 dp and on screen, no text cut off or under the action
 * row, and no em dash anywhere. The states: off (and off because another VPN took over), on, getting the list, limited
 * by Private DNS, paused; the recently blocked log, the lists (and a failed update), your rules and the Block sheet.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    private lateinit var ctx: Context
    private val now get() = System.currentTimeMillis()

    @Before fun setUp() { ctx = ApplicationProvider.getApplicationContext(); Blocker.resetForTest(ctx) }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun start(): ActivityController<MainActivity> = Robolectric.buildActivity(MainActivity::class.java).setup().also { idle() }
    private fun views(v: View): List<View> = if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else listOf(v)

    private fun shoot(a: MainActivity, name: String) {
        a.render(); idle()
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
        val actionTop = views(root).filterIsInstance<com.bookedos.ui.ActionRow>().firstOrNull { it.isShown }?.let { r -> Rect().also { r.getGlobalVisibleRect(it) }.top } ?: root.height
        for (v in views(root).filter { it.isShown }) {
            val r = Rect(); v.getGlobalVisibleRect(r)
            if (v.isClickable) {
                assertTrue("$name: '${v.contentDescription}' is ${v.height / d} dp high", v.height >= (48 * d).toInt() - 1)
                assertTrue("$name: '${v.contentDescription}' is off screen", screen.contains(r))
            }
            if (v is TextView && v.text.isNotEmpty()) {
                assertTrue("$name: em dash in '${v.text}'", !v.text.contains('—'))
                val l = v.layout ?: continue
                assertTrue("$name: text cut off: '${v.text.take(40)}'", l.getEllipsisCount(l.lineCount - 1) == 0)
                assertTrue("$name: text taller than its view: '${v.text.take(40)}'", l.height <= v.height - v.paddingTop - v.paddingBottom + 2)
                val xy = IntArray(2); v.getLocationInWindow(xy)
                val inActions = generateSequence(v.parent) { it.parent }.any { it is com.bookedos.ui.ActionRow }
                val inSheet = generateSequence(v.parent) { it.parent }.any { it is com.bookedos.ui.Sheet }
                if (!inActions && !inSheet) assertTrue("$name: '${v.text.take(40)}' runs under the action row", xy[1] + v.height <= actionTop + 2)
            }
        }
    }

    private fun all(prefix: String) {
        val c = start(); val a = c.get()
        shoot(a, "$prefix-01-off")
        Blocker.offWhy = "Another VPN took over. Only one VPN can run at a time."; shoot(a, "$prefix-02-off-other-vpn")
        Blocker.wanted = true; Blocker.running = true; shoot(a, "$prefix-03-getting-list")
        Blocker.downloadedForTest(283_747, now - 3_600_000)
        Blocker.recordBlocked("doubleclick.net"); Blocker.recordBlocked("ads.yahoo.com"); Blocker.recordBlocked("doubleclick.net")
        repeat(40) { Blocker.recordBlocked("tracker$it.example-analytics-network.com") }
        repeat(12) { Blocker.recordAllowed("cdn$it.news-site.com") }
        shoot(a, "$prefix-04-on")
        Blocker.privateDns = "dns.adguard-dns.com"; shoot(a, "$prefix-05-limited"); Blocker.privateDns = null
        Blocker.pausedUntil = now + 15 * 60_000; shoot(a, "$prefix-06-paused"); Blocker.pausedUntil = 0
        a.open(MainActivity.Page.HOME); shoot(a, "$prefix-07-blocked-log")
        views(a.window.decorView).first { it.contentDescription?.startsWith("Allowed,") == true && it.isShown }.performClick(); idle()
        shoot(a, "$prefix-07b-allowed-log")
        views(a.window.decorView).first { (it as? TextView)?.text?.matches(Regex("cdn\\d+\\.news-site\\.com")) == true && it.isShown }.let { (it.parent.parent as View).performClick() }; idle()
        shoot(a, "$prefix-07c-name-sheet")
        a.navigateBack(); idle()
        a.open(MainActivity.Page.SETTINGS); shoot(a, "$prefix-07d-settings")
        a.open(MainActivity.Page.LISTS); shoot(a, "$prefix-08-lists")
        Blocker.problemForTest("Could not download StevenBlack Unified hosts.", now - 60_000); shoot(a, "$prefix-09-lists-failed")
        Blocker.rules = Blocker.rules.block("ads.example.com").first.allow("cdn.shop-site.com").first
        a.open(MainActivity.Page.RULES); shoot(a, "$prefix-10-rules")
        views(a.window.decorView).first { (it as? TextView)?.text == "Block a name" && it.isShown }.let { (it.parent as View).performClick() }; idle()
        shoot(a, "$prefix-11-block-sheet")
        c.pause().stop().destroy()
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-340dpi") fun light() = all("light")
    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-night-340dpi") fun dark() = all("dark")
    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-night-340dpi", fontScale = 1.3f) fun largeFont() = all("large")

    /** Settings' pages go back to Settings, Settings to Home, and Home's arrow closes. */
    @Test @Config(sdk = [35], qualifiers = "w595dp-h790dp-port-340dpi") fun backPath() {
        val c = start(); val a = c.get()
        for (p in listOf(MainActivity.Page.LISTS, MainActivity.Page.RULES)) { a.open(p); a.navigateBack(); idle(); assertEquals(MainActivity.Page.SETTINGS, a.page) }
        a.navigateBack(); idle(); assertEquals(MainActivity.Page.HOME, a.page)
        a.navigateBack(); idle(); assertTrue(a.isFinishing)
    }
}
