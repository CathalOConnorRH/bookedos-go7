// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core.map

/**
 * A Mapbox vector tile (the format OpenFreeMap serves, OpenMapTiles layers) read into plain lists: each layer's features
 * with their tags and their geometry in tile units (0 to [Layer.extent], usually 4096). Only what the ink map draws is
 * kept: names and classes as strings or numbers, points, lines and polygon rings.
 */
object Mvt {
    class Feature(val type: Int, val tags: Map<String, Any>, val parts: List<IntArray>) {
        /** Each part is x0,y0,x1,y1,... in tile units: a line, a polygon ring or a single point. */
        fun str(k: String): String? = tags[k] as? String
        fun num(k: String): Double? = (tags[k] as? Number)?.toDouble()
        val isPoint get() = type == POINT
        val isLine get() = type == LINE
        val isPolygon get() = type == POLYGON
    }
    class Layer(val name: String, val extent: Int, val features: List<Feature>)

    const val POINT = 1; const val LINE = 2; const val POLYGON = 3

    /** Reads a tile; gzip is undone first when the bytes are still packed. */
    fun read(bytes: ByteArray): Map<String, Layer> {
        val b = if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte())
            java.util.zip.GZIPInputStream(bytes.inputStream()).use { it.readBytes() } else bytes
        val out = HashMap<String, Layer>()
        val r = Pb(b, 0, b.size)
        while (r.more()) {
            val (field, wire) = r.key()
            if (field == 3 && wire == 2) { val l = layer(r.sub()); out[l.name] = l } else r.skip(wire)
        }
        return out
    }

    private fun layer(r: Pb): Layer {
        var name = ""; var extent = 4096
        val keys = ArrayList<String>(); val values = ArrayList<Any>()
        val raw = ArrayList<Triple<Int, IntArray, IntArray>>()
        while (r.more()) {
            val (field, wire) = r.key()
            when {
                field == 1 && wire == 2 -> name = r.string()
                field == 2 && wire == 2 -> raw += rawFeature(r.sub())
                field == 3 && wire == 2 -> keys += r.string()
                field == 4 && wire == 2 -> values += value(r.sub())
                field == 5 && wire == 0 -> extent = r.varint().toInt()
                else -> r.skip(wire)
            }
        }
        val feats = raw.map { (type, tags, geom) ->
            val t = HashMap<String, Any>(tags.size)
            var i = 0
            while (i + 1 < tags.size) { val k = keys.getOrNull(tags[i]); val v = values.getOrNull(tags[i + 1]); if (k != null && v != null) t[k] = v; i += 2 }
            Feature(type, t, geometry(geom))
        }
        return Layer(name, extent, feats)
    }

    private fun rawFeature(r: Pb): Triple<Int, IntArray, IntArray> {
        var type = 0; var tags = IntArray(0); var geom = IntArray(0)
        while (r.more()) {
            val (field, wire) = r.key()
            when {
                field == 2 && wire == 2 -> tags = r.packed()
                field == 3 && wire == 0 -> type = r.varint().toInt()
                field == 4 && wire == 2 -> geom = r.packed()
                else -> r.skip(wire)
            }
        }
        return Triple(type, tags, geom)
    }

    private fun value(r: Pb): Any {
        var v: Any = ""
        while (r.more()) {
            val (field, wire) = r.key()
            v = when (field) {
                1 -> r.string()
                2 -> java.lang.Float.intBitsToFloat(r.fixed32())
                3 -> java.lang.Double.longBitsToDouble(r.fixed64())
                4, 5 -> r.varint()
                6 -> r.varint().let { (it ushr 1) xor -(it and 1) }
                7 -> r.varint() != 0L
                else -> { r.skip(wire); v }
            }
        }
        return v
    }

    /** MoveTo / LineTo / ClosePath commands with zigzag deltas, into parts of absolute points. */
    fun geometry(g: IntArray): List<IntArray> {
        val parts = ArrayList<IntArray>()
        var cur = IntArrayList()
        var x = 0; var y = 0; var i = 0
        fun zz(n: Int) = (n ushr 1) xor -(n and 1)
        while (i < g.size) {
            val cmd = g[i] and 7; val count = g[i] ushr 3; i++
            when (cmd) {
                1 -> repeat(count) {
                    if (i + 1 >= g.size) return parts
                    if (cur.size > 0) { parts += cur.toArray(); cur = IntArrayList() }
                    x += zz(g[i]); y += zz(g[i + 1]); i += 2; cur.add(x); cur.add(y)
                    if (count > 1) { parts += cur.toArray(); cur = IntArrayList() } // a multipoint: each its own part
                }
                2 -> repeat(count) { if (i + 1 >= g.size) return parts; x += zz(g[i]); y += zz(g[i + 1]); i += 2; cur.add(x); cur.add(y) }
                7 -> if (cur.size >= 2) { cur.add(cur[0]); cur.add(cur[1]) }
                else -> return parts
            }
        }
        if (cur.size > 0) parts += cur.toArray()
        return parts
    }

    private class IntArrayList {
        private var a = IntArray(16); var size = 0; private set
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
        fun toArray() = a.copyOf(size)
    }

    /** A protobuf reader over a slice of bytes. */
    private class Pb(val b: ByteArray, var p: Int, val end: Int) {
        fun more() = p < end
        fun key(): Pair<Int, Int> { val k = varint().toInt(); return (k ushr 3) to (k and 7) }
        fun varint(): Long {
            var r = 0L; var s = 0
            while (p < end) { val x = b[p++].toInt() and 0xff; r = r or ((x and 0x7f).toLong() shl s); if (x < 0x80) return r; s += 7 }
            return r
        }
        fun sub(): Pb { val n = varint().toInt(); val s = Pb(b, p, minOf(end, p + n)); p = minOf(end, p + n); return s }
        fun string(): String { val n = varint().toInt(); val s = String(b, p, minOf(n, end - p), Charsets.UTF_8); p = minOf(end, p + n); return s }
        fun fixed32(): Int { val v = (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8) or ((b[p + 2].toInt() and 0xff) shl 16) or ((b[p + 3].toInt() and 0xff) shl 24); p += 4; return v }
        fun fixed64(): Long { val lo = fixed32().toLong() and 0xffffffffL; val hi = fixed32().toLong() and 0xffffffffL; return lo or (hi shl 32) }
        fun packed(): IntArray {
            val s = sub(); val out = IntArrayList()
            while (s.more()) out.add(s.varint().toInt())
            return out.toArray()
        }
        fun skip(wire: Int) {
            when (wire) { 0 -> varint(); 1 -> p += 8; 2 -> { val n = varint().toInt(); p += n }; 5 -> p += 4; else -> p = end }
        }
    }
}

/** Web Mercator: degrees to world position in tiles at a zoom, and back. */
object Mercator {
    fun x(lon: Double, z: Double): Double = (lon + 180.0) / 360.0 * Math.pow(2.0, z)
    fun y(lat: Double, z: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.05, 85.05))
        return (1.0 - Math.log(Math.tan(r) + 1.0 / Math.cos(r)) / Math.PI) / 2.0 * Math.pow(2.0, z)
    }
    fun lon(x: Double, z: Double): Double = x / Math.pow(2.0, z) * 360.0 - 180.0
    fun lat(y: Double, z: Double): Double = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * y / Math.pow(2.0, z)))))
}
