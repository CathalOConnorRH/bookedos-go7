// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.bookedos.reader.epd.EpdBridgeBackend
import com.bookedos.reader.epd.UpdateQuality

/**
 * The page's own picture for a panel request, drawn and posted off the main thread (2026-10-16). The main thread hands
 * over the view as values ([PageView.picture]) and the request; this thread draws them into a bitmap of the view's size,
 * writes it to the daemon's page file and posts the request, the dark clean asked alongside first. Drawn on the main
 * thread before the frame, the picture cost that frame 40 to 60 ms (the page bitmap through the dark colour filter in
 * software) and the file another 10 (measured 2026-10-16); the view itself is never touched here.
 *
 * One picture at a time, the newest only: a request made while the last picture is still being drawn replaces the one
 * waiting, and the daemon paints the file it finds when it reads a request. A page bitmap handed over is pinned until
 * its picture is done: the main thread's [release] of a bitmap leaving the page cache recycles it after.
 */
internal class PagePictures(private val backend: EpdBridgeBackend?) {
    private class Job(val pic: PageView.Picture, val rect: Rect, val quality: UpdateQuality, val darkClean: Rect?)

    /** false without the daemon's backend: the caller posts its request as before */
    val available: Boolean get() = backend != null
    private val thread = HandlerThread("page-picture").apply { start() }
    private val handler = Handler(thread.looper)
    private val paints = PageView.Paints(false) to PageView.Paints(true)
    private var shot: Bitmap? = null
    private val lock = Any()
    private var pending: Job? = null
    /** pinned page bitmaps (how many jobs hold each) and those the main thread let go of meanwhile */
    private val pinned = HashMap<Bitmap, Int>()
    private val deferred = HashSet<Bitmap>()

    /** Main thread: [pic] drawn as the picture of [rect], posted at [quality] once drawn; [darkClean] is asked first. */
    fun post(pic: PageView.Picture, rect: Rect, quality: UpdateQuality, darkClean: Rect?) {
        val job = Job(pic, rect, quality, darkClean)
        synchronized(lock) {
            pending?.let { unpin(it.pic.bitmap) }
            pending = job
            pic.bitmap?.let { pinned[it] = (pinned[it] ?: 0) + 1 }
        }
        handler.removeCallbacksAndMessages(null)
        handler.post {
            val j = synchronized(lock) { pending.also { pending = null } } ?: return@post
            try { run(j) } finally { synchronized(lock) { unpin(j.pic.bitmap) } }
        }
    }

    /** Main thread, for a page bitmap leaving the cache: recycled now, or once the picture drawing it is done. */
    fun release(bm: Bitmap) {
        synchronized(lock) { if ((pinned[bm] ?: 0) > 0) { deferred.add(bm); return } }
        bm.recycle()
    }

    private fun unpin(bm: Bitmap?) {
        bm ?: return
        val n = (pinned[bm] ?: return) - 1
        if (n > 0) { pinned[bm] = n; return }
        pinned.remove(bm)
        if (deferred.remove(bm)) bm.recycle()
    }

    private fun run(j: Job) {
        val b = backend ?: return
        val t0 = SystemClock.elapsedRealtimeNanos()
        val p = j.pic
        val bm = shot?.takeIf { !it.isRecycled && it.width == p.width && it.height == p.height }
            ?: Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888).also { shot?.recycle(); shot = it }
        val drawn = try { PageView.draw(Canvas(bm), p, if (p.dark) paints.second else paints.first); true } catch (e: Exception) { Log.w(TAG, "page picture not drawn: $e"); false }
        val t1 = SystemClock.elapsedRealtimeNanos()
        if (j.darkClean != null) b.requestUpdate(j.darkClean, UpdateQuality.CLEAN)
        val posted = if (drawn) b.requestUpdate(j.rect, j.quality, bm) else b.requestUpdate(j.rect, j.quality)
        Log.i(TAG, "page picture: drawn in ${(t1 - t0) / 1000} us, ${j.quality.name}${if (j.darkClean != null) " with its clean" else ""} posted in ${(SystemClock.elapsedRealtimeNanos() - t1) / 1000} us: $posted")
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        synchronized(lock) { pending = null }
    }

    companion object { private const val TAG = "Reader/picture" }
}
