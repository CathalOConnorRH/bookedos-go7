// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.bookedos.files.core.FilesException
import com.bookedos.files.core.SafeZipReader
import com.bookedos.files.data.Entry
import com.bookedos.files.data.Kind
import com.bookedos.files.data.Ref
import com.bookedos.files.data.Volumes
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

/** A sheet whose content turns pages with the page keys. */
interface Pageable { fun pageKey(dir: Int) }

/**
 * Looking at a file without leaving BookedFiles. Text: UTF-8, up to 2 MiB, laid out once and shown a page at a time.
 * Pictures: the size is read first and the picture decoded at a step that keeps it under 8 million pixels, then shown
 * in grey on the paper, fitted, with stepped zoom (no pinch, no fling). Anything malformed says so in words.
 */
class PreviewSheet(private val host: FilesActivity, private val e: Entry) :
    Sheet(host, e.name, onClose = { host.closeSheet() }), Pageable {

    private val area = FrameLayout(host)
    private var pager: TextPager? = null
    private var image: ZoomImage? = null

    init {
        if (e.ref !is Ref.InZip) {
            headerButton(Design.iconButton(host, Design.Icon.OPEN, "Open with") { host.closeSheet(); Opener.view(host, e, chooser = true) })
            headerButton(Design.iconButton(host, Design.Icon.SHARE, "Share") { Opener.share(host, listOf(e)) })
        }
        body.addView(area, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        message("Opening")
        if (e.kind == Kind.IMAGE) loadImage() else loadText()
    }

    private fun message(s: String) {
        area.removeAllViews()
        area.addView(Design.para(host, s, 18f, 500), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun open(): InputStream = when (val r = e.ref) {
        is Ref.Local -> Files.newInputStream(Volumes.policy(host).check(Paths.get(r.path)), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
        is Ref.Saf -> host.saf.open(Uri.parse(r.tree), r.doc)
        is Ref.InZip -> {
            // read whole (bounded) while the archive is open
            SafeZipReader(Paths.get(r.zip)).use { z ->
                val item = z.entries.firstOrNull { it.name == r.inner } ?: throw FilesException("Not found")
                if (item.size > MAX_ZIP_ITEM) throw FilesException("Too large to preview")
                z.open(item).use { it.readBytes() }.inputStream()
            }
        }
    }

    // ------------------------------------------------------------------ text

    private fun loadText() {
        host.load({
            val bytes = open().use { s ->
                val out = ByteArrayOutputStream(); val buf = ByteArray(64 * 1024); var n = 0
                while (true) { val r = s.read(buf); if (r < 0) break; n += r; if (n > MAX_TEXT) throw FilesException("Over 2 MB: too large to preview"); out.write(buf, 0, r) }
                out.toByteArray()
            }
            try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: Exception) { throw FilesException("Not UTF-8 text") }
        }) { r ->
            r.onFailure { message(host.words(it)) }
            r.onSuccess { text ->
                if (text.isEmpty()) { message("This file is empty"); return@onSuccess }
                val p = TextPager(host, text) { refreshFoot() }
                pager = p
                area.removeAllViews(); area.addView(p, Design.fill())
                refreshFoot()
            }
        }
    }

    private fun refreshFoot() {
        val p = pager ?: return
        footer(
            Design.pill(host, "Previous", false, Design.Icon.PREV, enabled = p.page > 0, heightDp = 44f) { p.go(-1); refreshFoot() },
            Design.text(host, if (p.pages == 0) "" else "${p.page + 1} of ${p.pages}", 16f, 500).apply {
                gravity = android.view.Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.8f)
            },
            Design.pill(host, "Next", false, Design.Icon.NEXT, enabled = p.page < p.pages - 1, heightDp = 44f) { p.go(1); refreshFoot() })
    }

    // ------------------------------------------------------------------ pictures

    private fun loadImage() {
        host.load({
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open().use { BitmapFactory.decodeStream(it, null, o) }
            val w = o.outWidth; val h = o.outHeight
            if (w <= 0 || h <= 0) throw FilesException("Can't open this picture")
            var sample = 1
            while ((w.toLong() / sample) * (h.toLong() / sample) > MAX_PIXELS || maxOf(w, h) / sample > MAX_SIDE) sample *= 2
            val d = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val b = open().use { BitmapFactory.decodeStream(it, null, d) } ?: throw FilesException("Can't open this picture")
            Triple(b, w, h)
        }) { r ->
            r.onFailure { message(host.words(it)) }
            r.onSuccess { (b, w, h) ->
                val z = ZoomImage(host, b)
                image = z
                area.removeAllViews(); area.addView(z, Design.fill())
                z.contentDescription = "Picture, $w by $h"
                imageFoot()
            }
        }
    }

    private fun imageFoot() {
        val z = image ?: return
        footer(
            Design.pill(host, "Smaller", false, Design.Icon.ZOOM_OUT, enabled = z.step > 0) { z.zoom(-1); imageFoot() },
            Design.pill(host, "Fit", z.step == 0) { z.zoom(-z.step); imageFoot() },
            Design.pill(host, "Larger", false, Design.Icon.ZOOM_IN, enabled = z.step < ZoomImage.STEPS.size - 1) { z.zoom(1); imageFoot() })
    }

    override fun pageKey(dir: Int) {
        pager?.let { it.go(dir); refreshFoot() }
        image?.let { it.zoom(dir); imageFoot() }
    }

    companion object {
        const val MAX_TEXT = 2 * 1024 * 1024
        const val MAX_PIXELS = 8_000_000L
        const val MAX_SIDE = 8192
        const val MAX_ZIP_ITEM = 64L * 1024 * 1024
    }
}

/** Text laid out once (off the main thread, in pieces) and drawn a page at a time. */
class TextPager(ctx: Context, private val text: String, private val onReady: () -> Unit) : View(ctx) {
    private class PageRef(val layout: StaticLayout, val first: Int, val last: Int)
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Design.INK; typeface = Design.REGULAR
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 17f, ctx.resources.displayMetrics)
    }
    private var pageList: List<PageRef> = emptyList()
    private var builtFor = 0 to 0
    var page = 0; private set
    val pages: Int get() = pageList.size

    init { setPadding(Design.dp(ctx, 20f), Design.dp(ctx, 14f), Design.dp(ctx, 20f), Design.dp(ctx, 14f)) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val size = (w - paddingLeft - paddingRight) to (h - paddingTop - paddingBottom)
        if (size.first <= 0 || size.second <= 0 || size == builtFor) return
        builtFor = size
        val host = context as FilesActivity
        host.load({ layout(size.first, size.second) }) { r -> r.onSuccess { pageList = it; page = 0; invalidate(); onReady() } }
    }

    private fun layout(width: Int, height: Int): List<PageRef> {
        val out = ArrayList<PageRef>()
        var start = 0
        while (start < text.length) {
            // pieces of about 16,000 characters, cut after a line break where there is one
            var end = minOf(text.length, start + 16_000)
            if (end < text.length) { val nl = text.lastIndexOf('\n', end); if (nl > start + 2000) end = nl + 1 }
            val l = StaticLayout.Builder.obtain(text, start, end, paint, width).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.25f).setIncludePad(false).build()
            var first = 0
            while (first < l.lineCount) {
                val top = l.getLineTop(first)
                var last = first
                while (last + 1 < l.lineCount && l.getLineBottom(last + 1) - top <= height) last++
                out += PageRef(l, first, last)
                first = last + 1
            }
            start = end
        }
        return out
    }

    fun go(dir: Int) { val n = (page + dir).coerceIn(0, maxOf(0, pages - 1)); if (n != page) { page = n; invalidate() } }

    override fun onDraw(c: Canvas) {
        c.drawColor(Design.PAPER)
        val p = pageList.getOrNull(page) ?: return
        val top = p.layout.getLineTop(p.first); val bottom = p.layout.getLineBottom(p.last)
        c.save()
        c.translate(paddingLeft.toFloat(), (paddingTop - top).toFloat())
        c.clipRect(0, top, width, bottom)
        p.layout.draw(c)
        c.restore()
    }
}

