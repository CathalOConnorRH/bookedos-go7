// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather

import android.os.SystemClock
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.bookedos.ui.Palette
import com.bookedos.ui.Ui
import com.bookedos.weather.core.Towns
import com.bookedos.weather.core.map.Mercator
import com.bookedos.weather.core.map.Mvt

/**
 * The Add a place map (2026-11-18: "still a real map, just more that it doesn't have every minutia ... no need to
 * highlight businesses"): OpenStreetMap data from [MapTiles] drawn in ink. Roads by importance, water and parks in light
 * tints, rivers, town and neighborhood names, lakes, peaks and parks by name, road names along the bigger roads; no
 * shops, buildings or points of interest. + and - zoom, a drag moves it, a tap on a town's name picks it and a tap
 * anywhere else drops a pin. The picture is drawn once into a bitmap per change, so a drag only slides it.
 */
class InkMap(ctx: Context) : View(ctx) {
    var miles = true
    /** A town's name was tapped. */
    var onPlace: (String, Double, Double) -> Unit = { _, _, _ -> }
    /** Somewhere else was tapped: the pin moved there. */
    var onPin: (Double, Double) -> Unit = { _, _ -> }
    /** The view moved or zoomed (kept by the page so a redraw of it opens the same view). */
    var onView: (Double, Double, Int) -> Unit = { _, _, _ -> }

    private var cLat = 0.0; private var cLon = 0.0
    private var mLat = 0.0; private var mLon = 0.0; private var mName = ""
    var zoom = 12; private set
    var pin: Pair<Double, Double>? = null; private set

    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val tile = 256 * d
    private var buf: Bitmap? = null
    private var dirty = true
    private var dragX = 0f; private var dragY = 0f
    private var loading = false
    // What buf shows (2026-12-02, the owner: the map zoom and drag want the scroll treatment). A zoom or a drag's lift no
    // longer draws at once with half its tiles: the old picture stays up (slid to where the drag left it) until every tile
    // of the new view is in memory, or HOLD_MS passes, and is then drawn once; tiles that come later are gathered for
    // BATCH_MS into one more drawing. On e-paper each drawing is a panel update: a zoom from the network was four.
    private var bLat = 0.0; private var bLon = 0.0; private var bZoom = -1
    private var holdUntil = 0L
    private val recheck = Runnable { invalidate() }
    private fun onTile() { if (!dirty) { dirty = true; holdUntil = SystemClock.uptimeMillis() + BATCH_MS }; invalidate() }
    private fun hold() { dirty = true; holdUntil = SystemClock.uptimeMillis() + HOLD_MS; invalidate() }

    /** The names drawn last time with their spot: what a tap picks and what a pin is described from. */
    private class Named(val name: String, val lat: Double, val lon: Double, val box: RectF)
    private val named = ArrayList<Named>()
    private val plusBox = RectF(); private val minusBox = RectF()

    fun show(lat: Double, lon: Double, name: String, z: Int = 12) {
        mLat = lat; mLon = lon; mName = name; cLat = lat; cLon = lon; zoom = z; pin = null
        contentDescription = "Map round $name. Plus and minus zoom; drag to move; tap a town's name, or a spot to drop a pin."
        dirty = true; holdUntil = 0; invalidate()
    }

    fun moveTo(lat: Double, lon: Double, z: Int) { cLat = lat; cLon = lon; zoom = z.coerceIn(MIN_Z, MAX_Z); dirty = true; holdUntil = 0; invalidate() }
    fun dropPin(lat: Double, lon: Double) { pin = lat to lon; invalidate() }

