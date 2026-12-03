// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import com.bookedos.feeds.sync.Fetcher
import java.io.File
import java.security.MessageDigest

/**
 * Article pictures, downloaded once and kept for the panel (the Feeds design, finding 8):
 * decoded at no more than [LONG_SIDE] px on the long side, turned grey (the panel shows 16 greys; a colour picture only
 * costs memory), saved as PNG in the app's no-backup files. The page layout scales them to the page itself; dithering
 * to the panel's levels is left to the display path, so a picture is never dithered at one size and scaled to another.
 * Each picture records which articles use it (image_refs) and when it was last shown, for the cache budget.
 */
class Pictures(ctx: Context, private val store: Store, private val net: Fetcher) {
    private val dir = File(ctx.noBackupFilesDir, "pictures").apply { mkdirs() }

    /** The stored bytes for [url], or null when it is not downloaded (it is not fetched here: pages must not wait). Its
     *  last-shown time is noted off the calling thread (pages and lists call this while drawing). */
    fun cached(url: String): ByteArray? {
        val f = File(dir, name(url))
        if (!f.exists()) return null
        touch(url)
        return try { f.readBytes() } catch (_: Exception) { null }
    }

    /** A small picture for a list row: decoded at about [px] on its short side, kept in memory. */
    fun thumb(url: String, px: Int): android.graphics.Bitmap? {
        val key = "$url@$px"
        thumbs.get(key)?.let { return it }
        val f = File(dir, name(url)); if (!f.exists()) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1; while (minOf(o.outWidth, o.outHeight) / (s * 2) >= px) s *= 2
        val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        touch(url)
        thumbs.put(key, b)
        return b
    }

    private fun touch(url: String) = IO.execute {
        try { store.db.execSQL("UPDATE images SET used = ? WHERE url = ?", arrayOf<Any>(System.currentTimeMillis(), url)) } catch (_: Exception) {}
    }

    /** Downloads [url] for [articleId] when it is missing. False when it could not be had. */
    fun fetch(url: String, articleId: Long): Boolean {
        if (!url.startsWith("http")) return false
        val f = File(dir, name(url))
        if (!f.exists()) {
            failed[url]?.let { if (System.currentTimeMillis() - it < 30 * 60_000L) return false }
            val a = try { net.get(url, "", "") } catch (_: Exception) { failed[url] = System.currentTimeMillis(); return false }
            val bmp = decode(a.bytes) ?: run { failed[url] = System.currentTimeMillis(); return false }
            val grey = grey(bmp); bmp.recycle()
            // written beside and renamed: a picture cut off by a crash never looks downloaded
            val tmp = File(dir, f.name + ".part")
            tmp.outputStream().use { grey.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!tmp.renameTo(f)) { tmp.delete(); grey.recycle(); return false }
            store.db.insertWithOnConflict("images", null, ContentValues().apply {
                put("url", url); put("file", f.name); put("bytes", f.length()); put("width", grey.width); put("height", grey.height)
                put("fetched", System.currentTimeMillis()); put("used", System.currentTimeMillis())
            }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
            grey.recycle()
        }
        store.db.insertWithOnConflict("image_refs", null, ContentValues().apply { put("url", url); put("article_id", articleId) },
            android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
        return true
    }

    /**
     * Keeps the pictures under [budgetBytes]: pictures no article refers to go first, then the least recently shown,
     * never one used by a starred or saved article or by a kept Edition.
     */
    fun evict(budgetBytes: Long) {
        store.db.execSQL("DELETE FROM images WHERE url NOT IN (SELECT url FROM image_refs)")
        File(dir, ".").listFiles()?.let { files ->
            val known = store.db.rawQuery("SELECT file FROM images", null).all { it.getString(0) }.toHashSet()
            files.filter { it.isFile && it.name !in known }.forEach { it.delete() }
        }
        var total = store.db.rawQuery("SELECT COALESCE(SUM(bytes), 0) FROM images", null).use { it.moveToFirst(); it.getLong(0) }
        if (total <= budgetBytes) return
        val victims = store.db.rawQuery("""SELECT i.url, i.file, i.bytes FROM images i WHERE i.url NOT IN (
                SELECT r.url FROM image_refs r JOIN articles a ON a.id = r.article_id JOIN feeds f ON f.id = a.feed_id
                WHERE a.starred = 1 OR f.kind = 'saved' OR a.id IN (SELECT article_id FROM edition_items))
            ORDER BY i.used""", null).all { Triple(it.getString(0), it.getString(1), it.getLong(2)) }
        for ((url, file, bytes) in victims) {
            if (total <= budgetBytes) break
            File(dir, file).delete(); store.db.delete("images", "url = ?", arrayOf(url)); total -= bytes
        }
    }

    companion object {
        const val LONG_SIDE = 1600
        private val IO = java.util.concurrent.Executors.newSingleThreadExecutor()
        private val failed = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private val thumbs = android.util.LruCache<String, Bitmap>(48)

        fun name(url: String): String = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) } + ".png"

        fun decode(bytes: ByteArray): Bitmap? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) return null
            if (o.outWidth <= 2 && o.outHeight <= 2) return null     // a tracking pixel
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= LONG_SIDE) sample *= 2
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val long = maxOf(b.width, b.height)
            if (long <= LONG_SIDE) return b
            val s = LONG_SIDE.toFloat() / long
            return Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true).also { if (it !== b) b.recycle() }
        }

        /** Luminance grey, on white where the picture was transparent. */
        fun grey(src: Bitmap): Bitmap {
            val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            val c = Canvas(out); c.drawColor(0xFFFFFFFF.toInt())
            c.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) })
            return out
        }
    }
}
