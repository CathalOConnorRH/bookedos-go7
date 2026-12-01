// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.CheckedFolder
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Importer
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.epd.UpdateQuality
import com.bookedos.reader.plugin.libby.LibbyPlugin
import com.bookedos.reader.plugin.libby.LibbyStore
import com.bookedos.reader.ui.AddBooksActivity
import com.bookedos.reader.ui.AppOpens
import com.bookedos.reader.ui.LibraryActivity
import com.bookedos.reader.ui.PanelClean
import com.bookedos.reader.ui.ShelfImports
import org.json.JSONObject
import org.junit.After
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.time.Duration
import java.util.Base64

/**
 * Add books split into File and Folder, a folder looked through again each time the app opens, and Libby asked each time
 * it opens (2026-09-24 evening): what counts as the app being opened (ui/AppOpens.kt), the folder's question, the
 * check on the shelf (new books only, a book taken off the shelf left off, nothing said when nothing is new), Stop, and
 * Libby's switch. The folders are a fake provider's; the engine that reads a book in is native, so the one step that
 * copies a new book in is a stand-in ([ShelfImports.importOne]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w595dp-h790dp-340dpi")
class ShelfFoldersTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var db: Db
    private lateinit var prefs: Prefs
    private val http = LibbyTest.FakeHttp()
    private val importOne = ShelfImports.importOne
    /** What the stand-in import was handed, as canonical URIs. */
    private val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val ctls = HashMap<Activity, ActivityController<*>>()

    @Before fun setUp() {
        db = Db(ctx); prefs = Prefs(ctx)
        listOf("books", "highlights", "bookmarks", "collections", "collection_books", "plugin_books").forEach { db.writableDatabase.execSQL("DELETE FROM $it") }
        ctx.getSharedPreferences("reader", android.content.Context.MODE_PRIVATE).edit().remove("checkedFolders").remove("removedDocs").remove("removedPrints").remove("knownCopies").remove("failedDocs").remove("tryingDoc").commit()
        prefs.libraryView = "list"; prefs.shelfSource = ""; prefs.darkMode = false
        Robolectric.setupContentProvider(FakeTree::class.java, FakeTree.AUTH)
        FakeTree.docs.clear(); FakeTree.gate = null
        FakeTree.dir("root", "Novels", "root/a.epub", "root/b.epub", "root/sub", "root/notes.docx")
        FakeTree.file("root/a.epub", "Alpha.epub"); FakeTree.file("root/b.epub", "Beta.epub"); FakeTree.file("root/notes.docx", "notes.docx")
        FakeTree.dir("root/sub", "Series", "root/sub/c.epub")
        FakeTree.file("root/sub/c.epub", "Gamma.epub")
        // a new document is "read in" by adding its record, as the importer would once the engine had opened it
        ShelfImports.importOne = { _, u ->
            val key = Importer.canonical(u).toString(); calls += key
            val name = FakeTree.docs[DocumentsContract.getDocumentId(u)]!!.name
            Importer.Result.Added(db.addBook(key, "/p/$name", name.substringBeforeLast('.'), "", "epub", 10), name)
        }
        LibbyStore(ctx).apply { unlink(); enabled = false; refreshOnOpen = true }
        LibbyPlugin.http = { http }
        PanelClean.reset(); PanelClean.sink = { _, _, _ -> }
    }

    @After fun tearDown() {
        FakeTree.gate?.countDown(); FakeTree.gate = null
        ShelfImports.importOne = importOne
        PanelClean.sink = null
        LibbyStore(ctx).apply { unlink(); enabled = false; refreshOnOpen = true }
        ctx.getSharedPreferences("reader", android.content.Context.MODE_PRIVATE).edit().remove("checkedFolders").remove("removedDocs").remove("removedPrints").remove("knownCopies").remove("failedDocs").remove("tryingDoc").commit()
    }

    private fun idle(ms: Long = 10) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for $what"); Thread.sleep(15); idle() }
    }
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun texts(a: Activity) = texts(a.window.decorView)
    private fun described(v: View, prefix: String) = all(v).first { it.contentDescription?.toString()?.startsWith(prefix) == true }
    private fun described(a: Activity, prefix: String) = described(a.window.decorView, prefix)
    private fun tapText(v: View, label: String) { all(v).filterIsInstance<TextView>().first { it.text.toString() == label }.performClick(); idle() }

    private fun shelf(): LibraryActivity = Robolectric.buildActivity(LibraryActivity::class.java).setup().windowFocusChanged(true).also { ctls[it.get()] = it }.get().also { idle() }
    private fun addBooks(): AddBooksActivity = Robolectric.buildActivity(AddBooksActivity::class.java).setup().windowFocusChanged(true).also { ctls[it.get()] = it }.get().also { idle() }

    /** Another screen of the app over [a], and back from it: the app was never away. */
    private fun anotherScreenAndBack(a: Activity) {
        val c = ctls[a]!!
        c.pause(); val other = Robolectric.buildActivity(Activity::class.java).setup(); c.stop()
        other.pause(); c.restart(); c.resume(); other.stop().destroy(); idle()
    }
    /** The home screen, and the app opened again with [a] in front. */
    private fun awayAndBack(a: Activity) { val c = ctls[a]!!; c.pause().stop(); idle(); c.restart(); c.resume(); idle() }

    private fun tree(id: String = "root") = DocumentsContract.buildTreeDocumentUri(FakeTree.AUTH, id)
    private fun doc(id: String) = Importer.canonical(DocumentsContract.buildDocumentUriUsingTree(tree(), id)).toString()
    /** Novels checked as the app opens, with the grant a folder picked keeps. */
    private fun checkNovels() {
        ctx.contentResolver.takePersistableUriPermission(tree(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.checkedFolders = listOf(CheckedFolder(tree().toString(), "Novels"))
    }
    /** A file put in Novels itself. */
    private fun addToRoot(id: String, name: String, bytes: ByteArray? = null) {
        FakeTree.file(id, name, bytes); FakeTree.docs["root"] = FakeTree.docs["root"]!!.let { it.copy(children = it.children + id) }
    }
    private fun lastToast() = ShadowToast.getTextOfLatestToast()?.toString()

    // ------------------------------------------------------------------ what an opening is

    @Test fun anOpeningIsTheAppComingToTheFrontNotOneOfItsScreens() {
        val c = Robolectric.buildActivity(Activity::class.java).setup(); ctls[c.get()] = c
        assertTrue("the app started: an opening", AppOpens.take("t"))
        assertFalse("once for each opening", AppOpens.take("t"))
        assertTrue("each key its own", AppOpens.take("u"))
        anotherScreenAndBack(c.get())
        assertFalse("another of its screens and back: not an opening", AppOpens.take("t"))
        awayAndBack(c.get())
        assertTrue("the home screen and back: an opening", AppOpens.take("t"))
        // a picker the app opened, and back from it: not an opening
        AppOpens.expectReturn(); awayAndBack(c.get())
        assertFalse(AppOpens.take("t"))
        awayAndBack(c.get())
        assertTrue("the next time it is left and opened: one again", AppOpens.take("t"))
        // a window that let the app show through (never stopped): nothing waited for, and the next return counts
        AppOpens.expectReturn(); c.pause(); c.resume(); idle()
        awayAndBack(c.get())
        assertTrue(AppOpens.take("t"))
    }

    // ------------------------------------------------------------------ the check on the shelf

    /**
     * A folder checked as the app opens: the books in it and its folders not on the shelf are added, and said; one on the
     * shelf already is passed over without being read, and so is one taken off the shelf. Not again until the app is
     * opened again (a book put in the folder meanwhile waits for it), then that book comes in.
     */
    @Test fun aCheckedFolderIsLookedThroughEachTimeTheAppOpens() {
        checkNovels()
        db.addBook(doc("root/a.epub"), "/p/a", "Alpha", "", "epub", 10)
        prefs.docRemoved(doc("root/b.epub"), 10, null)
        val a = shelf()
        waitFor("the check") { !ShelfImports.running }
        assertEquals("only the new book, in the folder inside it", listOf(doc("root/sub/c.epub")), calls.toList())
        assertEquals("Added 1 new book from your folders", lastToast())
        assertTrue(texts(a).toString(), "Gamma" in texts(a) && "Alpha" in texts(a) && "Beta" !in texts(a))

        calls.clear(); ShadowToast.reset()
        addToRoot("root/d.epub", "Delta.epub")
        anotherScreenAndBack(a)
        settle()
        assertTrue("back from another of the app's screens: not looked through again, though a new book is there: $calls", calls.isEmpty() && !ShelfImports.running)

        awayAndBack(a)
        waitFor("the second check") { calls.isNotEmpty() && !ShelfImports.running }
        assertEquals(listOf(doc("root/d.epub")), calls.toList())
        assertEquals("Added 1 new book from your folders", lastToast())
        assertTrue(texts(a).toString(), "Delta" in texts(a))
    }

    /**
     * Nothing new: nothing is said, no line comes and goes at the foot, and the shelf is not drawn again for it (the check
     * held on its folder while the shelf settles, then let go, and every panel request after that recorded). A folder that
     * cannot be read now (its card out) is passed over as quietly, and with no folder checked nothing is read.
     */
    @Test fun aCheckThatFindsNothingNewSaysNothing() {
        checkNovels()
        for (id in listOf("root/a.epub", "root/b.epub", "root/sub/c.epub")) db.addBook(doc(id), "/p/$id", id, "", "epub", 10)
        val gate = java.util.concurrent.CountDownLatch(1); FakeTree.gate = gate
        val a = shelf()
        assertTrue("the check waits on its folder", ShelfImports.running)
        settle()
        val asked = mutableListOf<String>(); PanelClean.sink = { _, r, q -> asked += "$q $r" }
        gate.countDown()
        waitFor("the check") { !ShelfImports.running }
        settle()
        assertTrue(calls.isEmpty())
        assertEquals("not a word", null, lastToast())
        assertEquals("nothing drawn: no line, no shelf redrawn", emptyList<String>(), asked)
        assertTrue(texts(a).none { it.startsWith("Adding new books") })

        val gone = DocumentsContract.buildTreeDocumentUri("gone.provider", "x")
        ctx.contentResolver.takePersistableUriPermission(gone, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.checkedFolders = listOf(CheckedFolder(gone.toString(), "Card"))
        awayAndBack(a)
        waitFor("the check") { !ShelfImports.running }
        assertEquals(null, lastToast())
        prefs.checkedFolders = emptyList(); awayAndBack(a); idle()
        assertFalse("no folders, no check", ShelfImports.running)
    }

    /**
     * A book taken off the shelf is left in its folder by the checks after (it came back each time the app opened), by its
     * address and, reached under another address, by its bytes; picked again it is no longer left. A document found by its
     * bytes to be a book already on the shelf is not read again. A different file saved later under a removed one's name
     * is not left out.
     */
    @Test fun aBookTakenOffTheShelfStaysOffAndACopyIsNotReadAgain() {
        for ((id, title) in listOf("root/a.epub" to "Alpha", "root/b.epub" to "Beta", "root/sub/c.epub" to "Gamma")) db.addBook(doc(id), "/p/$id", title, "", "epub", 10)
        // Omega came through Downloads (another address), its kept copy holding the bytes a folder will hold later
        val omega = "omega bytes".toByteArray()
        val kept = java.io.File(ctx.filesDir, "omega.epub").apply { writeBytes(omega) }
        db.addBook("content://com.android.providers.downloads.documents/document/msf%3A7", kept.path, "Omega", "", "epub", omega.size.toLong())
        val a = shelf()
        remove(a, "Beta"); remove(a, "Omega")
        waitFor("Omega's print, read from its copy moved aside") { prefs.removedPrints.isNotEmpty() && ctx.filesDir.resolve("books").listFiles()?.none { it.name.startsWith(Importer.REMOVED_PREFIX) } != false }
        assertFalse("its copy is gone", kept.exists())
        assertTrue(prefs.removedDocs.toString(), prefs.isRemoved(doc("root/b.epub"), 10))
        assertFalse("Beta" in texts(a) || "Omega" in texts(a))

        // checked from now on: Omega is in it under the folder's own address; a copy of Alpha answers "already there"
        checkNovels()
        addToRoot("root/omega.epub", "Omega.epub", omega)
        addToRoot("root/copy.epub", "Copy.epub")
        ShelfImports.importOne = { _, u -> calls += Importer.canonical(u).toString(); Importer.Result.Exists(1L) }
        awayAndBack(a)
        waitFor("the check") { calls.isNotEmpty() && !ShelfImports.running }
        assertEquals("Beta and Omega left where they are; only the copy read", listOf(doc("root/copy.epub")), calls.toList())
        assertTrue(prefs.isRemoved(doc("root/omega.epub"), omega.size.toLong()))
        assertTrue("${doc("root/copy.epub")}|10|0" in prefs.knownCopies)
        calls.clear(); awayAndBack(a)
        waitFor("the check") { !ShelfImports.running }
        settle()
        assertTrue("the copy is not read again: $calls", calls.isEmpty())

        // another file saved under Beta's name (another size): not left out
        FakeTree.docs["root/b.epub"] = FakeTree.docs["root/b.epub"]!!.copy(size = 99)
        awayAndBack(a)
        waitFor("the check") { calls.isNotEmpty() && !ShelfImports.running }
        assertEquals(listOf(doc("root/b.epub")), calls.toList())

        // picked again by hand: no longer left out
        prefs.docsBack(listOf(doc("root/omega.epub")))
        assertFalse(prefs.isRemoved(doc("root/omega.epub"), omega.size.toLong()))
    }

    /** The long-press menu's Remove dialog for [title], its [button] pressed (positive Remove, neutral Delete). */
    private fun removeDialog(a: Activity, title: String, button: Int) {
        all(a.window.decorView).first { it.isClickable && it.contentDescription?.toString()?.startsWith("$title, ") == true }.performLongClick(); idle()
        val menu = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        val items = (0 until menu.listView.adapter.count).map { menu.listView.adapter.getItem(it).toString() }
        shadowOf(menu).clickOnItem(items.indexOf("Remove from library")); idle()
        val d = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        assertEquals("Remove", d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).text.toString())
        assertEquals("Delete", d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).text.toString())
        assertEquals("Keep", d.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).text.toString())
        d.getButton(button).performClick()
        waitFor("$title gone") { title !in texts(a) }
    }

    /**
     * Delete, beside Remove and Keep (2026-09-27): the book leaves the shelf and its original file is deleted
     * too, through the folder's grant for a book from a folder, through the file's own kept grant for one picked by hand.
     * Remove still leaves the file alone. A file the app can no longer reach stays, and the reader is told.
     */
    @Test fun deleteTakesTheOriginalFileTooAndRemoveLeavesIt() {
        ctx.contentResolver.takePersistableUriPermission(tree(), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        prefs.checkedFolders = listOf(CheckedFolder(tree().toString(), "Novels"))
        db.addBook(doc("root/a.epub"), "/p/a.epub", "Alpha", "", "epub", 10)
        db.addBook(doc("root/b.epub"), "/p/b.epub", "Beta", "", "epub", 10)
        // Gamma was picked by hand from another provider's folder: the grant kept is on the file itself
        val gammaUri = DocumentsContract.buildDocumentUri(FakeTree.AUTH, "root/sub/c.epub")
        ctx.contentResolver.takePersistableUriPermission(gammaUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        db.addBook(gammaUri.toString(), "/p/c.epub", "Gamma", "", "epub", 10)
        val a = shelf()
        waitFor("shelf up") { "Alpha" in texts(a) && "Gamma" in texts(a) }
        removeDialog(a, "Alpha", android.content.DialogInterface.BUTTON_NEUTRAL)
        assertFalse("Alpha's file deleted through the folder's grant", FakeTree.docs.containsKey("root/a.epub"))
        assertFalse("and out of the folder's listing", "root/a.epub" in FakeTree.docs["root"]!!.children)
        assertTrue(db.books().none { it.title == "Alpha" })
        removeDialog(a, "Beta", android.content.DialogInterface.BUTTON_POSITIVE)
        assertTrue("Remove leaves Beta's file", FakeTree.docs.containsKey("root/b.epub"))
        assertTrue(db.books().none { it.title == "Beta" })
        removeDialog(a, "Gamma", android.content.DialogInterface.BUTTON_NEUTRAL)
        assertFalse("Gamma's file deleted by its own grant", FakeTree.docs.containsKey("root/sub/c.epub"))
        assertTrue("and that grant let go", ctx.contentResolver.persistedUriPermissions.none { it.uri == gammaUri })
        assertTrue("the folder's grant stays", ctx.contentResolver.persistedUriPermissions.any { it.uri == tree() })
        // a file from a provider the app holds no grant for: off the shelf, the file stays, the reader is told
        val far = DocumentsContract.buildDocumentUri("other.provider", "x/far.epub")
        db.addBook(far.toString(), "/p/far.epub", "Far", "", "epub", 10)
        awayAndBack(a); waitFor("Far up") { "Far" in texts(a) }
        removeDialog(a, "Far", android.content.DialogInterface.BUTTON_NEUTRAL)
        assertTrue("told: ${lastToast()}", lastToast()?.contains("Delete it in Files") == true)
    }

    /**
     * R1: Delete of books picked from Downloads before the app kept grants. An id that is an entry of Android's download
     * list (a bare number) names no file: nothing is deleted for it and nothing is asked of the media store; the book leaves
     * the shelf and the reader is told to delete it in Files. It was read as media store row 61, and that row's file (some
     * other file) was deleted. A media store download (msf:61) that nothing else reaches is put to Android's consent, for
     * its own row only; when the store refuses that, the book leaves the shelf with the same word.
     */
    /** Delete of a book whose file is already gone (deleted in Files first): off the shelf, nothing asked, and told so plainly. */
    @Test fun deleteOfABookWhoseFileIsAlreadyGoneSaysSo() {
        Robolectric.setupContentProvider(GrantsTest.FakeMedia::class.java, android.provider.MediaStore.AUTHORITY)
        val gone = java.io.File(ctx.cacheDir, "gone-${System.nanoTime()}.epub")
        GrantsTest.FakeMedia.path61 = gone.absolutePath; GrantsTest.FakeMedia.asked.clear()
        org.robolectric.shadows.ShadowEnvironment.addExternalDir("storage")
        shadowOf(ctx.getSystemService(android.app.AppOpsManager::class.java)).setMode("android:manage_external_storage", ctx.applicationInfo.uid, ctx.packageName, android.app.AppOpsManager.MODE_ALLOWED)
        db.addBook(DocumentsContract.buildDocumentUri("com.android.providers.downloads.documents", "msf:61").toString(), "/p/g.epub", "Golf", "", "epub", 10)
        val a = shelf()
        waitFor("Golf up") { "Golf" in texts(a) }
        removeDialog(a, "Golf", android.content.DialogInterface.BUTTON_NEUTRAL)
        assertTrue("nothing asked of the media store: ${GrantsTest.FakeMedia.asked}", GrantsTest.FakeMedia.asked.isEmpty())
        assertTrue("told: ${lastToast()}", lastToast()?.contains("was not found") == true)
    }

    @Test fun deleteOfADownloadTouchesNoOtherFile() {
        Robolectric.setupContentProvider(GrantsTest.FakeMedia::class.java, android.provider.MediaStore.AUTHORITY)
        val other = java.io.File.createTempFile("another", ".pdf").apply { writeBytes(ByteArray(10)) }
        GrantsTest.FakeMedia.path61 = other.absolutePath; GrantsTest.FakeMedia.asked.clear()
        val downloads = "com.android.providers.downloads.documents"
        // the device's storage, and All files access as the system image gives it
        org.robolectric.shadows.ShadowEnvironment.addExternalDir("storage")
        fun allFiles(mode: Int) = shadowOf(ctx.getSystemService(android.app.AppOpsManager::class.java)).setMode("android:manage_external_storage", ctx.applicationInfo.uid, ctx.packageName, mode)
        allFiles(android.app.AppOpsManager.MODE_ALLOWED)
        try {
            db.addBook(DocumentsContract.buildDocumentUri(downloads, "61").toString(), "/p/d.epub", "Delta", "", "epub", 10)
            val a = shelf()
            waitFor("Delta up") { "Delta" in texts(a) }
            removeDialog(a, "Delta", android.content.DialogInterface.BUTTON_NEUTRAL)
            assertTrue("row 61's file is left alone", other.exists())
            assertTrue("nothing asked of the media store: ${GrantsTest.FakeMedia.asked}", GrantsTest.FakeMedia.asked.isEmpty())
            assertTrue("told: ${lastToast()}", lastToast()?.contains("Delete it in Files") == true)
            // without All files access, a media store download goes to Android's consent for its own row
            allFiles(android.app.AppOpsManager.MODE_ERRORED)
            db.addBook(DocumentsContract.buildDocumentUri(downloads, "msf:61").toString(), "/p/e.epub", "Echo", "", "epub", 10)
            awayAndBack(a)
            waitFor("Echo up") { "Echo" in texts(a) }
            removeDialog(a, "Echo", android.content.DialogInterface.BUTTON_NEUTRAL)
            assertEquals("its own row only", listOf("content://media/external/file/61"), GrantsTest.FakeMedia.asked.map { it.toString() })
            assertTrue(other.exists())
            assertTrue("refused: off the shelf all the same, and told: ${lastToast()}", lastToast()?.contains("Delete it in Files") == true)
        } finally { other.delete() }
    }

    /**
     * R6: the shelf's Mark as finished writes the mark alone. It wrote every column of the shelf's copy of the book, and a
     * place saved since the shelf read it (the reading screen's, as it closed) went back to the older one.
     */
    @Test fun markAsFinishedOnTheShelfKeepsThePlaceSavedSince() {
        val id = db.addBook(doc("root/a.epub"), "/p/a.epub", "Alpha", "", "epub", 10)
        val a = shelf()
        waitFor("shelf up") { "Alpha" in texts(a) }
        // the reading screen saves a place after the shelf has read the book
        db.book(id)!!.apply { page = 20; pageCount = 28; anchor = "the words of screen twenty"; progress = 20 / 27f }.let { db.saveProgress(it) }
        all(a.window.decorView).first { it.isClickable && it.contentDescription?.toString()?.startsWith("Alpha, ") == true }.performLongClick(); idle()
        val menu = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        val items = (0 until menu.listView.adapter.count).map { menu.listView.adapter.getItem(it).toString() }
        shadowOf(menu).clickOnItem(items.indexOf("Mark as finished")); idle()
        val b = db.book(id)!!
        assertTrue("marked", b.finished)
        assertEquals("the place saved since stands", listOf(20, 28), listOf(b.page, b.pageCount))
        assertEquals("the words of screen twenty", b.anchor)
    }

    /** [title] taken off the shelf as its menu does it, and the removal let finish (it reads the kept copy first). */
    private fun remove(a: Activity, title: String) {
        all(a.window.decorView).first { it.isClickable && it.contentDescription?.toString()?.startsWith("$title, ") == true }.performLongClick(); idle()
        val menu = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        val items = (0 until menu.listView.adapter.count).map { menu.listView.adapter.getItem(it).toString() }
        shadowOf(menu).clickOnItem(items.indexOf("Remove from library")); idle()
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        waitFor("$title gone") { title !in texts(a) }
    }

    /**
     * A file the check could not add is not copied in and tried again each time the app opens; changed (another size), or
     * picked by hand, it is tried again. One being added as the app died (an engine crash) is taken as failed at the next
     * check, not opened again.
     */
    @Test fun aFileThatCannotBeAddedIsNotTriedAgainAtEveryOpening() {
        checkNovels()
        for (id in listOf("root/a.epub", "root/b.epub")) db.addBook(doc(id), "/p/$id", id, "", "epub", 10)
        // the app died while adding Gamma last time
        prefs.tryingDoc = "${doc("root/sub/c.epub")}|10|0"
        addToRoot("root/bad.epub", "Bad.epub")
        ShelfImports.importOne = { _, u -> calls += Importer.canonical(u).toString(); Importer.Result.Failed("Bad.epub", "no readable text") }
        val a = shelf()
        waitFor("the check") { !ShelfImports.running }
        assertEquals("Gamma not opened again; Bad tried once", listOf(doc("root/bad.epub")), calls.toList())
        assertEquals(null, prefs.tryingDoc)
        assertEquals(null, lastToast())
        calls.clear(); awayAndBack(a)
        waitFor("the check") { !ShelfImports.running }
        settle()
        assertTrue("not tried again: $calls", calls.isEmpty())
        FakeTree.docs["root/bad.epub"] = FakeTree.docs["root/bad.epub"]!!.copy(modified = 5)
        awayAndBack(a)
        waitFor("the changed file tried") { calls.isNotEmpty() && !ShelfImports.running }
        assertEquals(listOf(doc("root/bad.epub")), calls.toList())
        calls.clear(); prefs.docsBack(listOf(doc("root/sub/c.epub")))
        awayAndBack(a)
        waitFor("Gamma, picked by hand, tried again") { calls.isNotEmpty() && !ShelfImports.running }
        assertEquals(listOf(doc("root/sub/c.epub")), calls.toList())
    }

    /** A folder this reader may not read (its settings restored from a backup keep no grants) is not walked, and says so. */
    @Test fun aFolderWithoutItsGrantIsNotLookedThrough() {
        prefs.checkedFolders = listOf(CheckedFolder(tree().toString(), "Novels"))
        shelf()
        settle()
        assertFalse(ShelfImports.running); assertTrue(calls.isEmpty())
        assertTrue(texts(addBooks()).toString(), "Not reachable now: pick it again with Folder" in texts(addBooks()))
        checkNovels()
        assertFalse("with its grant, nothing to say", "Not reachable now: pick it again with Folder" in texts(addBooks()))
    }

    /** The app opened while an import runs (a file opened from a file manager): the folders' check follows it, not lost. */
    @Test fun aCheckDueWhileAnImportRunsFollowsIt() {
        checkNovels()
        for (id in listOf("root/a.epub", "root/b.epub")) db.addBook(doc(id), "/p/$id", id, "", "epub", 10)
        val a = shelf()
        waitFor("the first check") { !ShelfImports.running }
        calls.clear()
        addToRoot("root/d.epub", "Delta.epub")
        // an import by hand of the folder inside, held on its folder, and the app opened meanwhile
        val gate = java.util.concurrent.CountDownLatch(1); FakeTree.gate = gate
        ShelfImports.addFolder(a, tree("root/sub")); idle()
        awayAndBack(a)
        settle()
        assertTrue("the check waits for the import", calls.isEmpty())
        FakeTree.gate = null; gate.countDown()
        waitFor("the check after it") { calls.isNotEmpty() && !ShelfImports.running }
        assertEquals(listOf(doc("root/d.epub")), calls.toList())
    }

    /** An import asked for while the quiet check runs does not wait behind it with "Still adding the last books". */
    @Test fun anImportAskedForDuringTheCheckGoesWithoutWaitingForIt() {
        checkNovels()
        val gate = java.util.concurrent.CountDownLatch(1)
        ShelfImports.importOne = { _, u -> calls += Importer.canonical(u).toString(); gate.await(); Importer.Result.Skipped("x", "stand-in") }
        val a = shelf()
        waitFor("the check under way") { calls.isNotEmpty() }
        ShadowToast.reset()
        // a folder whose books are all on the shelf: added at once, "Nothing new to add"
        for (id in listOf("root/a.epub", "root/b.epub", "root/sub/c.epub")) db.addBook(doc(id), "/p/$id", id, "", "epub", 10)
        ShelfImports.addFolder(a, tree("root/sub")); idle()
        assertFalse("no word about waiting: ${lastToast()}", lastToast()?.startsWith("Still adding") == true)
        gate.countDown()
        waitFor("both") { !ShelfImports.running }
        assertEquals("the check stopped at its next file", 1, calls.size)
        assertEquals("Nothing new to add", lastToast())
    }

    /** Back from a picker Add books opened is not the app being opened, through Add books' own Folder and File. */
    @Test fun backFromAPickerIsNotAnOpening() {
        val c = Robolectric.buildActivity(AddBooksActivity::class.java).setup().windowFocusChanged(true); ctls[c.get()] = c
        assertTrue(AppOpens.take("x"))
        for (half in listOf("Folder", "File")) {
            all(c.get().window.decorView).first { it.contentDescription == half }.performClick(); idle()
            val asked = shadowOf(c.get()).nextStartedActivityForResult
            c.pause().stop(); idle()
            shadowOf(c.get()).receiveResult(asked.intent, Activity.RESULT_CANCELED, null)
            c.restart(); c.resume(); idle()
            assertFalse("back from the $half picker", AppOpens.take("x"))
        }
        awayAndBack(c.get())
        assertTrue("the home screen and back still is", AppOpens.take("x"))
    }

    /** A loan's percent for the shelf: Libby's place, the last page the whole book, but not a book counted as one page. */
    @Test fun aLoansPercentForTheShelf() {
        assertEquals(42, com.bookedos.reader.plugin.libby.LibbyReadActivity.shelfPercent(0.42f, 120, 300))
        assertEquals("the last page", 100, com.bookedos.reader.plugin.libby.LibbyReadActivity.shelfPercent(0.97f, 300, 300))
        assertEquals("one page counted: not finished as it opens", 0, com.bookedos.reader.plugin.libby.LibbyReadActivity.shelfPercent(0f, 1, 1))
        assertEquals(0, com.bookedos.reader.plugin.libby.LibbyReadActivity.shelfPercent(-0.1f, 1, 0))
    }

    // ------------------------------------------------------------------ Add books: File, Folder and the folder's question

    @Test fun aFolderPickedIsAskedAboutFirst() {
        val add = addBooks()
        fun pickNovels(): android.app.Dialog {
            all(add.window.decorView).first { it.contentDescription == "Folder" }.performClick(); idle()
            val asked = shadowOf(add).nextStartedActivityForResult
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, asked.intent.action)
            shadowOf(add).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(tree())); idle()
            return ShadowDialog.getLatestDialog().also { assertTrue(it.isShowing) }
        }
        var d = pickNovels()
        assertTrue(texts(d.window!!.decorView).toString(), "Add the books in “Novels”?" in texts(d.window!!.decorView))
        assertFalse("nothing goes to the shelf before the answer", add.isFinishing)
        tapText(d.window!!.decorView, "Cancel")
        assertFalse("Cancel: this screen stays", add.isFinishing); assertFalse(d.isShowing)

        d = pickNovels()
        val cleans = mutableListOf<UpdateQuality>(); PanelClean.sink = { _, _, q -> cleans += q }
        described(d.window!!.decorView, "Check it for new books").performClick(); idle()
        assertEquals("the switch alone is drawn again, a partial", listOf(UpdateQuality.TEXT), cleans)
        tapText(d.window!!.decorView, "Add books")
        assertTrue(add.isFinishing)
        val r = shadowOf(add).resultIntent
        assertEquals(AddBooksActivity.FOLDER, r.getStringExtra(AddBooksActivity.EXTRA_KIND))
        assertTrue(r.getBooleanExtra(AddBooksActivity.EXTRA_CHECK, false))
        assertEquals("Novels", r.getStringExtra(AddBooksActivity.EXTRA_NAME))
        assertEquals(tree(), r.data)

        // the shelf takes it: checked each time the app opens, by its name, and its books added now
        for (id in listOf("root/a.epub", "root/b.epub", "root/sub/c.epub")) db.addBook(doc(id), "/p/$id", id, "", "epub", 10)
        val s = shelf()
        waitFor("the shelf's own check") { !ShelfImports.running }
        described(s, "Add books").performClick(); idle()
        val started = shadowOf(s).nextStartedActivityForResult
        shadowOf(s).receiveResult(started.intent, Activity.RESULT_OK, r); idle()
        assertEquals(listOf(CheckedFolder(tree().toString(), "Novels")), prefs.checkedFolders)
        waitFor("the folder's import") { !ShelfImports.running }
        assertEquals("Nothing new to add", lastToast())

        // picked again, its switch is on already; left off this time, it is no longer checked
        val again = addBooks()
        all(again.window.decorView).first { it.contentDescription == "Folder" }.performClick(); idle()
        val asked = shadowOf(again).nextStartedActivityForResult
        shadowOf(again).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(tree())); idle()
        val q = ShadowDialog.getLatestDialog()
        described(q.window!!.decorView, "Check it for new books").performClick(); idle()
        tapText(q.window!!.decorView, "Add books")
        assertFalse(shadowOf(again).resultIntent.getBooleanExtra(AddBooksActivity.EXTRA_CHECK, true))
        described(s, "Add books").performClick(); idle()
        shadowOf(s).receiveResult(shadowOf(s).nextStartedActivityForResult.intent, Activity.RESULT_OK, shadowOf(again).resultIntent); idle()
        assertTrue(prefs.checkedFolders.isEmpty())
        waitFor("its import") { !ShelfImports.running }
    }

    /** The folders checked are listed in Local's card; Stop lets one be, its books staying, and the cards move: a clean. */
    @Test fun stopLetsAFolderBe() {
        prefs.checkedFolders = listOf(CheckedFolder(tree().toString(), "Novels"), CheckedFolder(tree("root/sub").toString(), "Series"))
        val add = addBooks()
        assertTrue(texts(add).toString(), "CHECKED EACH TIME THE APP OPENS" in texts(add) && "Novels" in texts(add) && "Series" in texts(add))
        val cleans = mutableListOf<UpdateQuality>(); PanelClean.sink = { _, _, q -> cleans += q }
        described(add, "Stop checking Novels").performClick(); idle()
        assertEquals(listOf(CheckedFolder(tree("root/sub").toString(), "Series")), prefs.checkedFolders)
        assertFalse("Novels" in texts(add))
        assertEquals(listOf(UpdateQuality.CLEAN), cleans)
        described(add, "Stop checking Series").performClick(); idle()
        assertFalse("no folders, no list", "CHECKED EACH TIME THE APP OPENS" in texts(add))
    }

    // ------------------------------------------------------------------ Libby, asked as the app opens

    private val libbyShelf = """{"result":"synchronized",
      "cards":[{"cardId":"111","advantageKey":"lapl","library":{"name":"Los Angeles Public Library"}}],
      "loans":[{"id":"9001","cardId":"111","title":"Pride and Prejudice","firstCreatorName":"Jane Austen","expireDate":"2099-10-07T16:00:00Z","type":{"id":"ebook"},"formats":[{"id":"ebook-overdrive"}]}],
      "holds":[]}"""

    private fun linkLibby(): LibbyStore = LibbyStore(ctx).apply {
        unlink(); enabled = true; slowUntil = 0L
        val b64 = Base64.getUrlEncoder().withoutPadding()
        identity = "x." + b64.encodeToString(JSONObject().put("chip", JSONObject().put("id", "abcd-1")).put("exp", System.currentTimeMillis() / 1000 + 7 * 86_400).toString().toByteArray()) + ".s"
        shelfJson = libbyShelf
        stale()
    }
    /** Libby's shelf as fetched six minutes ago: old enough to be asked for again. */
    private fun stale() { ctx.getSharedPreferences(LibbyStore.FILE, android.content.Context.MODE_PRIVATE).edit().putLong("shelfAt", System.currentTimeMillis() - 6 * 60_000L).commit() }
    private fun syncs() = http.paths().count { it == "GET /chip/sync" }

    /**
     * On the shelf, Libby is asked for its loans and holds as the app opens and when the shelf is in front again, once five
     * minutes old, as it always was, while "Refresh when the app opens" is on; with it off, never by itself.
     */
    @Test fun libbyOnTheShelfIsAskedByItselfOnlyWithItsSwitchOn() {
        val store = linkLibby()
        http.on("GET", "/chip/sync", 200, libbyShelf)
        val a = shelf()
        waitFor("the sync as the app opens") { syncs() == 1 }
        anotherScreenAndBack(a); settle()
        assertEquals("back within five minutes: not asked", 1, syncs())
        http.on("GET", "/chip/sync", 200, libbyShelf)       // each answer the fake has goes once
        stale(); anotherScreenAndBack(a)
        waitFor("back after five minutes: asked") { syncs() == 2 }
        http.on("GET", "/chip/sync", 200, libbyShelf)
        store.refreshOnOpen = false
        stale(); awayAndBack(a); settle()
        stale(); anotherScreenAndBack(a); settle()
        assertEquals("switched off: not asked, opened or back", 2, syncs())
        // on again: asked the next time, once (a request sent late in a step above would show here as one too many)
        store.refreshOnOpen = true; stale(); awayAndBack(a)
        waitFor("on again: asked") { syncs() >= 3 }
        settle()
        assertEquals(3, syncs())
        assertTrue(http.unexpected.toString(), http.unexpected.isEmpty())
        assertTrue(texts(a).toString(), "Pride and Prejudice" in texts(a))
    }

    /** Long enough for a request that was going to go to have gone: the worker's, and its answer drawn. */
    private fun settle() { repeat(20) { Thread.sleep(15); idle() } }

    /** Add books has Libby's switch under Libby, with Libby on the shelf; it is the one in Settings. */
    @Test fun addBooksHasLibbysSwitchWithLibbyOnTheShelf() {
        assertFalse("no Libby: no switch", "Refresh when the app opens" in texts(addBooks()))
        val store = linkLibby()
        http.on("GET", "/chip/sync", 200, libbyShelf)
        val add = addBooks()
        val cleans = mutableListOf<UpdateQuality>(); PanelClean.sink = { _, _, q -> cleans += q }
        described(add, "Refresh when the app opens").performClick(); idle()
        assertFalse(store.refreshOnOpen)
        assertEquals("a partial: nothing moved", listOf(UpdateQuality.TEXT), cleans)
        described(add, "Refresh when the app opens").performClick(); idle()
        assertTrue(store.refreshOnOpen)
        store.enabled = false
        assertFalse("Libby off the shelf: no switch", "Refresh when the app opens" in texts(addBooks()))
    }

    /** A folder tree as the reader's storage provider answers for one: a document's children, each one's name, size and date, and its bytes. */
    class FakeTree : ContentProvider() {
        data class Doc(val name: String, val mime: String, val children: List<String> = emptyList(), val size: Long = 10L, val modified: Long = 0L, val bytes: ByteArray? = null)
        companion object {
            const val AUTH = "fake.tree"
            val docs = java.util.concurrent.ConcurrentHashMap<String, Doc>()
            /** While set, a folder's listing waits for it: a scan held as it starts. */
            @Volatile var gate: java.util.concurrent.CountDownLatch? = null
            fun dir(id: String, name: String, vararg children: String) { docs[id] = Doc(name, Document.MIME_TYPE_DIR, children.toList()) }
            fun file(id: String, name: String, bytes: ByteArray? = null) { docs[id] = Doc(name, "application/epub+zip", size = bytes?.size?.toLong() ?: 10L, bytes = bytes) }
        }
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
            val cols = projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            val c = MatrixCursor(cols)
            fun row(id: String) {
                val d = docs[id] ?: return
                c.addRow(cols.map { when (it) {
                    Document.COLUMN_DOCUMENT_ID -> id; Document.COLUMN_DISPLAY_NAME, OpenableColumns.DISPLAY_NAME -> d.name; Document.COLUMN_MIME_TYPE -> d.mime
                    OpenableColumns.SIZE -> d.size; Document.COLUMN_LAST_MODIFIED -> d.modified; else -> null
                } }.toTypedArray())
            }
            val seg = uri.pathSegments
            if (seg.lastOrNull() == "children") { gate?.await(5, java.util.concurrent.TimeUnit.SECONDS); docs[seg[seg.size - 2]]?.children?.forEach { row(it) } } else row(seg.last())
            return c
        }
        override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor? {
            val d = docs[uri.pathSegments.last()] ?: throw java.io.FileNotFoundException(uri.toString())
            val f = java.io.File.createTempFile("fake", ".bin").apply { writeBytes(d.bytes ?: ByteArray(d.size.toInt())); deleteOnExit() }
            return android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        /** DocumentsContract.deleteDocument: the document goes, and out of its folder's listing. */
        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
            if (method == "android:deleteDocument") {
                val u = extras?.getParcelable("uri", Uri::class.java) ?: return null
                val id = DocumentsContract.getDocumentId(u)
                if (u.pathSegments.firstOrNull() == "tree") {
                    val tree = DocumentsContract.getTreeDocumentId(u)
                    if (!under(tree, id)) throw SecurityException("$id is not under $tree")
                }
                docs.remove(id) ?: throw java.io.FileNotFoundException(id)
                for ((k, d) in docs) if (id in d.children) docs[k] = d.copy(children = d.children - id)
            }
            return null
        }
        private fun under(tree: String, id: String): Boolean = docs[tree]?.children?.any { it == id || under(it, id) } == true
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }
}
