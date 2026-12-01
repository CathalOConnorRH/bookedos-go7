// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.bookedos.reader.data.Grants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Delete on the shelf reaches the file behind a document of Android's own providers: the external storage provider
 * names it in its id, the Downloads and media providers name a media store row that names the path. With All files
 * access the file is deleted by that path; without it the document's own grant is tried, and nothing else.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GrantsTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val cr get() = ctx.contentResolver

    /**
     * A stand-in media store: row 61 names a file, row 62 names nothing. Asked for a delete request (Android's consent),
     * it notes the rows asked for and refuses, as the media store refuses a row that is not a picture, a video or a sound.
     */
    class FakeMedia : ContentProvider() {
        companion object { var path61 = ""; val asked = java.util.concurrent.CopyOnWriteArrayList<Uri>() }
        override fun onCreate() = true
        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
            if (method != "create_delete_request") return null
            val clip = extras?.getParcelable("clip_data", android.content.ClipData::class.java)
            for (i in 0 until (clip?.itemCount ?: 0)) asked.add(clip!!.getItemAt(i).uri)
            throw IllegalArgumentException("All requested items must be Media items")
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
            val c = MatrixCursor(arrayOf(MediaStore.MediaColumns.DATA))
            when (uri.lastPathSegment) { "61" -> c.addRow(arrayOf(path61)); "62" -> c.addRow(arrayOf<Any?>(null)) }
            return c
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    /**
     * A stand-in Downloads provider: it names its documents while a grant reaches them ([name] set), and deletes none
     * (no grant). Without a provider for the authority a query answers nothing, as a provider without a grant does.
     */
    class FakeDownloads : ContentProvider() {
        companion object { @Volatile var name: String? = null }
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
            val n = name ?: throw SecurityException("no grant for $uri")
            return MatrixCursor(arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(n)) }
        }
        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? = throw SecurityException("no grant")
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    @Before fun setUp() {
        Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
        Robolectric.setupContentProvider(FakeDownloads::class.java, DOWNLOADS)
        FakeDownloads.name = null
    }

    /** A file of [n] bytes, as a book's would be. */
    private fun file(n: Int, suffix: String = ".epub") = File.createTempFile("grants", suffix).apply { writeBytes(ByteArray(n)) }

    private fun doc(authority: String, id: String) = DocumentsContract.buildDocumentUri(authority, id)
    private val DOWNLOADS = "com.android.providers.downloads.documents"
    private val MEDIA_DOCS = "com.android.providers.media.documents"

    @Test fun theExternalStorageProviderNamesTheFileInItsId() {
        val primary = Grants.pathOf(cr, doc("com.android.externalstorage.documents", "primary:Books/Life of Pi.epub"))
        assertEquals(File(Environment.getExternalStorageDirectory(), "Books/Life of Pi.epub"), primary)
        assertEquals(File("/storage/1234-ABCD/x.epub"), Grants.pathOf(cr, doc("com.android.externalstorage.documents", "1234-ABCD:x.epub")))
        assertNull("a volume root is no file", Grants.pathOf(cr, doc("com.android.externalstorage.documents", "primary:")))
    }

    @Test fun theDownloadsAndMediaProvidersNameAMediaStoreRow() {
        val f = File.createTempFile("grants", ".epub"); FakeMedia.path61 = f.absolutePath
        try {
            val dl = doc("com.android.providers.downloads.documents", "msf:61")
            assertEquals(f, Grants.pathOf(cr, dl))
            assertEquals(f, Grants.pathOf(cr, doc("com.android.providers.media.documents", "document:61")))
            assertEquals(File("/storage/emulated/0/Download/a.epub"), Grants.pathOf(cr, doc("com.android.providers.downloads.documents", "raw:/storage/emulated/0/Download/a.epub")))
            assertNull("a row with no path", Grants.pathOf(cr, doc("com.android.providers.media.documents", "document:62")))
            assertNull("another provider says nothing", Grants.pathOf(cr, doc("other.provider", "61")))
            assertEquals("content://media/external/file/61", Grants.mediaUri(dl).toString())
            assertNull(Grants.mediaUri(doc("other.provider", "61")))
            assertNull(Grants.mediaUri(doc("com.android.providers.downloads.documents", "raw:/x")))
        } finally { f.delete() }
    }

    @Test fun withAllFilesAccessTheFileIsDeletedByItsPathWithoutItNothingIs() {
        val f = file(1234); FakeMedia.path61 = f.absolutePath
        val dl = doc("com.android.providers.downloads.documents", "msf:61")
        try {
            assertFalse("no access, no grant: nothing deleted", Grants.delete(cr, dl, 1234) { false })
            assertTrue(f.exists())
            assertTrue(Grants.delete(cr, dl, 1234) { true })
            assertFalse(f.exists())
            // R1: it used to count as deleted, and a path that names nothing is how the wrong row's file passed for the book's
            assertFalse("a path with nothing at it is not taken for the book's file gone", Grants.delete(cr, dl, 1234) { true })
            assertEquals(File("/x/y.epub"), Grants.pathOf(cr, Uri.parse("file:///x/y.epub")))
            assertNull(Grants.pathOf(cr, Uri.parse("https://example.com/a.epub")))
        } finally { f.delete() }
    }

    /**
     * R1: a Downloads document whose id is a bare number is an entry of Android's download list, not a media store row,
     * and names no file. It was read as media store row 61: that row's file, some other file, was deleted with All files
     * access, and when the row named a file that was not there the delete counted as done and the book's file stayed.
     * The media provider's rows are its image, video, audio and document ids, not its folders, albums or artists.
     */
    @Test fun aDownloadListEntryNamesNoMediaStoreRow() {
        val other = file(10, ".pdf"); FakeMedia.path61 = other.absolutePath
        val entry = doc(DOWNLOADS, "61")
        try {
            assertNull("not a media store row", Grants.mediaUri(entry))
            assertNull("so no file", Grants.pathOf(cr, entry))
            assertFalse(Grants.delete(cr, entry, 10) { true })
            assertTrue("the file row 61 names is left alone", other.exists())
            FakeMedia.path61 = "/storage/emulated/0/Download/not-there.epub"
            assertFalse("and a file that is not there is not taken for the book's", Grants.delete(cr, entry, 10) { true })
            assertEquals("content://media/external/file/61", Grants.mediaUri(doc(MEDIA_DOCS, "image:61")).toString())
            for (id in listOf("images_bucket:61", "album:61", "artist:61", "61", "msf:61")) assertNull(id, Grants.mediaUri(doc(MEDIA_DOCS, id)))
            assertNull("a folder of the Downloads provider", Grants.mediaUri(doc(DOWNLOADS, "msd:61")))
        } finally { other.delete() }
    }

    /**
     * R1: a file found by a document's id is deleted by its path only when it is the book's: of the book's size, or named
     * as the document's provider still names it. Any other file there (a row that names something else now) is left, and
     * so is a path with nothing at it: that says nothing sure about the book's own file (a card not in, a row out of date).
     */
    @Test fun aFileIsDeletedByItsPathOnlyWhenItIsTheBooks() {
        val f = file(1234); FakeMedia.path61 = f.absolutePath
        val dl = doc(DOWNLOADS, "msf:61")
        try {
            assertFalse("another size and no name to go by", Grants.delete(cr, dl, 999) { true })
            assertTrue(f.exists())
            FakeDownloads.name = "another name.epub"
            assertFalse("named otherwise by its provider", Grants.delete(cr, dl, 999) { true })
            assertTrue(f.exists())
            FakeDownloads.name = f.name
            assertTrue("named as its provider names the document", Grants.delete(cr, dl, 999) { true })
            assertFalse(f.exists())
            val g = file(1234); FakeMedia.path61 = g.absolutePath; FakeDownloads.name = null
            assertTrue("or of the book's size", Grants.delete(cr, dl, 1234) { true })
            assertFalse(g.exists())
        } finally { f.delete() }
    }
}