    // world pixels at the current zoom
    private fun wx(lon: Double) = Mercator.x(lon, zoom.toDouble()) * tile
    private fun wy(lat: Double) = Mercator.y(lat, zoom.toDouble()) * tile
    private fun sx(lon: Double) = (wx(lon) - wx(cLon) + width / 2.0).toFloat()
    private fun sy(lat: Double) = (wy(lat) - wy(cLat) + height / 2.0).toFloat()
    private fun lonAt(px: Float) = Mercator.lon((wx(cLon) + px - width / 2.0) / tile, zoom.toDouble())
    private fun latAt(py: Float) = Mercator.lat((wy(cLat) + py - height / 2.0) / tile, zoom.toDouble())

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        buf = if (w > 0 && h > 0) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) else null
        dirty = true; bZoom = -1
    }

    // ------------------------------------------------------------------ paints

    private fun mix(t: Float): Int {
        fun ch(a: Int, b: Int, s: Int) = (((a shr s) and 255) * t + ((b shr s) and 255) * (1 - t)).toInt() shl s
        return (0xFF shl 24) or ch(Palette.INK, Palette.PAPER, 16) or ch(Palette.INK, Palette.PAPER, 8) or ch(Palette.INK, Palette.PAPER, 0)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val italic by lazy { Typeface.create(Ui.REGULAR, Typeface.ITALIC) }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(c: Canvas) {
        val b = buf ?: return
        if (dirty) {
            val now = SystemClock.uptimeMillis()
            removeCallbacks(recheck)
            if (bZoom < 0 || now >= holdUntil || missing() == 0) { render(Canvas(b)); dirty = false; bLat = cLat; bLon = cLon; bZoom = zoom }
            else postDelayed(recheck, holdUntil - now)
        }
        c.drawColor(Palette.PAPER)
        // a held picture of the same zoom slides to the current view; one of another zoom stays as it was, its marks with it
        val same = bZoom == zoom
        c.drawBitmap(b, dragX + if (same) (wx(bLon) - wx(cLon)).toFloat() else 0f, dragY + if (same) (wy(bLat) - wy(cLat)).toFloat() else 0f, null)
        val keep = Triple(cLat, cLon, zoom)
        if (!same) { cLat = bLat; cLon = bLon; zoom = bZoom }
        c.save(); c.translate(dragX, dragY)
        // the found place: a ring with a dot
        val mx = sx(mLon); val my = sy(mLat)
        stroke.pathEffect = null; stroke.color = Palette.INK
        fill.color = Palette.PAPER; c.drawCircle(mx, my, 10 * d, fill)
        stroke.strokeWidth = 2.5f * d; c.drawCircle(mx, my, 9 * d, stroke)
        fill.color = Palette.INK; c.drawCircle(mx, my, 3.5f * d, fill)
        // the pin: a filled head on a stem, its point on the spot
        pin?.let { (la, lo) ->
            val px = sx(lo); val py = sy(la)
            stroke.strokeWidth = 2.5f * d; c.drawLine(px, py, px, py - 18 * d, stroke)
            fill.color = Palette.INK; c.drawCircle(px, py - 24 * d, 8 * d, fill)
            fill.color = Palette.PAPER; c.drawCircle(px, py - 24 * d, 3 * d, fill)
        }
        c.restore()
        cLat = keep.first; cLon = keep.second; zoom = keep.third
        // + and -, bottom right, and the frame
        val s = 48 * d; val r = width - 10 * d
        plusBox.set(r - s, height - 10 * d - 2 * s, r, height - 10 * d - s)
        minusBox.set(r - s, height - 10 * d - s, r, height - 10 * d)
        val box = RectF(plusBox.left, plusBox.top, minusBox.right, minusBox.bottom)
        fill.color = Palette.PAPER; c.drawRoundRect(box, 8 * d, 8 * d, fill)
        stroke.color = Palette.INK; stroke.strokeWidth = 1.5f * d; c.drawRoundRect(box, 8 * d, 8 * d, stroke)
        stroke.strokeWidth = 1 * d; c.drawLine(box.left + 8 * d, plusBox.bottom, box.right - 8 * d, plusBox.bottom, stroke)
        stroke.strokeWidth = 2.5f * d; stroke.strokeCap = Paint.Cap.ROUND
        val arm = 9 * d
        stroke.color = if (zoom < MAX_Z) Palette.INK else Palette.DISABLED
        c.drawLine(plusBox.centerX() - arm, plusBox.centerY(), plusBox.centerX() + arm, plusBox.centerY(), stroke)
        c.drawLine(plusBox.centerX(), plusBox.centerY() - arm, plusBox.centerX(), plusBox.centerY() + arm, stroke)
        stroke.color = if (zoom > MIN_Z) Palette.INK else Palette.DISABLED
        c.drawLine(minusBox.centerX() - arm, minusBox.centerY(), minusBox.centerX() + arm, minusBox.centerY(), stroke)
        stroke.color = Palette.INK; stroke.strokeWidth = 1.5f * d
        c.drawRoundRect(RectF(stroke.strokeWidth, stroke.strokeWidth, width - stroke.strokeWidth, height - stroke.strokeWidth), 10 * d, 10 * d, stroke)
    }

    private class Label(val pri: Int, val name: String, val x: Float, val y: Float, val size: Float, val weight: Int, val italic: Boolean,
                        val tone: Float, val lat: Double, val lon: Double, val pick: Boolean, val peak: Boolean = false)
    private class RoadName(val pri: Int, val name: String, val pts: FloatArray)

    /** The tiles of the current view not in memory yet (each asked for, so its arrival calls [onTile]). */
    private fun missing(): Int {
        val tz = minOf(zoom, MapTiles.MAX_ZOOM)
        val span = tile * Math.pow(2.0, (zoom - tz).toDouble()).toFloat()
        val ox = wx(cLon) - width / 2.0; val oy = wy(cLat) - height / 2.0
        val n = 1 shl tz
        var m = 0
        for (ty in Math.floor(oy / span).toInt().coerceAtLeast(0)..Math.floor((oy + height) / span).toInt().coerceAtMost(n - 1))
            for (tx in Math.floor(ox / span).toInt()..Math.floor((ox + width) / span).toInt())
                if (MapTiles.get(context, tz, ((tx % n) + n) % n, ty, ::onTile) == null) m++
        return m
    }

    private fun render(c: Canvas) {
        c.drawColor(Palette.PAPER)
        named.clear()
        val tz = minOf(zoom, MapTiles.MAX_ZOOM)
        val span = tile * Math.pow(2.0, (zoom - tz).toDouble()).toFloat()
        val ox = wx(cLon) - width / 2.0; val oy = wy(cLat) - height / 2.0
        val n = 1 shl tz
        val x0 = Math.floor(ox / span).toInt(); val x1 = Math.floor((ox + width) / span).toInt()
        val y0 = Math.floor(oy / span).toInt().coerceAtLeast(0); val y1 = Math.floor((oy + height) / span).toInt().coerceAtMost(n - 1)
        val tiles = ArrayList<Triple<Float, Float, Map<String, Mvt.Layer>>>()
        loading = false
        for (ty in y0..y1) for (tx in x0..x1) {
            val layers = MapTiles.get(context, tz, ((tx % n) + n) % n, ty, ::onTile)
            if (layers == null) { loading = true; continue }
            tiles += Triple((tx * span - ox).toFloat(), (ty * span - oy).toFloat(), layers)
        }
        val labels = ArrayList<Label>(); val roads = ArrayList<RoadName>()
        // three passes so every tile's fills sit under every tile's roads
        for (pass in 0..2) for ((left, top, layers) in tiles) {
            c.save(); c.clipRect(left, top, left + span, top + span)
            fun px(l: Mvt.Layer, v: Int) = left + v * span / l.extent
            fun py(l: Mvt.Layer, v: Int) = top + v * span / l.extent
            fun path(l: Mvt.Layer, f: Mvt.Feature): Path = Path().apply {
                fillType = Path.FillType.EVEN_ODD
                for (part in f.parts) { var i = 0; while (i + 1 < part.size) { val x = px(l, part[i]); val y = py(l, part[i + 1]); if (i == 0) moveTo(x, y) else lineTo(x, y); i += 2 } }
            }
            when (pass) {
                0 -> {
                    layers["landcover"]?.let { l -> fill.color = mix(0.08f); for (f in l.features) if (f.isPolygon && f.str("class") == "wood") c.drawPath(path(l, f), fill) }
                    layers["park"]?.let { l -> fill.color = mix(0.10f); for (f in l.features) if (f.isPolygon) c.drawPath(path(l, f), fill) }
                    layers["water"]?.let { l -> fill.color = mix(0.28f); for (f in l.features) if (f.isPolygon && f.str("brunnel") != "tunnel") c.drawPath(path(l, f), fill) }
                    layers["waterway"]?.let { l ->
                        stroke.pathEffect = null; stroke.color = mix(0.40f)
                        for (f in l.features) {
                            val w = when (f.str("class")) { "river" -> 1.6f; "canal" -> 1.2f; "stream" -> if (zoom >= 12) 0.8f else 0f; else -> 0f }
                            if (w > 0 && f.str("brunnel") != "tunnel") { stroke.strokeWidth = w * d; c.drawPath(path(l, f), stroke) }
                        }
                    }
                }
                1 -> layers["transportation"]?.let { l ->
                    val grow = (1f + 0.22f * (zoom - 12)).coerceIn(0.6f, 1.7f)
                    for (f in l.features.sortedBy { ROAD_ORDER[it.str("class")] ?: 0 }) {
                        if (!f.isLine || f.str("brunnel") == "tunnel") continue
                        val cls = f.str("class") ?: continue
                        val st = road(cls) ?: continue
                        if (zoom < st.minZoom) continue
                        stroke.strokeWidth = st.width * grow * d; stroke.color = mix(st.tone)
                        stroke.pathEffect = if (st.dashed) DashPathEffect(floatArrayOf(4 * d, 3 * d), 0f) else null
                        c.drawPath(path(l, f), stroke)
                    }
                    stroke.pathEffect = null
                }
                2 -> {
                    // names, gathered here and placed below by importance
                    layers["place"]?.let { l -> for (f in l.features) {
                        val name = f.str("name:en") ?: f.str("name") ?: continue
                        val p = f.parts.firstOrNull() ?: continue
                        val st = PLACES[f.str("class")] ?: continue
                        if (zoom < st.minZoom) continue
                        val x = px(l, p[0]); val y = py(l, p[1])
                        labels += Label(st.pri * 100 + (f.num("rank")?.toInt() ?: 50).coerceIn(0, 99), name, x, y, st.size, st.weight, false, 1f, latAt(y), lonAt(x), true)
                    } }
                    if (zoom >= 11) layers["mountain_peak"]?.let { l -> for (f in l.features) {
                        val name = f.str("name") ?: continue; val p = f.parts.firstOrNull() ?: continue
                        labels += Label(600 + (f.num("rank")?.toInt() ?: 50).coerceIn(0, 99), name, px(l, p[0]), py(l, p[1]), 12f, 400, true, 0.85f, 0.0, 0.0, false, peak = true)
                    } }
                    layers["water_name"]?.let { l -> for (f in l.features) {
                        val name = f.str("name") ?: continue; val p = f.parts.firstOrNull() ?: continue
                        if (!f.isPoint) continue
                        labels += Label(700, name, px(l, p[0]), py(l, p[1]), 12.5f, 400, true, 0.85f, 0.0, 0.0, false)
                    } }
                    if (zoom >= 11) layers["park"]?.let { l -> for (f in l.features) {
                        if (!f.isPoint) continue
                        val name = f.str("name") ?: continue; val p = f.parts.firstOrNull() ?: continue
                        labels += Label(800 + (f.num("rank")?.toInt() ?: 50).coerceIn(0, 99), name, px(l, p[0]), py(l, p[1]), 12f, 400, true, 0.85f, 0.0, 0.0, false)
                    } }
                    if (zoom >= 12) layers["transportation_name"]?.let { l -> for (f in l.features) {
                        val name = f.str("name") ?: continue
                        val pri = when (f.str("class")) { "motorway", "trunk" -> 0; "primary" -> 1; "secondary" -> 2; "tertiary" -> 3; "minor" -> if (zoom >= 14) 4 else continue; else -> continue }
                        for (part in f.parts) if (part.size >= 4) {
                            val pts = FloatArray(part.size); var i = 0
                            while (i + 1 < part.size) { pts[i] = px(l, part[i]); pts[i + 1] = py(l, part[i + 1]); i += 2 }
                            roads += RoadName(pri, name, pts)
                        }
                    } }
                }
            }
            c.restore()
        }
        // ---- the names, most important first, each only where it is clear of all drawn before
        val taken = ArrayList<RectF>()
        val s = 48 * d
        taken += RectF(width - 10 * d - s - 6 * d, height - 10 * d - 2 * s - 6 * d, width.toFloat(), height.toFloat()) // + and -
        // the found place's ring and its name, bold
        val mx = sx(mLon); val my = sy(mLat)
        taken += RectF(mx - 13 * d, my - 13 * d, mx + 13 * d, my + 13 * d)
        text.typeface = Ui.BOLD; text.textSize = 17f * sp
        val mw = text.measureText(mName)
        val mRect = listOf(RectF(mx + 15 * d, my - text.textSize * 0.55f, mx + 15 * d + mw, my + text.textSize * 0.5f),
            RectF(mx - 15 * d - mw, my - text.textSize * 0.55f, mx - 15 * d, my + text.textSize * 0.5f)).firstOrNull { r -> inside(r) && taken.none { RectF.intersects(it, r) } }
        // the scale bar and the credit, bottom left
        val credit = "© OpenMapTiles © OpenStreetMap"   // the tile schema's and the data's credits, as OpenFreeMap asks
        text.typeface = Ui.REGULAR; text.textSize = 10.5f * sp
        val creditRect = RectF(10 * d, height - 10 * d - text.textSize, 10 * d + text.measureText(credit), height - 6 * d)
        taken += RectF(creditRect.left, creditRect.top - 30 * d, creditRect.right + 60 * d, creditRect.bottom)
        mRect?.let { taken += it; plate(c, it); drawText(c, mName, it.left, it.bottom - 17f * sp * 0.22f, 17f, 700, false, 1f) }
        for (lb in labels.sortedBy { it.pri }) {
            if (lb.pick && lb.name.equals(mName, ignoreCase = true) && Math.hypot((lb.x - mx).toDouble(), (lb.y - my).toDouble()) < 60 * d) continue
            text.typeface = if (lb.italic) italic else if (lb.weight >= 600) Ui.BOLD else Ui.REGULAR
            text.textSize = lb.size * sp
            val w = text.measureText(lb.name); val h = text.textSize
            val top = if (lb.peak) lb.y + 5 * d else lb.y - h * 0.5f
            val r = RectF(lb.x - w / 2, top, lb.x + w / 2, top + h)
            val pad = RectF(r.left - 6 * d, r.top - 3 * d, r.right + 6 * d, r.bottom + 3 * d)
            if (!inside(r) || taken.any { RectF.intersects(it, pad) }) continue
            if (named.any { it.name == lb.name } && lb.pick) continue
            taken += pad
            if (lb.peak) { fill.color = mix(lb.tone); val p = Path().apply { moveTo(lb.x, lb.y - 5 * d); lineTo(lb.x + 5 * d, lb.y + 3 * d); lineTo(lb.x - 5 * d, lb.y + 3 * d); close() }; c.drawPath(p, fill) }
            if (lb.pick) plate(c, r)
            drawText(c, lb.name, r.left, r.bottom - h * 0.22f, lb.size, lb.weight, lb.italic, lb.tone)
            if (lb.pick) named += Named(lb.name, lb.lat, lb.lon, r)
        }
        // road names along their roads, the bigger roads first, one per road name in a stretch
        val placed = ArrayList<Pair<String, RectF>>()
        text.typeface = Ui.REGULAR; text.textSize = 11.5f * sp
        for (rd in roads.sortedBy { it.pri }) {
            val pts = rd.pts
            val forward = pts[0] <= pts[pts.size - 2]
            val p = Path(); val order = if (forward) (0 until pts.size / 2) else (pts.size / 2 - 1 downTo 0)
            var first = true
            for (i in order) { if (first) p.moveTo(pts[i * 2], pts[i * 2 + 1]) else p.lineTo(pts[i * 2], pts[i * 2 + 1]); first = false }
            val pm = PathMeasure(p, false); val len = pm.length
            val w = text.measureText(rd.name)
            if (len < w + 24 * d) continue
            val start = (len - w) / 2
            // straight enough, and its box clear
            val pos = FloatArray(2); val tan = FloatArray(2)
            pm.getPosTan(start, pos, tan)
            val box = RectF(pos[0], pos[1], pos[0], pos[1]) // RectF.union from an empty box never sets its far edges
            var minA = 10.0; var maxA = -10.0; var k = 0f
            while (k <= w) {
                pm.getPosTan(start + k, pos, tan)
                box.left = minOf(box.left, pos[0]); box.right = maxOf(box.right, pos[0]); box.top = minOf(box.top, pos[1]); box.bottom = maxOf(box.bottom, pos[1])
                val a = Math.atan2(tan[1].toDouble(), tan[0].toDouble()); minA = minOf(minA, a); maxA = maxOf(maxA, a)
                k += 6 * d
            }
            if (maxA - minA > 0.5) continue
            box.inset(-text.textSize * 0.7f, -text.textSize * 0.7f)
            if (!inside(box) || taken.any { RectF.intersects(it, box) }) continue
            if (placed.any { (nm, r) -> nm == rd.name && Math.hypot((r.centerX() - box.centerX()).toDouble(), (r.centerY() - box.centerY()).toDouble()) < 220 * d }) continue
            taken += box; placed += rd.name to box
            halo.color = Palette.PAPER; halo.strokeWidth = 3.5f * d; halo.textSize = text.textSize; halo.typeface = text.typeface
            c.drawTextOnPath(rd.name, p, start, text.textSize * 0.35f, halo)
            text.color = mix(0.8f); c.drawTextOnPath(rd.name, p, start, text.textSize * 0.35f, text)
        }
        // scale bar
        val mPerPx = 40075016.686 * Math.cos(Math.toRadians(cLat)) / (tile * Math.pow(2.0, zoom.toDouble()))
        val unit = if (miles) 1609.344 else 1000.0
        val nice = listOf(0.1, 0.25, 0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0)
        val dist = nice.lastOrNull { it * unit / mPerPx <= 90 * d } ?: nice.first()
        val bw = (dist * unit / mPerPx).toFloat()
        val by = creditRect.top - 8 * d
        stroke.color = Palette.INK; stroke.pathEffect = null; stroke.strokeWidth = 2 * d; stroke.strokeCap = Paint.Cap.BUTT
        c.drawLine(10 * d, by, 10 * d + bw, by, stroke)
        c.drawLine(10 * d, by - 5 * d, 10 * d, by, stroke); c.drawLine(10 * d + bw, by - 5 * d, 10 * d + bw, by, stroke)
        stroke.strokeCap = Paint.Cap.ROUND
        val dl = (if (dist < 1) (if (dist == 0.25) "¼" else if (dist == 0.5) "½" else "$dist") else "${dist.toInt()}") + if (miles) " mi" else " km"
        drawText(c, dl, 10 * d + bw + 6 * d, by + 1 * d, 11f, 400, false, 1f)
        drawText(c, credit, creditRect.left, creditRect.bottom - 2 * d, 10.5f, 400, false, 0.75f)
        if (loading && tiles.isEmpty()) drawText(c, "Loading the map", width / 2f - 60 * d, height / 2f + 40 * d, 15f, 400, false, 1f)
    }

    /** Paper behind a town's name, so no road runs through it. */
    private fun plate(c: Canvas, r: RectF) { fill.color = Palette.PAPER; c.drawRoundRect(RectF(r.left - 4 * d, r.top - 2 * d, r.right + 4 * d, r.bottom + 2 * d), 4 * d, 4 * d, fill) }

    private fun inside(r: RectF) = r.left >= 6 * d && r.right <= width - 6 * d && r.top >= 6 * d && r.bottom <= height - 6 * d

    private fun drawText(c: Canvas, s: String, x: Float, base: Float, size: Float, weight: Int, it: Boolean, tone: Float) {
        text.typeface = if (it) italic else if (weight >= 600) Ui.BOLD else Ui.REGULAR
        text.textSize = size * sp; text.textAlign = Paint.Align.LEFT
        halo.typeface = text.typeface; halo.textSize = text.textSize; halo.color = Palette.PAPER; halo.strokeWidth = 4 * d
        c.drawText(s, x, base, halo)
        text.color = mix(tone); c.drawText(s, x, base, text)
    }

    // ------------------------------------------------------------------ touch

    private var downX = 0f; private var downY = 0f; private var dragging = false
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent?.requestDisallowInterceptTouchEvent(true); downX = e.x; downY = e.y; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && Math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()) > slop * 2) dragging = true
                if (dragging) { dragX = e.x - downX; dragY = e.y - downY; invalidate() }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    val la = latAt(height / 2f - dragY); val lo = lonAt(width / 2f - dragX)
                    cLat = la; cLon = lo; dragX = 0f; dragY = 0f; dragging = false; hold(); onView(cLat, cLon, zoom)
                    return true
                }
                if (plusBox.contains(e.x, e.y)) { if (zoom < MAX_Z) { zoom++; hold(); onView(cLat, cLon, zoom) }; return true }
                if (minusBox.contains(e.x, e.y)) { if (zoom > MIN_Z) { zoom--; hold(); onView(cLat, cLon, zoom) }; return true }
                named.firstOrNull { RectF(it.box).apply { inset(-10 * d, -10 * d) }.contains(e.x, e.y) }?.let { onPlace(it.name, it.lat, it.lon); return true }
                val la = latAt(e.y); val lo = lonAt(e.x)
                pin = la to lo; invalidate(); onPin(la, lo)
            }
            MotionEvent.ACTION_CANCEL -> { dragX = 0f; dragY = 0f; dragging = false; invalidate() }
        }
        return true
    }

    /** "2 mi NE of Fairview": where a spot is, from the nearest town named on the map. */
    fun describe(lat: Double, lon: Double, towns: List<Pair<String, Pair<Double, Double>>> = emptyList()): String {
        val all = named.map { it.name to (it.lat to it.lon) } + towns + (mName to (mLat to mLon))
        val (name, at) = all.minBy { (_, p) -> Towns.km(lat, lon, p.first, p.second) }
        val km = Towns.km(at.first, at.second, lat, lon)
        if (km < 0.8) return "Center of $name"
        val dy = lat - at.first; val dx = (lon - at.second) * Math.cos(Math.toRadians(lat))
        val deg = (Math.toDegrees(Math.atan2(dx, dy)) + 360) % 360
        val dir = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[((deg + 22.5) / 45).toInt() % 8]
        val far = if (miles) "${maxOf(1, Math.round(km / 1.609344))} mi" else "${maxOf(1, Math.round(km))} km"
        return "$far $dir of $name"
    }

    private class RoadStyle(val width: Float, val tone: Float, val minZoom: Int, val dashed: Boolean = false)
    private class PlaceStyle(val pri: Int, val size: Float, val weight: Int, val minZoom: Int)

    companion object {
        const val MIN_Z = 8
        /** How long a zoom or a drag's lift keeps the old picture while its tiles come; then what is in is drawn. */
        const val HOLD_MS = 1500L
        /** Tiles arriving after that are gathered this long into one drawing. */
        const val BATCH_MS = 350L
        const val MAX_Z = 16
        private val ROAD_ORDER = mapOf("rail" to 0, "service" to 1, "track" to 1, "minor" to 2, "tertiary" to 3, "secondary" to 4, "primary" to 5, "trunk" to 6, "motorway" to 7)
        private fun road(cls: String): RoadStyle? = when (cls) {
            "motorway" -> RoadStyle(3.4f, 1f, 0)
            "trunk" -> RoadStyle(3.0f, 1f, 0)
            "primary" -> RoadStyle(2.4f, 1f, 8)
            "secondary" -> RoadStyle(1.9f, 0.9f, 9)
            "tertiary" -> RoadStyle(1.4f, 0.7f, 11)
            "minor" -> RoadStyle(0.9f, 0.5f, 13)
            "service" -> RoadStyle(0.7f, 0.45f, 15)
            "rail" -> RoadStyle(1.0f, 0.55f, 11, dashed = true)
            else -> null
        }
        private val PLACES = mapOf(
            "city" to PlaceStyle(1, 18f, 700, 0), "town" to PlaceStyle(2, 16f, 700, 0), "village" to PlaceStyle(3, 14.5f, 600, 10),
            "hamlet" to PlaceStyle(4, 13f, 400, 11), "suburb" to PlaceStyle(4, 13f, 400, 12),
            "quarter" to PlaceStyle(5, 12.5f, 400, 13), "neighbourhood" to PlaceStyle(5, 12.5f, 400, 13))
    }
}
