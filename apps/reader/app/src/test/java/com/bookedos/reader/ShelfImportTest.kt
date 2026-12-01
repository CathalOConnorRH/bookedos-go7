// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.LibraryActivity
import com.bookedos.reader.ui.PanelClean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.time.Duration

/**
 * Adding books from the shelf while another import runs, and an import that ends after its screen has closed. Nothing
 * here reaches the engine: the files are of a kind the reader does not open (.xyz), or
 * a document that cannot be read, held back until the test lets it fail.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShelfImportTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Before fun setUp() {
        val db = Db(ctx)
        listOf("books", "highlights", "bookmarks", "collections", "collection_books", "plugin_books").forEach { db.writableDatabase.execSQL("DELETE FROM $it") }
        Prefs(ctx).apply { shelfSource = ""; darkMode = false }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
        ShadowToast.reset()
    }

    @After fun tearDown() { PanelClean.sink = null; Prefs(ctx).darkMode = false; Design.setDark(false) }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }

    private fun file(name: String) = Uri.fromFile(File(ctx.cacheDir, name).apply { writeText("not a book") })

    /** A document whose reading waits for [release], then fails: an import that is still running while the test goes on. */
    private fun slow(name: String, release: java.util.concurrent.CountDownLatch): Uri = Uri.parse("content://test.slow/$name").also { u ->
        shadowOf(ctx.contentResolver).registerInputStream(u, object : java.io.InputStream() {
            override fun read(): Int { release.await(); throw java.io.IOException("unreadable") }
            override fun read(b: ByteArray, off: Int, len: Int): Int = read()
        })
    }

    /** Add books, and the picker answering with [uris]. */
    private fun pick(a: LibraryActivity, vararg uris: Uri) {
        (all(a.window.decorView).filterIsInstance<TextView>().first { it.text == "Add books" }.parent as View).performClick()
        val asked = shadowOf(a).nextStartedActivityForResult
        // Add books opens its screen; Local's picker answers it, and it hands the files back to the shelf
        val data = Intent().putExtra(com.bookedos.reader.ui.AddBooksActivity.EXTRA_KIND, com.bookedos.reader.ui.AddBooksActivity.FILES).apply {
            if (uris.size == 1) setData(uris[0])
            else clipData = ClipData.newRawUri("", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
        }
        shadowOf(a).receiveResult(asked.intent, Activity.RESULT_OK, data)
    }

    /** Idles the main thread until [done] or ten seconds have passed: the import runs on a thread of its own. */
    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) { idle(10); Thread.sleep(5) }
        assertTrue("timed out", done())
    }

    private fun dialogs() = ShadowDialog.getShownDialogs().map { (it as android.app.AlertDialog) }

    @Test fun filesPickedWhileAnImportRunsWaitTheirTurn() {
        val a = Robolectric.buildActivity(LibraryActivity::class.java).setup().get()
        val release = java.util.concurrent.CountDownLatch(1)
        pick(a, slow("one.epub", release), file("two.xyz"))
        // the first is still being read when more are picked: they wait, and it says so (they were dropped without a word)
        pick(a, file("three.xyz"), file("four.xyz"))
        assertEquals("Still adding the last books. These 2 files come next.", ShadowToast.getTextOfLatestToast())
        release.countDown()
        until { dialogs().size >= 2 }
        idle(100)
        val said = dialogs().map { it.findViewById<TextView>(android.R.id.message)?.text?.toString() ?: "" }
        assertEquals("both imports ran, in order, each with its own report: $said", 2, said.size)
        assertTrue(said[0], said[0].contains("one.epub") && said[0].contains("two.xyz"))
        assertTrue(said[1], said[1].contains("three.xyz") && said[1].contains("four.xyz"))
    }

    @Test fun anImportThatEndsAfterItsScreenClosedSaysSoWithoutAWindow() {
        val ctl = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a = ctl.get()
        val release = java.util.concurrent.CountDownLatch(1)
        pick(a, slow("damaged.epub", release))
        ctl.pause().stop().destroy()                 // Back while "Adding 1 file..." showed
        release.countDown()
        until { ShadowToast.getTextOfLatestToast() == "Could not add 1 file." }
        assertNull("no dialog on a closed screen (it crashed the app)", ShadowDialog.getLatestDialog())
    }

    private fun texts(a: Activity) = all(a.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    // Dark App switched in Settings while a folder was scanned: the shelf is built again, and the import went with the old
    // one. The new shelf had no progress line, let a second import start alongside, and was not drawn again when the books
    // came in; the files waiting their turn were dropped without a word.
    @Test fun anImportRunningWhenTheShelfIsBuiltAgainCarriesOnInTheNewOne() {
        val ctl = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val first = ctl.get()
        val release = java.util.concurrent.CountDownLatch(1)
        pick(first, slow("one.epub", release))
        pick(first, file("two.xyz"), file("three.xyz"))
        assertEquals("Still adding the last books. These 2 files come next.", ShadowToast.getTextOfLatestToast())
        Prefs(ctx).darkMode = true                 // Settings > Dark App, over the shelf
        ctl.pause().resume(); idle()
        val now = ctl.get()
        assertTrue("built again", now !== first && first.isDestroyed)
        until { "Adding 1 of 1\u2026" in texts(now) }
        // one import at a time still: a file picked on the new shelf waits its turn too
        pick(now, file("four.xyz"))
        assertEquals("Still adding the last books. This file comes next.", ShadowToast.getTextOfLatestToast())
        // what the import brings in (the engine does not load here, so its row is put in as it runs)
        Db(ctx).addBook("content://test/emma", "/p/emma.epub", "Emma", "Jane Austen", "epub", 1L)
        assertFalse("Emma" in texts(now))
        release.countDown()
        until { dialogs().size >= 3 }
        idle(100)
        val said = dialogs().map { it.findViewById<TextView>(android.R.id.message)?.text?.toString() ?: "" }
        assertEquals("every import ran, in order, and told the new shelf: $said", 3, said.size)
        assertTrue(said[0], said[0].contains("one.epub"))
        assertTrue(said[1], said[1].contains("two.xyz") && said[1].contains("three.xyz"))
        assertTrue(said[2], said[2].contains("four.xyz"))
        assertTrue("the new shelf was drawn again with what came in", "Emma" in texts(now))
        assertFalse("and its import line has gone", texts(now).any { it.startsWith("Adding") })
    }

    // Back while an import ran, with more waiting: those were dropped without a word, though a toast had said they came next.
    @Test fun leavingTheShelfWithFilesWaitingSaysTheyWereNotAdded() {
        val ctl = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a = ctl.get()
        val release = java.util.concurrent.CountDownLatch(1)
        pick(a, slow("one.epub", release))
        pick(a, file("two.xyz"), file("three.xyz"), file("four.xyz"))
        a.finish(); ctl.pause().stop().destroy()      // Back
        assertEquals("3 files waiting their turn were not added.", ShadowToast.getTextOfLatestToast())
        release.countDown()
        until { ShadowToast.getTextOfLatestToast() == "Could not add 1 file." }
        Thread.sleep(200); idle(100)
        assertFalse("the files dropped were not tried", ShadowToast.showedToast("Could not add 3 files."))
        assertEquals("the wait, the drop and the one that ran", 3, ShadowToast.shownToastCount())
        assertNull("no dialog on a closed screen", ShadowDialog.getLatestDialog())
    }
}
