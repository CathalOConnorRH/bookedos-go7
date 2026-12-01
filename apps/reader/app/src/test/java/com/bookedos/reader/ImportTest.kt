// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Importer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.Charset

/**
 * Bringing books in: plain text in the encoding it was saved in, and one book on the shelf however many ways the same
 * file is reached (the picker, a folder, a folder inside that one, another provider, a catalog). Everything here is
 * decided before a file would be opened.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImportTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var db: Db
    private lateinit var importer: Importer

    private val auth = "com.android.externalstorage.documents"
    private val picked = Uri.parse("content://$auth/document/primary%3ABooks%2FLife%20of%20Pi.epub")
    private fun inFolder(folderId: String) = DocumentsContract.buildDocumentUriUsingTree(DocumentsContract.buildTreeDocumentUri(auth, folderId), "primary:Books/Life of Pi.epub")

    @Before fun setUp() {
        db = Db(ctx)
        listOf("books", "highlights", "bookmarks", "collections", "collection_books", "plugin_books").forEach { db.writableDatabase.execSQL("DELETE FROM $it") }
        importer = Importer(ctx, db)
    }

    // ------------------------------------------------------------------ text

    @Test fun textSavedAsWindowsOrLatin1KeepsItsLetters() {
        val words = "Caf\u00e9, \u2018curly\u2019 quotes \u2013 and na\u00efve"
        // readText() never threw on these bytes, so its Latin-1 fallback never ran: every one of these came in as \ufffd
        assertEquals(words, Importer.decodeText(words.toByteArray(Charset.forName("windows-1252"))))
        assertEquals("\u00c5ngstr\u00f6m \u00fcber", Importer.decodeText("\u00c5ngstr\u00f6m \u00fcber".toByteArray(Charsets.ISO_8859_1)))
        assertFalse(Importer.decodeText(words.toByteArray(Charset.forName("windows-1252"))).contains('\ufffd'))
    }

    @Test fun utf8AndUtf16ReadAsTheyAre() {
        val words = "Caf\u00e9 \u2013 \u0416\u0438\u0437\u043d\u044c, \u4e66"
        assertEquals("valid UTF-8 is never taken for Windows-1252", words, Importer.decodeText(words.toByteArray(Charsets.UTF_8)))
        assertEquals("the UTF-8 mark is not text", words, Importer.decodeText(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + words.toByteArray(Charsets.UTF_8)))
        // Notepad's "Unicode" (UTF-16 with its mark), both byte orders
        assertEquals(words, Importer.decodeText(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + words.toByteArray(Charsets.UTF_16LE)))
        assertEquals(words, Importer.decodeText(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + words.toByteArray(Charsets.UTF_16BE)))
        // and without one: every other byte zero
        val plain = "Chapter One\r\n\r\nIt was a dark and stormy night."
        assertEquals(plain, Importer.decodeText(plain.toByteArray(Charsets.UTF_16LE)))
        assertEquals(plain, Importer.decodeText(plain.toByteArray(Charsets.UTF_16BE)))
        assertEquals("", Importer.decodeText(ByteArray(0)))
    }

    /**
     * A text file is named on the shelf by its own name. It was named by the import's temporary file
     * ("import-14596974432503"): the page made from the text carried that name as its title, and the title a book
     * carries wins over its file's name (seen on the device, 2026-10-01, on every text file imported).
     */
    @Test fun aTextFileIsNamedByItsOwnName() {
        val f = File(ctx.cacheDir, "The_Long_Night.txt").apply { writeText("Chapter One\n\nIt was a dark and stormy night.\n\nThe end.") }
        val r = importer.importFile(f)
        assertTrue("$r", r is Importer.Result.Added)
        assertEquals("The Long Night", (r as Importer.Result.Added).title)
        val book = db.book(r.id)!!
        assertEquals("The Long Night", book.title)
        assertEquals("txt", book.format)
        assertFalse("the temporary name is nowhere in the book", File(book.path).readText().contains("import-"))
    }

    private val cp1252 = Charset.forName("windows-1252")

    // One stray Windows-1252 byte in a UTF-8 file sent the whole file to Windows-1252: every correct curly quote and
    // dash in the book came out as mojibake, and only that one byte had been wrong.
    @Test fun oneStrayByteInUtf8LeavesTheRestAsItIs() {
        val head = "\u201cIt\u2019s late,\u201d she said.\n\n"
        val bytes = head.toByteArray(Charsets.UTF_8) + "don".toByteArray() + byteArrayOf(0x92.toByte()) + "t".toByteArray()
        assertEquals("the stray is read as the Windows-1252 apostrophe it was", head + "don\u2019t", Importer.decodeText(bytes))
        // a passage pasted from Notepad into a UTF-8 book: both come out right
        val book = "Caf\u00e9 \u2013 \u201cJ\u2019arrive\u201d, dit-elle. ".repeat(5)
        val pasted = "Na\u00efve \u2018quotes\u2019 \u2013 pasted in."
        assertEquals(book + pasted, Importer.decodeText(book.toByteArray(Charsets.UTF_8) + pasted.toByteArray(cp1252)))
    }

    // A file that stopped short, its last character cut: the decoder calls an incomplete end malformed, and the whole
    // book went to Windows-1252.
    @Test fun utf8CutOffInItsLastCharacterKeepsTheRest() {
        val words = "Caf\u00e9 \u2013 \u201cthe end\u201d"
        val full = words.toByteArray(Charsets.UTF_8)
        // the closing quote is three bytes: cut after two of them, and after one
        for (drop in 1..2) assertEquals(words.dropLast(1) + "\uFFFD", Importer.decodeText(full.copyOf(full.size - drop)))
    }

    @Test fun windows1252WithAnAccidentalUtf8CharacterStaysWindows1252() {
        // an e acute, a no-break space and a closing guillemet are, by accident, one whole UTF-8 character (E9 A0 BB)
        val words = "\u00ab Allons, r\u00e9pondit-elle, c\u2019est d\u00e9cid\u00e9\u00a0\u00bb. Il \u00e9tait tr\u00e8s tard, et la fen\u00eatre \u00e9tait ouverte."
        assertEquals(words, Importer.decodeText(words.toByteArray(cp1252)))
        // and a last letter that looks like the start of a UTF-8 character, in a file with none
        assertEquals("Un caf\u00e9", Importer.decodeText("Un caf\u00e9".toByteArray(cp1252)))
    }

    // ------------------------------------------------------------------ one book, however it is reached

    @Test fun aFolderAndThePickerNameTheSameFileAlike() {
        assertEquals(picked, Importer.canonical(inFolder("primary:Books")))
        assertEquals("a folder around that one", picked, Importer.canonical(inFolder("primary:")))
        assertEquals(picked, Importer.canonical(picked))
        // anything else is its own name
        val file = Uri.fromFile(File("/sdcard/Books/a.epub"))
        assertEquals(file, Importer.canonical(file))
        val other = Uri.parse("content://com.fileexplorer.provider/root/Books/a.epub")
        assertEquals(other, Importer.canonical(other))
    }

    @Test fun aBookPickedIsNotAddedAgainFromAFolder() {
        val id = db.addBook(picked.toString(), "/p/1.epub", "Life of Pi", "", "epub", 10)
        for (u in listOf(inFolder("primary:Books"), inFolder("primary:"))) {
            val r = importer.importUri(u)
            assertTrue("$u: ${r.javaClass.simpleName}", r is Importer.Result.Exists && r.id == id)
        }
        assertEquals(1, db.books().size)
    }

    @Test fun aBookFromAFolderBeforeThisIsNotAddedAgainFromThePickerOrAnotherFolder() {
        // saved in the folder's form, as every folder import was until now
        val id = db.addBook(inFolder("primary:Books").toString(), "/p/1.epub", "Life of Pi", "", "epub", 10)
        for (u in listOf(picked, inFolder("primary:"), inFolder("primary:Books"))) {
            val r = importer.importUri(u)
            assertTrue("$u: ${r.javaClass.simpleName}", r is Importer.Result.Exists && r.id == id)
        }
        // a name that only differs in case is another file (SQL's LIKE ignores case; the match itself does not): it is
        // read, not taken for the book on the shelf (here it cannot be read, so it goes no further than that)
        val near = Uri.parse("content://$auth/document/primary%3ABooks%2FLIFE%20OF%20PI.epub")
        org.robolectric.Shadows.shadowOf(ctx.contentResolver).registerInputStream(near, object : java.io.InputStream() { override fun read(): Int = throw java.io.IOException("unreadable") })
        val r = importer.importUri(near)
        assertTrue(r.javaClass.simpleName, r is Importer.Result.Failed)
    }

    @Test fun theSameBytesReachedAnotherWayAreNotAddedAgain() {
        val bytes = ByteArray(40_000) { (it * 31 % 251).toByte() }
        val kept = File(ctx.filesDir, "books/77.epub").apply { parentFile?.mkdirs(); writeBytes(bytes) }
        // brought in from Downloads, whose provider has ids of its own
        val id = db.addBook("content://com.android.providers.downloads.documents/document/msf%3A12", kept.path, "Emma", "", "epub", bytes.size.toLong())
        val again = File(ctx.cacheDir, "opds-1-Emma.epub").apply { writeBytes(bytes) }
        val r = importer.importFile(again, displayName = "Emma.epub", sourceUri = "https://www.gutenberg.org/ebooks/158.epub3.images")
        assertTrue(r.javaClass.simpleName, r is Importer.Result.Exists && r.id == id)
        assertEquals("nothing copied in for it", listOf("77.epub"), File(ctx.filesDir, "books").list()!!.sorted())
    }

    @Test fun aDownloadIsMovedInNotWrittenTwice() {
        val bytes = ByteArray(10_000) { it.toByte() }
        val download = File(ctx.cacheDir, "opds-2-Book.epub").apply { writeBytes(bytes) }
        val dest = File(ctx.filesDir, "books/import-1.epub")
        importer.takeIn(download, dest, move = true)
        assertFalse("taken, not copied", download.exists())
        assertArrayEquals(bytes, dest.readBytes())
        // a file the app does not own (a path another app handed over) is copied, and left where it was
        val theirs = File(ctx.cacheDir, "theirs.epub").apply { writeBytes(bytes) }
        val dest2 = File(ctx.filesDir, "books/import-2.epub")
        importer.takeIn(theirs, dest2, move = false)
        assertTrue(theirs.exists()); assertArrayEquals(bytes, dest2.readBytes())
    }

    // The shelf sweeps up temp copies each time it is built, and Dark App builds it again while an import runs: the copy
    // being written was deleted from under the import, and that book did not come in.
    @Test fun aSweepLeavesTheCopyAnImportIsWriting() {
        val books = File(ctx.filesDir, "books")
        val stale = File(books, "import-1.epub").apply { parentFile?.mkdirs(); writeText("left by a process that died") }
        val release = java.util.concurrent.CountDownLatch(1)
        val slow = Uri.parse("content://test.slow/one.epub")
        org.robolectric.Shadows.shadowOf(ctx.contentResolver).registerInputStream(slow, object : java.io.InputStream() {
            var sent = false
            override fun read(): Int = throw java.io.IOException("unreadable")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!sent) { sent = true; b[off] = 1; return 1 }
                release.await(); throw java.io.IOException("unreadable")
            }
        })
        var result: Importer.Result? = null
        val t = Thread { result = importer.importUri(slow) }.apply { start() }
        fun copies() = books.listFiles()!!.filter { it.name.startsWith("import-") && it != stale }
        val end = System.currentTimeMillis() + 5000
        while (copies().isEmpty() && System.currentTimeMillis() < end) Thread.sleep(5)
        val copy = copies().single()
        Importer(ctx, db).sweep()                    // the shelf built again, as the import runs
        assertFalse("what a dead process left is swept", stale.exists())
        assertTrue("the copy being written is left alone", copy.exists())
        release.countDown(); t.join(5000)
        assertTrue(result is Importer.Result.Failed)
        assertFalse("and it goes with the import that failed", copy.exists())
    }
}
