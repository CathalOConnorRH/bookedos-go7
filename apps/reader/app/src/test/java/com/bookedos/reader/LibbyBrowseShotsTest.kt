// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.plugin.libby.SearchFilters
import com.bookedos.reader.ui.Design
import com.bookedos.reader.plugin.libby.LibbyActivity
import com.bookedos.reader.ui.PanelClean
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.util.Base64

/**
 * Pictures of browsing and of searching all libraries on the Libby tab, light and dark (app/build/shots/libby-browse-*
 * and libby-all-*): the tab with Browse, the Subjects list, a subject's list with its heading and Clear; with the owner's
 * two cards (both long library names), the chips, results from both (with covers, at the size a row decodes them), a
 * library that could not be searched and one whose answer could not be read, a title's details listing each library
 * (and with one library not answering), and the Borrow and Hold questions naming the library they use.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibbyBrowseShotsTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val http = LibbyTest.FakeHttp()
    private lateinit var store: LibbyStore
    private val now = System.currentTimeMillis()
    private val poudre = "Riverside Public Library District"
    private val frontRange = "Lakeside Downloadable Library"

    private val card1 = """{"cardId":"111","advantageKey":"poudre","library":{"name":"$poudre"},"lendingPeriods":{"book":{"preference":[14,"days"]}}}"""
    private val card2 = """{"cardId":"222","advantageKey":"frontrange","library":{"name":"$frontRange"},"lendingPeriods":{"book":{"preference":[21,"days"]}}}"""
    private fun shelf(vararg cards: String) = """{"result":"synchronized","cards":[${cards.joinToString(",")}],
      "loans":[{"id":"9001","cardId":"111","title":"Circe","firstCreatorName":"Madeline Miller","expireDate":"${java.time.Instant.ofEpochMilli(now + 12 * 86_400_000L)}","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}]}],
      "holds":[{"id":"9002","cardId":"111","title":"Iron Flame","firstCreatorName":"Rebecca Yarros","type":{"id":"ebook"},"isAvailable":false,"holdListPosition":3,"estimatedWaitDays":27}]}"""

    private fun item(id: String, title: String, author: String, fields: String) =
        """{"id":"$id","title":"$title","firstCreatorName":"$author","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}],$fields}"""
    private fun page(total: Int, vararg items: String, next: Boolean = false) =
        """{"totalItems":$total,"items":[${items.joinToString(",")}],"links":{${if (next) """"next":{"page":2}""" else ""}}}"""

    @Before fun setUp() {
        store = LibbyStore(ctx)
        link()
        LibbyPlugin.http = { http }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
    }

    private fun link() {
        store.unlink(); store.enabled = true; store.slowUntil = 0L; store.filters = SearchFilters()
        val b64 = Base64.getUrlEncoder().withoutPadding()
        store.identity = "x." + b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", "abcd-1")).put("exp", now / 1000 + 7 * 86_400).toString().toByteArray()) + ".s"
    }

    @After fun tearDown() {
        PanelClean.sink = null; store.unlink(); store.enabled = false; store.slowUntil = 0L; Prefs(ctx).darkMode = false
        Design.setDark(false)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 8_000
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for $what"); Thread.sleep(15); idle() }
    }
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    /** Design.pickDialog's rows in [d], top to bottom: the Subjects list. */
    private fun picks(d: android.app.Dialog): List<TextView> =
        all(all(d.window!!.decorView).filterIsInstance<com.bookedos.reader.ui.InkScroll>().single()).filterIsInstance<TextView>()
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun tap(a: LibbyActivity, label: String) { all(a.window.decorView).filterIsInstance<TextView>().first { it.text == label }.performClick(); idle() }
    private fun browse(a: LibbyActivity, label: String) { all(a.window.decorView).first { it.contentDescription == "Browse: $label" }.performClick(); idle() }
    private fun row(a: LibbyActivity, title: String) = all(a.window.decorView).filterIsInstance<TextView>().first { it.text == title }.parent.parent as View
    private fun nextDialog(before: android.app.Dialog?): android.app.AlertDialog {
        waitFor("the dialog") { ShadowDialog.getLatestDialog().let { it != null && it !== before && it.isShowing } }
        return ShadowDialog.getLatestDialog() as android.app.AlertDialog
    }
    private fun android.app.AlertDialog.no() = getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    private fun screen(a: LibbyActivity, name: String, dark: Boolean) =
        assertTrue(Shots.save(a.window.decorView, name, w = 1190, h = 1580, paper = if (dark) Color.BLACK else Color.WHITE).length() > 0)

    private fun dialog(d: android.app.Dialog, name: String, dark: Boolean, narrow: Boolean = false) {
        val paper = if (dark) Color.BLACK else Color.WHITE
        assertTrue(Shots.save(d.window!!.decorView, name, w = 1100, h = 0, paper = paper).length() > 0)
        if (narrow) assertTrue(Shots.save(d.window!!.decorView, "$name-narrow", w = 780, h = 0, paper = paper).length() > 0)
    }

    private fun open(json: String, dark: Boolean): LibbyActivity {
        link()
        Prefs(ctx).darkMode = dark
        http.on("GET", "/chip/sync", 200, json)
        val a = Robolectric.buildActivity(LibbyActivity::class.java).setup().get()
        waitFor("the shelf") { "Iron Flame" in texts(a.window.decorView) }
        settle()
        return a
    }

    /** One card: the tab with Browse, the Subjects list, and a subject's list. */
    private fun browsing(dark: Boolean) {
        val s = if (dark) "dark" else "light"
        val a = open(shelf(card1), dark)
        screen(a, "libby-browse-tab-$s", dark)
        http.on("GET", "/libraries/poudre/media", 200, """{"totalItems":28689,"items":[],"facets":{"subjects":{"items":[
            {"id":"26","name":"Fiction","totalItems":14034},{"id":"43","name":"Juvenile Fiction","totalItems":6123},{"id":"49","name":"Literature","totalItems":5875},
            {"id":"111","name":"Nonfiction","totalItems":5154},{"id":"77","name":"Romance","totalItems":4961},{"id":"57","name":"Mystery","totalItems":3120},
            {"id":"100","name":"Thriller","totalItems":2980},{"id":"24","name":"Fantasy","totalItems":2410},{"id":"80","name":"Science Fiction","totalItems":1650},
            {"id":"115","name":"Historical Fiction","totalItems":1402},{"id":"7","name":"Biography & Autobiography","totalItems":1180}]}}}""")
        var before = ShadowDialog.getLatestDialog()
        browse(a, "Subjects")
        val subjects = nextDialog(before)
        // a list measured with no height shows its first row alone: drawn at the height the window gives it
        assertTrue(Shots.save(subjects.window!!.decorView, "libby-browse-subjects-$s", w = 1100, h = 1300, paper = if (dark) Color.BLACK else Color.WHITE).length() > 0)
        http.on("GET", "/libraries/poudre/media", 200, page(4961,
            item("5442791", "The Things We Leave Unfinished", "Rebecca Yarros", """"isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":12,"estimatedWaitDays":91"""),
            item("4176453", "The Last Letter", "Rebecca Yarros", """"isAvailable":true,"ownedCopies":4,"availableCopies":2"""),
            item("7730021", "Beach Read", "Emily Henry", """"isAvailable":false,"isHoldable":true,"ownedCopies":6,"holdsCount":20,"estimatedWaitDays":35"""), next = true))
        picks(subjects)[4].performClick(); idle()
        waitFor("the list") { "Beach Read" in texts(a.window.decorView) }
        settle()
        screen(a, "libby-browse-list-$s", dark)
        a.finish(); idle()
    }

    private val fourthWing = "9254594"

    /**
     * A cover as Libby sends one (300 x 400, its cover300Wide), with a frame, a diagonal and its title, so the picture
     * shows whether the row's cover is sharp and fills its slot (a 3:4 cover in the 2:3 slot is trimmed at the sides).
     */
    private fun coverPng(title: String, shade: Int): ByteArray {
        val b = android.graphics.Bitmap.createBitmap(300, 400, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b); c.drawColor(shade)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = android.graphics.Paint.Style.STROKE; strokeWidth = 8f }
        c.drawRect(12f, 12f, 288f, 388f, p); c.drawLine(12f, 388f, 288f, 12f, p)
        p.style = android.graphics.Paint.Style.FILL; p.textSize = 44f; p.isFakeBoldText = true
        title.split(' ').forEachIndexed { i, w -> c.drawText(w, 34f, 110f + i * 56f, p) }
        return java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
    private val covered = listOf(fourthWing to "Fourth Wing", "11051667" to "Onyx Storm", "5442791" to "The Things We Leave")

    /** The owner's two cards: the chips, results from both, a failure at one, a title's details, and the questions. */
    private fun allLibraries(dark: Boolean) {
        val s = if (dark) "dark" else "light"
        val covers = com.bookedos.reader.plugin.libby.Covers(ctx)
        covered.forEachIndexed { i, (id, t) -> covers.file(id).writeBytes(coverPng(t, listOf(0xFF3B4A6B.toInt(), 0xFF6B3B3B.toInt(), 0xFF2F5A45.toInt())[i])) }
        val a = open(shelf(card1, card2), dark)
        screen(a, "libby-all-tab-$s", dark)
        http.on("GET", "/libraries/poudre/media", 200, page(21,
            item(fourthWing, "Fourth Wing", "Rebecca Yarros", """"isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":16,"estimatedWaitDays":27"""),
            item("11051667", "Onyx Storm", "Rebecca Yarros", """"isAvailable":false,"isHoldable":true,"ownedCopies":12,"holdsCount":40,"estimatedWaitDays":45""")))
        http.on("GET", "/libraries/frontrange/media", 200, page(99,
            item(fourthWing, "Fourth Wing", "Rebecca Yarros", """"isAvailable":false,"isHoldable":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63"""),
            item("11051667", "Onyx Storm", "Rebecca Yarros", """"isAvailable":true,"isHoldable":true,"ownedCopies":30,"availableCopies":2"""),
            item("5442791", "The Things We Leave Unfinished", "Rebecca Yarros", """"isAvailable":false,"isHoldable":false,"ownedCopies":2,"holdsCount":3"""), next = true))
        all(a.window.decorView).filterIsInstance<EditText>().single().apply { setText("rebecca yarros"); onEditorAction(EditorInfo.IME_ACTION_SEARCH) }
        waitFor("the results") { "The Things We Leave Unfinished" in texts(a.window.decorView) }
        settle()
        screen(a, "libby-all-results-$s", dark)

        // a title's details: every library's live numbers first, one line each
        http.on("POST", "/libraries/poudre/media/availability", 200, """{"items":[{"id":"$fourthWing","isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":16,"estimatedWaitDays":27}]}""")
        http.on("POST", "/libraries/frontrange/media/availability", 200, """{"items":[{"id":"$fourthWing","isAvailable":false,"isHoldable":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63}]}""")
        var before = ShadowDialog.getLatestDialog()
        row(a, "Fourth Wing").performClick(); idle()
        val d = nextDialog(before)
        dialog(d, "libby-all-details-$s", dark, narrow = true)
        // Place hold, straight from the details: the question names the library and its line
        d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        val hold = nextDialog(d)
        dialog(hold, "libby-all-hold-$s", dark, narrow = true)
        hold.no(); idle()

        // the same details with Lakeside not answering: its line keeps the search's numbers and says so
        http.on("POST", "/libraries/poudre/media/availability", 200, """{"items":[{"id":"$fourthWing","isAvailable":false,"isHoldable":true,"ownedCopies":9,"holdsCount":16,"estimatedWaitDays":27}]}""")
        http.offline("POST", "/libraries/frontrange/media/availability")
        before = ShadowDialog.getLatestDialog()
        row(a, "Fourth Wing").performClick(); idle()
        val silent = nextDialog(before)
        assertTrue(texts(silent.window!!.decorView).toString(), texts(silent.window!!.decorView).any { it.contains("(from the search; it did not answer just now)") })
        dialog(silent, "libby-all-silent-details-$s", dark, narrow = true)
        silent.no(); idle()

        // Borrow: the copy at Lakeside
        http.on("POST", "/libraries/poudre/media/availability", 200, """{"items":[{"id":"11051667","isAvailable":false,"isHoldable":true,"ownedCopies":12,"holdsCount":40,"estimatedWaitDays":45}]}""")
        http.on("POST", "/libraries/frontrange/media/availability", 200, """{"items":[{"id":"11051667","isAvailable":true,"isHoldable":true,"ownedCopies":30,"availableCopies":2}]}""")
        http.on("GET", "/card/222/loan/11051667/periods", 200, """{"options":[[7,"days"],[14,"days"],[21,"days"]],"preference":[21,"days"]}""")
        before = ShadowDialog.getLatestDialog()
        all(row(a, "Onyx Storm")).filterIsInstance<TextView>().first { it.text == "Borrow" }.performClick(); idle()
        val borrow = nextDialog(before)
        dialog(borrow, "libby-all-borrow-$s", dark, narrow = true)
        borrow.no(); idle()

        // one library failing: the others' titles, and a sentence on the one that failed
        http.offline("GET", "/libraries/poudre/media")
        http.on("GET", "/libraries/frontrange/media", 200, page(99,
            item(fourthWing, "Fourth Wing", "Rebecca Yarros", """"isAvailable":false,"isHoldable":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63""")))
        all(a.window.decorView).filterIsInstance<EditText>().single().apply { setText("fourth wing"); onEditorAction(EditorInfo.IME_ACTION_SEARCH) }
        waitFor("the note") { texts(a.window.decorView).any { it.startsWith("$poudre could not be searched") } }
        settle()
        screen(a, "libby-all-failed-$s", dark)

        // one library's answer came but could not be read (a Wi-Fi sign-in page): said in words, not as "HTTP 200"
        http.on("GET", "/libraries/poudre/media", 200, "<html><body>Sign in to use this Wi-Fi</body></html>")
        http.on("GET", "/libraries/frontrange/media", 200, page(99,
            item(fourthWing, "Fourth Wing", "Rebecca Yarros", """"isAvailable":false,"isHoldable":true,"ownedCopies":66,"holdsCount":294,"estimatedWaitDays":63""")))
        all(a.window.decorView).filterIsInstance<EditText>().single().apply { setText("fourth wing"); onEditorAction(EditorInfo.IME_ACTION_SEARCH) }
        waitFor("the note") { texts(a.window.decorView).any { it.startsWith("$poudre could not be searched:") } }
        settle()
        screen(a, "libby-all-unreadable-$s", dark)
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
        a.finish(); idle()
        for ((id, _) in covered) covers.file(id).delete()
    }

    @Test fun lightAndDark() {
        for (dark in listOf(false, true)) { browsing(dark); allLibraries(dark) }
    }
}
