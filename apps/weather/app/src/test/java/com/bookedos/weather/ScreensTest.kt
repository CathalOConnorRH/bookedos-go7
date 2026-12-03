// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.ui.Palette
import com.bookedos.weather.core.OpenMeteo
import com.bookedos.weather.core.Place
import com.bookedos.weather.core.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.TimeZone

/**
 * Every page of Weather at the Go 7's size (1264 x 1680, 340 dpi) and the Palma's (824 x 1648, 320 dpi), less the
 * system bars, in light, dark and font scale 1.3, into build/screens, on fixture data: a Springfield, Ohio forecast
 * with a Winter Storm Warning, first use, the search, its map and Find my town, offline, waiting for Wi-Fi, a labelled
 * estimate and a forecast too old for a number, and the five widgets. On each: no colour pixels, no grey text, every
 * tap target at least 48 dp and on screen, no text cut off or under the action row, and no em dash.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    private lateinit var ctx: Context
    private val now = 1795029300000L            // Wed Nov 18 2026, 2:15 PM in Springfield
    private val H = 3_600_000L
    private var calls = 0

    /** The default network as the page sees it; [set] is a callback from the system. */
    class FakeNet : NetWatch {
        var network: Long? = 1; var usable = true
        var cb: ((Long?, Boolean) -> Unit)? = null
        override fun state() = network to usable
        override fun start(ctx: Context, onChange: (Long?, Boolean) -> Unit) { cb = onChange }
        override fun stop() { cb = null }
        fun set(n: Long?, u: Boolean) { network = n; usable = u; cb?.invoke(n, u) }
    }
    private val netw = FakeNet()

    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    /** The providers, answered from the fixtures. */
    private val fixtures = Fetcher { url, _ ->
        calls++
        when {
            "geocoding-api" in url -> if ("name=45502" in url || "name=Spri" in url) res(if ("45502" in url) "geocode_45502.json" else "geocode_springfield.json") else res("geocode_empty.json")
            "air-quality-api" in url -> res("air_quality.json")
            "/points/" in url -> if ("39.92" in url || "39.74" in url) res("points_ok.json") else throw NetError(404, "outside")
            "/alerts/active" in url -> if ("39.92" in url) res("alerts_winter_storm.json") else res("alerts_empty.json")
            "api.open-meteo.com" in url -> res("forecast_springfield.json")
            "ipapi.co" in url -> res("ipapi_ok.json")
            else -> throw NetError(404, "no fixture")
        }
    }

    @Before fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        ctx = ApplicationProvider.getApplicationContext()
        Weather.resetForTest(ctx)
        Weather.clock = { now }
        Weather.online = { true }
        Weather.net = fixtures
        Weather.netWatch = netw
        MapTiles.fetch = { throw NetError(0, "no map in tests", offline = true) }
        calls = 0
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun start(): ActivityController<MainActivity> = Robolectric.buildActivity(MainActivity::class.java).setup().also { idle() }
    private fun views(v: View): List<View> = if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else listOf(v)

    /** Tap the shown view whose words (or description) are [s]: the nearest clickable view holding them. */
    private fun tap(a: MainActivity, s: String) {
        val v = views(a.window.decorView).firstOrNull { it.isShown && ((it as? TextView)?.text?.toString() == s || it.contentDescription?.toString() == s) }
            ?: throw AssertionError("no '$s' on screen")
        var c: View? = v
        while (c != null && !c.isClickable) c = c.parent as? View
        (c ?: throw AssertionError("'$s' is not tappable")).performClick(); idle()
    }

    private fun shoot(a: MainActivity, name: String, render: Boolean = false) {
        if (render) a.render()
        idle()
        val root = a.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        save(bmp, name)
        check(root, bmp, name)
    }

    private fun save(bmp: Bitmap, name: String) =
        File("build/screens").apply { mkdirs() }.let { File(it, "$name.png").outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) } }

    private fun colourFree(bmp: Bitmap, name: String) {
        var coloured = 0
        for (y in 0 until bmp.height step 2) for (x in 0 until bmp.width step 2) {
            val p = bmp.getPixel(x, y)
            if (maxOf(Color.red(p), Color.green(p), Color.blue(p)) - minOf(Color.red(p), Color.green(p), Color.blue(p)) > 12) coloured++
        }
        assertEquals("$name has colour pixels", 0, coloured)
    }

    private fun check(root: View, bmp: Bitmap, name: String) {
        colourFree(bmp, name)
        val d = root.resources.displayMetrics.density
        val screen = Rect(0, 0, root.width, root.height)
        val actionTop = views(root).filterIsInstance<com.bookedos.ui.ActionRow>().firstOrNull { it.isShown }?.let { r -> Rect().also { r.getGlobalVisibleRect(it) }.top } ?: root.height
        for (v in views(root).filter { it.isShown }) {
            val r = Rect(); v.getGlobalVisibleRect(r)
            if (v.isClickable) {
                assertTrue("$name: '${v.contentDescription ?: (v as? TextView)?.text}' is ${v.height / d} dp high", v.height >= (48 * d).toInt() - 1)
                assertTrue("$name: '${v.contentDescription ?: (v as? TextView)?.text}' is off screen", screen.contains(r))
            }
            if (v is TextView && v.text.isNotEmpty()) {
                assertFalse("$name: em dash in '${v.text}'", v.text.contains('\u2014'))
                val c = v.currentTextColor
                val disabled = generateSequence(v as View) { it.parent as? View }.any { !it.isEnabled }
                assertTrue("$name: '${v.text.take(30)}' is grey", c == Palette.INK || c == Palette.PAPER || (c == Palette.DISABLED && disabled))
                if (v is EditText) assertEquals("$name: hint is grey", Palette.INK, v.currentHintTextColor)
                val l = v.layout ?: continue
                assertTrue("$name: text cut off: '${v.text.take(40)}'", l.getEllipsisCount(l.lineCount - 1) == 0)
                assertTrue("$name: text taller than its view: '${v.text.take(40)}'", l.height <= v.height - v.paddingTop - v.paddingBottom + 2)
                val xy = IntArray(2); v.getLocationInWindow(xy)
                // the tab bar sits under the action row by design (the house rule: actions directly above the tabs)
                val inActions = generateSequence(v.parent) { it.parent }.any { it is com.bookedos.ui.ActionRow || it is com.bookedos.ui.TabBarView }
                val inSheet = generateSequence(v.parent) { it.parent }.any { it is com.bookedos.ui.Sheet }
                if (!inActions && !inSheet) assertTrue("$name: '${v.text.take(40)}' runs under the action row", xy[1] + v.height <= actionTop + 2)
                assertTrue("$name: '${v.text.take(40)}' runs off the bottom", xy[1] + v.height <= root.height + 2)
            }
        }
    }

    private fun all(prefix: String) {
        val c = start(); val a = c.get()
        // first use: no places
        assertEquals(MainActivity.Screen.ADD, a.screen)
        shoot(a, "$prefix-01-first-use")
        // a search by ZIP code, then by name
        views(a.window.decorView).filterIsInstance<EditText>().first().setText("Springfield"); tap(a, "Search")
        shoot(a, "$prefix-02-search-results")
        // the map on its own page: a tap off the towns drops a pin, and Use this spot appears; Back keeps the results
        tap(a, "View map"); assertEquals(MainActivity.Screen.MAP, a.screen); shoot(a, "$prefix-02b-map")
        views(a.window.decorView).filterIsInstance<InkMap>().first().let { map ->
            for (act in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val e = android.view.MotionEvent.obtain(0, 0, act, map.width * 0.82f, map.height * 0.2f, 0); map.dispatchTouchEvent(e); e.recycle()
            }
            idle(); shoot(a, "$prefix-02c-map-pin")
            assertTrue("Use this spot", views(a.window.decorView).filterIsInstance<android.widget.TextView>().any { it.isShown && it.text.toString() == "Use this spot" })
        }
        a.navigateBack(); idle()
        assertEquals(MainActivity.Screen.ADD, a.screen)
        assertTrue("results kept", views(a.window.decorView).any { it.isShown && (it as? TextView)?.text == "View map" })
        // Find my town: a tap finds it and sets it; the sheet says what and how
        tap(a, "Find my town"); shoot(a, "$prefix-04-find-town-guess")
        assertTrue(views(a.window.decorView).filterIsInstance<android.widget.TextView>().any { it.isShown && it.text.toString() == "Found from where your internet connection is." })
        tap(a, "Done")
        assertEquals(MainActivity.Tab.NOW, a.tab)
        assertTrue("forecast fetched", Weather.forecast(Place.HERE_ID) != null)
        shoot(a, "$prefix-05-now")
        // Now's second page at large type
        findPager(a)?.let { p -> if (p.pageCount > 1) { p.turn(1); shoot(a, "$prefix-05b-now-page-2"); p.turn(-1) } }
        views(a.window.decorView).first { it.contentDescription?.startsWith("Winter Storm Warning") == true }.performClick(); idle()
        shoot(a, "$prefix-06-alert")
        findSheetPager(a)?.let { p -> if (p.pageCount > 1) { p.turn(1); shoot(a, "$prefix-06b-alert-page-2") } }
        a.navigateBack(); idle()
        a.openTab(MainActivity.Tab.HOURS); shoot(a, "$prefix-07-hours-chart")
        tap(a, "Table"); shoot(a, "$prefix-08-hours-table")
        findPager(a)!!.turn(1); shoot(a, "$prefix-08b-hours-table-2")
        tap(a, "Chart")
        assertEquals(MainActivity.HoursView.CHART, a.hoursView)
        a.openTab(MainActivity.Tab.DAYS); shoot(a, "$prefix-09-days")
        tap(a, "Tomorrow"); shoot(a, "$prefix-10-day-sheet")
        findSheetPager(a)?.let { p -> if (p.pageCount > 1) { p.turn(1); shoot(a, "$prefix-10b-day-sheet-2") } }
        a.navigateBack(); idle()
        // more places
        val found = OpenMeteo.parseGeocode(res("geocode_springfield.json"))
        Weather.add(Place.of(found[0]))
        Weather.add(Place("p:39.74,-75.55", "Wilmington", "Delaware", "United States", "US", 39.74, -75.55, "America/New_York"))
        Weather.add(Place("p:51.51,-0.13", "London", "England", "United Kingdom", "GB", 51.51, -0.13, "Europe/London"))
        Weather.putForTest(Place.of(found[0]).id, Weather.snapshot(Place.HERE_ID)!!)
        a.openTab(MainActivity.Tab.PLACES); shoot(a, "$prefix-11-places")
        tap(a, "Edit Wilmington"); shoot(a, "$prefix-12-edit-sheet")
        tap(a, "Remove"); shoot(a, "$prefix-13-remove-sheet")
        a.navigateBack(); idle()
        a.openTab(MainActivity.Tab.NOW)
        tap(a, "Springfield. Switch place"); shoot(a, "$prefix-14-switch-sheet")
        assertTrue("Add a place in the switcher", views(a.window.decorView).filterIsInstance<android.widget.TextView>().any { it.isShown && it.text.toString() == "Add a place" })
        a.navigateBack(); idle()
        a.openTab(MainActivity.Tab.PLACES); tap(a, "Settings"); shoot(a, "$prefix-15-settings")
        a.unitsSheet(); idle(); shoot(a, "$prefix-16-units-sheet")
        tap(a, "Metric"); a.navigateBack(); idle()
        a.openTab(MainActivity.Tab.NOW); shoot(a, "$prefix-17-now-metric")
        a.openScreen(MainActivity.Screen.SETTINGS); a.unitsSheet(); idle(); tap(a, "US"); a.navigateBack(); idle()
        a.widgetUpdatesSheet(); idle(); shoot(a, "$prefix-18-widget-updates")
        a.navigateBack(); idle()
        a.openScreen(MainActivity.Screen.WIDGETS); shoot(a, "$prefix-19-add-widget")
        a.openScreen(MainActivity.Screen.PRIVACY); shoot(a, "$prefix-20-privacy")
        findPager(a)?.let { p -> if (p.pageCount > 1) { p.turn(1); shoot(a, "$prefix-20b-privacy-2") } }
        tap(a, "Delete all weather data"); shoot(a, "$prefix-21-delete")
        a.navigateBack(); idle()
        // offline: the last forecast, three hours old; the update tried finds no network and says so
        Weather.online = { false }
        val s = Weather.snapshot(Place.HERE_ID)!!
        Weather.putForTest(Place.HERE_ID, s.copy(forecastAt = now - 3 * H, alertsAt = now - 3 * H))
        a.showPlace(Place.HERE_ID); shoot(a, "$prefix-22-now-offline")
        assertTrue(views(a.window.decorView).any { (it as? TextView)?.text?.startsWith("No internet. Showing the forecast from") == true })
        // waking with Wi-Fi off: the saved forecast at once, and a static "Waiting for Wi-Fi"
        netw.network = null; netw.usable = false
        Weather.putForTest(Place.HERE_ID, s.copy(forecastAt = now - 26 * H, alertsAt = now - 26 * H))
        a.openTab(MainActivity.Tab.HOURS); a.openTab(MainActivity.Tab.NOW); shoot(a, "$prefix-22b-now-waiting")
        assertTrue(views(a.window.decorView).any { (it as? TextView)?.text == "Waiting for Wi-Fi" })
        assertTrue(views(a.window.decorView).any { (it as? TextView)?.text == "Forecast for 2 PM" })
        // a labelled estimate over a day old, with its hour and saved time
        Weather.putForTest(Place.HERE_ID, s.copy(forecastAt = now - 30 * H, alertsAt = now - 30 * H))
        shoot(a, "$prefix-23-now-estimate", render = true)
        assertTrue(views(a.window.decorView).any { (it as? TextView)?.text?.startsWith("Saved Tue") == true })
        a.openTab(MainActivity.Tab.DAYS); shoot(a, "$prefix-24-days-stale")
        // over 72 hours: no number, the saved age, the days still listed
        Weather.putForTest(Place.HERE_ID, s.copy(forecastAt = now - 80 * H, alertsAt = now - 80 * H))
        a.openTab(MainActivity.Tab.NOW); shoot(a, "$prefix-25-now-too-old")
        assertTrue(views(a.window.decorView).any { (it as? TextView)?.text == "Saved forecast is 3 days old" })
        netw.network = 1; netw.usable = true
        c.pause().stop().destroy()
        widgets(prefix)
    }

    private fun findPager(a: MainActivity): Pager? = views(a.window.decorView).filterIsInstance<Pager>().firstOrNull { it.isShown && generateSequence(it.parent) { p -> p.parent }.none { p -> p is com.bookedos.ui.Sheet } }
    private fun findSheetPager(a: MainActivity): Pager? = views(a.window.decorView).filterIsInstance<Pager>().firstOrNull { it.isShown && generateSequence(it.parent) { p -> p.parent }.any { p -> p is com.bookedos.ui.Sheet } }

    /** The five widgets drawn as the launcher would, at about their home screen sizes. */
    private fun widgets(prefix: String) {
        Weather.online = { true }
        Weather.updateNow(Weather.places.default!!)
        val d = ctx.resources.displayMetrics.density
        val sizes = mapOf(Widgets.Kind.SMALL to (130 to 130), Widgets.Kind.TEMPERATURE to (270 to 130), Widgets.Kind.NEXT_HOURS to (560 to 130),
            Widgets.Kind.TODAY to (560 to 270), Widgets.Kind.FULL to (560 to 410))
        for ((k, wh) in sizes) {
            val opts = android.os.Bundle().apply {
                putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, wh.first); putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, wh.second)
            }
            val rv = Widgets.views(ctx, k, 7, opts)
            val host = FrameLayout(ctx)
            val v = rv.apply(ctx, host)
            val w = (wh.first * d).toInt(); val h = (wh.second * d).toInt()
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
            val bmp = Bitmap.createBitmap(w + 40, h + 40, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp); cv.drawColor(Color.rgb(128, 128, 128)); cv.translate(20f, 20f); v.draw(cv)
            save(bmp, "$prefix-30-widget-${k.name.lowercase()}")
            if (prefix == "light" || prefix == "dark") {   // the picker's previews (res/drawable*-nodpi/wprev_*), copied by tools/weather/widget-previews.sh
                // an 8dp clear margin: the picker rounds each preview with its own, larger corner, which cut the ink edge
                val m = (8 * d).toInt()
                val pv = Bitmap.createBitmap(w + 2 * m, h + 2 * m, Bitmap.Config.ARGB_8888); Canvas(pv).let { it.translate(m.toFloat(), m.toFloat()); v.draw(it) }
                save(pv, "preview-$prefix-${k.name.lowercase()}")
            }
            colourFree(bmp, "widget ${k.name}")
            for (t in views(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }) {
                val l = t.layout ?: continue
                assertTrue("widget ${k.name}: text cut off: '${t.text}'", l.getEllipsisCount(l.lineCount - 1) == 0)
                assertTrue("widget ${k.name}: '${t.text}' is clipped", t.bottom <= (t.parent as View).height + 1)
            }
            assertTrue("widget ${k.name} prints its time", views(v).filterIsInstance<TextView>().any { "2:15 PM" in it.text })
        }
    }

    // the Go 7 (595 x 790 dp) and the Palma (412 x 824 dp), each less about 52 dp of status and navigation bars
    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun light() = all("light")
    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-night-340dpi") fun dark() = all("dark")
    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi", fontScale = 1.3f) fun largeFont() = all("large")
    @Test @Config(sdk = [35], qualifiers = "w412dp-h772dp-port-320dpi") fun palmaLight() = all("palma-light")
    @Test @Config(sdk = [35], qualifiers = "w412dp-h772dp-port-night-320dpi") fun palmaDark() = all("palma-dark")
    @Test @Config(sdk = [35], qualifiers = "w412dp-h772dp-port-320dpi", fontScale = 1.3f) fun palmaLarge() = all("palma-large")

    // ------------------------------------------------------------------ behaviour

    private fun withSpringfield(): MainActivity {
        val p = Place.of(OpenMeteo.parseGeocode(res("geocode_springfield.json"))[0])
        Weather.add(p)
        return start().get()
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun openFetchesOnlyWhenOverHalfAnHourOld() {
        val a = withSpringfield()
        val first = calls
        assertTrue("opening with no forecast fetches", first >= 3)
        val id = Weather.places.default!!.id
        val s = Weather.snapshot(id)!!
        Weather.putForTest(id, s.copy(forecastAt = now - 10 * 60_000))
        a.openTab(MainActivity.Tab.HOURS); a.openTab(MainActivity.Tab.NOW); idle()
        assertEquals("a 10 minute old forecast is not fetched again", first, calls)
        Weather.putForTest(id, s.copy(forecastAt = now - 31 * 60_000))
        a.openTab(MainActivity.Tab.DAYS); idle()
        assertTrue("a 31 minute old forecast is fetched", calls > first)
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun updateTwiceInAMinuteFetchesOnce() {
        val a = withSpringfield()
        val before = calls
        tap(a, "Update")
        val once = calls
        assertTrue(once > before)
        tap(a, "Update"); tap(a, "Update")
        assertEquals("taps inside 60 s do nothing new", once, calls)
        Weather.clock = { now + 61_000 }
        tap(a, "Update")
        assertTrue(calls > once)
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun offlineSendsNothingAndKeepsTheForecast() {
        val a = withSpringfield()
        val id = Weather.places.default!!.id
        val kept = Weather.snapshot(id)!!.forecast
        Weather.online = { false }
        val before = calls
        Weather.clock = { now + 2 * H }
        tap(a, "Update")
        assertEquals(before, calls)
        assertEquals(kept, Weather.snapshot(id)!!.forecast)
        assertTrue(views(a.window.decorView).any { (it as? TextView)?.text?.startsWith("No internet. Showing the forecast from") == true })
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun failedAlertCheckNeverSaysNoAlerts() {
        withSpringfield()
        val id = Weather.places.default!!.id
        Weather.net = Fetcher { url, accept -> if ("/alerts/" in url) throw NetError(500, "down") else fixtures.get(url, accept) }
        Weather.clock = { now + 2 * H }
        Weather.updateNow(Weather.places.default!!)
        val st = Weather.snapshot(id)!!.alertState(Weather.places.default!!, now + 2 * H)
        assertFalse(st is com.bookedos.weather.core.AlertState.None)
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun removedWidgetPlaceSaysChooseAPlace() {
        withSpringfield()
        val p = Weather.places.default!!
        Weather.bind(9, p.id)
        assertTrue(views(Widgets.views(ctx, Widgets.Kind.SMALL, 9, null).apply(ctx, FrameLayout(ctx))).filterIsInstance<TextView>().any { it.text == "31°" })
        Weather.remove(p.id)
        val v = Widgets.views(ctx, Widgets.Kind.SMALL, 9, null).apply(ctx, FrameLayout(ctx))
        assertTrue(views(v).filterIsInstance<TextView>().any { it.text == "Choose a place" })
        // a widget following the default with nothing left says Tap to set up
        val w = Widgets.views(ctx, Widgets.Kind.TODAY, 10, null).apply(ctx, FrameLayout(ctx))
        assertTrue(views(w).filterIsInstance<TextView>().any { it.text == "Tap to set up" })
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun zipSearchFindsSpringfield() {
        val a = start().get()
        views(a.window.decorView).filterIsInstance<EditText>().first().setText("45502"); tap(a, "Search")
        assertTrue(views(a.window.decorView).any { it.isShown && (it as? TextView)?.text == "Springfield" })
        tap(a, "Springfield"); idle()
        assertEquals("Springfield", Weather.places.default!!.name)
        assertEquals(MainActivity.Tab.NOW, a.tab)
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun backPath() {
        val a = withSpringfield()
        a.openTab(MainActivity.Tab.PLACES); a.openScreen(MainActivity.Screen.SETTINGS)
        a.openScreen(MainActivity.Screen.PRIVACY); a.navigateBack(); idle(); assertEquals(MainActivity.Screen.SETTINGS, a.screen)
        a.navigateBack(); idle(); assertEquals(MainActivity.Screen.MAIN, a.screen); assertEquals(MainActivity.Tab.PLACES, a.tab)
        a.openScreen(MainActivity.Screen.ADD); a.navigateBack(); idle(); assertEquals(MainActivity.Screen.MAIN, a.screen)
        a.navigateBack(); idle(); assertTrue(a.isFinishing)
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun deleteAllForgetsEverything() {
        withSpringfield()
        val dir = File(ctx.noBackupFilesDir, "weather")
        assertTrue(File(dir, "places.json").exists())
        Weather.deleteAll()
        assertTrue(Weather.places.isEmpty)
        assertFalse(File(dir, "places.json").exists())
        assertTrue(File(dir, "cache").listFiles().isNullOrEmpty())
        assertEquals(null, Snapshot.decode(null))
    }

    // ------------------------------------------------------------------ wake, shared updates, anchors (delivery 1)

    private fun texts(a: MainActivity) = views(a.window.decorView).filter { it.isShown }.mapNotNull { (it as? TextView)?.text?.toString() }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun wakeWithWifiOffUpdatesOnceWhenItReturns() {
        val p = Place.of(OpenMeteo.parseGeocode(res("geocode_springfield.json"))[0])
        Weather.add(p)
        Weather.updateNow(p)
        val s = Weather.snapshot(p.id)!!
        Weather.putForTest(p.id, s.copy(forecastAt = now - 26 * H, alertsAt = now - 26 * H))
        // the tablet wakes: Weather resumes before Wi-Fi is back
        netw.network = null; netw.usable = false
        val before = calls
        val c = start(); val a = c.get()
        assertEquals("nothing is asked with no network", before, calls)
        assertTrue(texts(a).contains("Waiting for Wi-Fi"))
        assertTrue(texts(a).contains("Forecast for 2 PM"))
        assertFalse(texts(a).any { it.startsWith("No internet") || it.startsWith("Update failed") })
        // Wi-Fi connects, then is validated: one update, no failure frame
        netw.set(5, false); idle()
        assertEquals(before, calls)
        netw.set(5, true); idle()
        val once = calls
        assertTrue("one pass", once > before)
        assertFalse(texts(a).any { it.startsWith("No internet") || it.contains("Waiting") })
        // the same network reported again, or a new one with fresh data: nothing more
        netw.set(5, true); netw.set(6, true); idle()
        assertEquals(once, calls)
        c.pause().stop().destroy()
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun noRetryAfterPauseOrPlaceChange() {
        val p = Place.of(OpenMeteo.parseGeocode(res("geocode_springfield.json"))[0])
        Weather.add(p); Weather.updateNow(p)
        val london = Place("p:51.51,-0.13", "London", "England", "United Kingdom", "GB", 51.51, -0.13, "Europe/London")
        Weather.add(london); Weather.updateNow(london)
        Weather.putForTest(p.id, Weather.snapshot(p.id)!!.copy(forecastAt = now - 2 * H))
        netw.network = null; netw.usable = false
        val c = start(); val a = c.get()
        // paused while waiting: the network coming back starts nothing
        c.pause(); val before = calls
        netw.network = 9; netw.usable = true; netw.cb?.invoke(9, true); idle()
        assertEquals(before, calls)
        c.resume(); idle()
        assertTrue("due on resume with a network", calls > before)
        // another place while waiting: the first place's pending update is dropped
        Weather.putForTest(p.id, Weather.snapshot(p.id)!!.copy(forecastAt = now - 2 * H))
        netw.network = null; netw.usable = false
        a.openTab(MainActivity.Tab.HOURS); idle()
        a.showPlace(london.id); idle()
        val after = calls
        netw.set(11, true); idle()
        assertEquals("London is fresh and Springfield is no longer shown", after, calls)
        c.pause().stop().destroy()
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun aWidgetPassJoinsTheAppsUpdate() {
        val p = Place.of(OpenMeteo.parseGeocode(res("geocode_springfield.json"))[0])
        Weather.add(p)
        val queued = ArrayList<Runnable>()
        Weather.runner = { queued += it }
        Weather.update(p); Weather.update(p); Weather.update(p)
        assertEquals("taps while one is in flight join it", 1, queued.size)
        val job = Thread { Weather.updateNow(p) }.apply { start() }
        Thread.sleep(200)
        val before = calls
        queued.single().run()
        job.join(5000)
        assertFalse(job.isAlive)
        val perPass = calls - before
        assertTrue("the widget pass waited for the app's pass instead of asking again", perPass in 3..4)
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun aRemovedPlaceIsNotWrittenBack() {
        val p = Place.of(OpenMeteo.parseGeocode(res("geocode_springfield.json"))[0])
        Weather.add(p)
        val queued = ArrayList<Runnable>()
        Weather.runner = { queued += it }
        Weather.update(p)
        Weather.remove(p.id)
        queued.single().run(); idle()
        assertEquals(null, Weather.snapshot(p.id))
        assertFalse(File(File(ctx.noBackupFilesDir, "weather/cache"), p.id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json").exists())
        // added again, it starts clean and updates normally
        Weather.runner = { it.run() }
        Weather.add(p); Weather.updateNow(p)
        assertTrue(Weather.forecast(p.id) != null)
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun anUpdateKeepsTheHourTheReaderIsOn() {
        val a = withSpringfield()
        a.openTab(MainActivity.Tab.HOURS); tap(a, "Table")
        val pg = findPager(a)!!
        pg.turn(2); idle()
        val key = findPager(a)!!.firstKey()
        val page = findPager(a)!!.page
        assertTrue(page >= 1)
        Weather.clock = { now + 61_000 }
        tap(a, "Update"); idle()
        assertEquals("same page after the update", page, findPager(a)!!.page)
        assertEquals("same first hour after the update", key, findPager(a)!!.firstKey())
        // units change: the same hour still
        a.openScreen(MainActivity.Screen.SETTINGS); a.unitsSheet(); idle(); tap(a, "Metric"); a.navigateBack(); idle()
        a.openTab(MainActivity.Tab.HOURS); idle()
        // a new visit to Hours starts at the present hour
        assertEquals(0, findPager(a)!!.page)
    }

    @Test @Config(sdk = [35], qualifiers = "w595dp-h738dp-port-340dpi") fun widgetStates() {
        val p = Place.of(OpenMeteo.parseGeocode(res("geocode_springfield.json"))[0])
        Weather.add(p)
        // a configured place with nothing saved
        Weather.bind(3, p.id)
        assertTrue(views(Widgets.views(ctx, Widgets.Kind.TODAY, 3, null).apply(ctx, FrameLayout(ctx))).filterIsInstance<TextView>().any { it.text == "Open to update" })
        Weather.updateNow(p)
        val s = Weather.snapshot(p.id)!!
        // an estimate: says it is one and when it was saved
        Weather.putForTest(p.id, s.copy(forecastAt = now - 30 * H))
        val est = views(Widgets.views(ctx, Widgets.Kind.TEMPERATURE, 3, null).apply(ctx, FrameLayout(ctx))).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(est.toString(), est.contains("Forecast for 2 PM") && est.any { it.contains("Saved Tue") })
        // too old for a number
        Weather.putForTest(p.id, s.copy(forecastAt = now - 80 * H))
        val old = views(Widgets.views(ctx, Widgets.Kind.TEMPERATURE, 3, null).apply(ctx, FrameLayout(ctx))).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(old.toString(), old.contains("--") && old.contains("Saved forecast is 3 days old"))
    }
}
