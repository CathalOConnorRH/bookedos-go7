// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.plugin.Plugins
import com.bookedos.reader.plugin.libby.Http
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.ui.LibraryActivity
import com.bookedos.reader.ui.PanelClean
import com.bookedos.reader.ui.SettingsActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/**
 * Plugins on the shelf (2026-09-23): a Settings section each, a tab next to Books while switched on, and the
 * books a plugin downloaded in a row of their own on the home. The network is a fake that fails the test if touched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PluginShelfTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var db: Db
    private lateinit var store: LibbyStore
    private var bookId = 0L
    private val noNetwork = object : Http {
        override fun send(r: Http.Request): Http.Response = throw AssertionError("the network was touched: ${r.method} ${r.url}")
        override fun download(url: String, dest: File, progress: (Long, Long) -> Unit) = throw AssertionError("the network was touched: $url")
    }

    @Before fun setUp() {
        db = Db(ctx)
        listOf("books", "highlights", "bookmarks", "collections", "collection_books", "plugin_books").forEach { db.writableDatabase.execSQL("DELETE FROM $it") }
        bookId = db.addBook("content://x/pi", "/p/pi.epub", "Life of Pi", "Yann Martel", "epub", 1)
        store = LibbyStore(ctx); store.unlink(); store.enabled = false
        Prefs(ctx).shelfSource = ""; Prefs(ctx).libraryView = "list"
        LibbyPlugin.http = { noNetwork }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
    }

    @After fun tearDown() { PanelClean.sink = null; store.unlink(); store.enabled = false }

    private fun open(): LibraryActivity = Robolectric.buildActivity(LibraryActivity::class.java).setup().get().also { layout(it) }
    private fun layout(a: android.app.Activity) {
        val v = a.window.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(1264, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1680, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1264, 1680)
    }
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun tab(a: android.app.Activity, label: String) = all(a.window.decorView).firstOrNull { it.contentDescription == "$label tab" }

    @Test fun libbyIsAPluginAndOffByDefault() {
        assertEquals(listOf("libby"), Plugins.all.map { it.id })
        assertTrue(Plugins.enabled(ctx).isEmpty())
    }

    /** No tabs, whatever is switched on (2026-09-24: "There is no more tabs"). */
    @Test fun thereAreNoTabs() {
        for (on in listOf(false, true)) {
            store.enabled = on
            val a = open()
            assertNull(tab(a, "Books")); assertNull(tab(a, "Libby"))
            assertTrue("Life of Pi" in texts(a))
        }
    }

    /** A book a Libby loan brought is on the shelf with the rest, saying it is Libby's and when the loan ends, Libby on or off. */
    @Test fun aBookALibbyLoanBroughtSaysSoAndWhenItIsDue() {
        store.enabled = true
        db.setPluginBook(bookId, "libby", "111/9001", System.currentTimeMillis() + 5 * 86_400_000L)
        val a = open()
        val t = texts(a)
        assertFalse("no row of its own any more: $t", "FROM LIBBY" in t)
        assertTrue("its source and its due date: $t", t.any { it.startsWith("Libby  \u00b7  Due in") })
        store.enabled = false
        assertTrue(texts(open()).any { it.startsWith("Libby  \u00b7  Due in") })
    }

    @Test fun settingsHaveALibbySection() {
        val s = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        layout(s)
        val t = texts(s)
        assertTrue(t.toString(), "LIBBY" in t)
        assertTrue("Show Libby on the shelf" in t)
        assertTrue(t.toString(), "None yet" in t)
        // the libraries and both ways to add them, each a row of its own (2026-09-24)
        for (row in listOf("Your libraries", "Find your library", "Import from another device")) assertTrue("$row: $t", row in t)
        // no DRM-free switch, no note about it, no mention of DRM (2026-09-24)
        assertFalse(t.toString(), "Search only books this reader can download" in t)
        assertFalse(t.toString(), t.any { it.contains("DRM") || it.contains("The Libby integration is experimental") })
        fun rowOf(label: String) = all(s.window.decorView).filterIsInstance<TextView>().first { it.text == label }.let { v -> generateSequence(v as View) { it.parent as? View }.first { it.hasOnClickListeners() } }
        rowOf("Find your library").performClick(); idle()
        assertEquals(com.bookedos.reader.plugin.libby.LibbySignInActivity::class.java.name, shadowOf(s).nextStartedActivity.component?.className)
        rowOf("Import from another device").performClick(); idle()
        val code = shadowOf(s).nextStartedActivity
        assertEquals(com.bookedos.reader.plugin.libby.LibbyAccountActivity::class.java.name, code.component?.className)
        assertTrue("straight onto the setup code's steps", code.getBooleanExtra(com.bookedos.reader.plugin.libby.LibbyAccountActivity.EXTRA_CODE, false))
        rowOf("Your libraries").performClick(); idle()
        assertEquals(com.bookedos.reader.plugin.libby.LibbyAccountActivity::class.java.name, shadowOf(s).nextStartedActivity.component?.className)
        // switching it on from there
        val row = all(s.window.decorView).filterIsInstance<TextView>().first { it.text == "Show Libby on the shelf" }.parent as View
        row.performClick(); idle()
        assertTrue(store.enabled)
    }

    @Test fun pluginBooksAreRecordedAndGoWithTheBook() {
        db.setPluginBook(bookId, "libby", "111/9001", 123L)
        assertEquals(bookId, db.pluginBook("libby", "111/9001"))
        assertEquals(123L, db.pluginBooks("libby").single().second)
        assertTrue(db.pluginBooks("other").isEmpty())
        db.deleteBook(bookId)
        assertNull(db.pluginBook("libby", "111/9001"))
    }

    @Test fun anOlderLibraryGetsThePluginTable() {
        db.writableDatabase.execSQL("DROP TABLE plugin_books")
        db.onUpgrade(db.writableDatabase, 5, 6)
        db.setPluginBook(bookId, "libby", "1/2", 0L)
        assertEquals(1, db.pluginBooks("libby").size)
    }

    @Test fun thePluginSettingsFileIsLeftOutOfBackups() {
        val rules = File("src/main/res/xml/data_extraction_rules.xml").readText() + File("src/main/res/xml/backup_rules.xml").readText()
        assertEquals(3, Regex("path=\"${LibbyStore.FILE}.xml\"").findAll(rules).count())
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("@xml/data_extraction_rules") && manifest.contains("@xml/backup_rules"))
    }
}
