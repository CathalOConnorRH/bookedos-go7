// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.data

import android.content.ContentValues
import androidx.test.core.app.ApplicationProvider
import com.bookedos.feeds.core.ParsedFeed
import com.bookedos.feeds.core.ParsedItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The picture budget: unreferenced pictures go first, then the least recently shown; a starred article's never. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PicturesTest {
    @Test fun evictionKeepsStarredAndRecent() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = Store(Db.memory(ctx).writableDatabase)
        val f = store.addFeed("https://f.test/feed", "F", now = 1)
        store.ingest(f, ParsedFeed("F", "", "", "", "", List(3) { ParsedItem("a$it", "", "", "T$it", "", 1L, null, "", "<p>x</p>", "", emptyList(), emptyList()) }, "rss"), "", "", 1, { it }, { it }, { false })
        val ids = store.ids(Scope.All, false, false, 2)
        val pics = Pictures(ctx, store) { _, _, _ -> throw java.io.IOException("offline") }
        val dir = File(ctx.noBackupFilesDir, "pictures")
        fun put(url: String, article: Long?, used: Long) {
            File(dir, Pictures.name(url)).writeBytes(ByteArray(1000))
            store.db.insert("images", null, ContentValues().apply { put("url", url); put("file", Pictures.name(url)); put("bytes", 1000); put("width", 1); put("height", 1); put("fetched", used); put("used", used) })
            if (article != null) store.db.insert("image_refs", null, ContentValues().apply { put("url", url); put("article_id", article) })
        }
        put("https/old", ids[0], 1); put("https/starred", ids[1], 2); put("https/new", ids[2], 3); put("https/orphan", null, 4)
        store.setStarred(ids[1], true, 5)
        pics.evict(2000)
        val left = store.db.rawQuery("SELECT url FROM images", null).all { it.getString(0) }.toSet()
        assertEquals(setOf("https/starred", "https/new"), left)
        assertFalse(File(dir, Pictures.name("https/old")).exists())
        assertTrue(File(dir, Pictures.name("https/starred")).exists())
    }
}