/** A picture in grey on the paper: fitted, then 2x, 3x, 4x; dragged to look around, no fling. */
@SuppressLint("ViewConstructor")
class ZoomImage(ctx: Context, private val bmp: Bitmap) : View(ctx) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
    private val dst = RectF()
    var step = 0; private set
    private var ox = 0f; private var oy = 0f
    private var lastX = 0f; private var lastY = 0f

    fun zoom(d: Int) { val n = (step + d).coerceIn(0, STEPS.size - 1); if (n != step) { step = n; if (n == 0) { ox = 0f; oy = 0f }; invalidate() } }

    private fun scale(): Float = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height) * STEPS[step]

    override fun onDraw(c: Canvas) {
        c.drawColor(Design.PAPER)
        val s = scale(); val w = bmp.width * s; val h = bmp.height * s
        val maxX = maxOf(0f, (w - width) / 2); val maxY = maxOf(0f, (h - height) / 2)
        ox = ox.coerceIn(-maxX, maxX); oy = oy.coerceIn(-maxY, maxY)
        val l = (width - w) / 2 + ox; val t = (height - h) / 2 + oy
        dst.set(l, t, l + w, t + h)
        c.drawBitmap(bmp, null, dst, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (step == 0) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lastX = e.x; lastY = e.y }
            MotionEvent.ACTION_UP -> { ox += e.x - lastX; oy += e.y - lastY; invalidate() }     // one redraw per drag, at the end
        }
        return true
    }

    companion object { val STEPS = floatArrayOf(1f, 2f, 3f, 4f) }
}
