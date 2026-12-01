// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

/** The vector tile reader against a tile written here by hand, the way the format spells it out. */
class MvtTest {
    private class W { val o = ByteArrayOutputStream()
        fun varint(v: Long) { var x = v; while (x >= 0x80 || x < 0) { o.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }; o.write(x.toInt()) }
        fun key(f: Int, w: Int) = varint(((f shl 3) or w).toLong())
        fun bytes(f: Int, b: ByteArray) { key(f, 2); varint(b.size.toLong()); o.write(b) }
        fun str(f: Int, s: String) = bytes(f, s.toByteArray())
        fun packed(f: Int, a: IntArray) { val w = W(); a.forEach { w.varint(it.toLong() and 0xffffffffL) }; bytes(f, w.o.toByteArray()) }
        fun num(f: Int, v: Long) { key(f, 0); varint(v) }
    }
    private fun zz(n: Int) = (n shl 1) xor (n shr 31)
    private fun cmd(id: Int, count: Int) = (count shl 3) or id

    private fun tile(): ByteArray {
        val layer = W()
        layer.num(15, 2); layer.str(1, "place")
        // feature 1: a point named Fairview, class village
        val f1 = W(); f1.packed(2, intArrayOf(0, 0, 1, 1)); f1.num(3, 1); f1.packed(4, intArrayOf(cmd(1, 1), zz(100), zz(200)))
        layer.bytes(2, f1.o.toByteArray())
        // feature 2: a square ring (polygon) with ClosePath
        val f2 = W(); f2.packed(2, intArrayOf(1, 2)); f2.num(3, 3)
        f2.packed(4, intArrayOf(cmd(1, 1), zz(10), zz(10), cmd(2, 3), zz(20), zz(0), zz(0), zz(20), zz(-20), zz(0), cmd(7, 1)))
        layer.bytes(2, f2.o.toByteArray())
        layer.str(3, "name"); layer.str(3, "class")
        val v1 = W(); v1.str(1, "Fairview"); layer.bytes(4, v1.o.toByteArray())
        val v2 = W(); v2.str(1, "village"); layer.bytes(4, v2.o.toByteArray())
        val v3 = W(); v3.str(1, "lake"); layer.bytes(4, v3.o.toByteArray())
        layer.num(5, 4096)
        val t = W(); t.bytes(3, layer.o.toByteArray())
        return t.o.toByteArray()
    }

    @Test fun readsPointsAndRings() {
        val l = Mvt.read(tile())["place"]!!
        assertEquals(4096, l.extent)
        val p = l.features[0]
        assertEquals("Fairview", p.str("name")); assertEquals("village", p.str("class")); assertEquals(true, p.isPoint)
        assertArrayEquals(intArrayOf(100, 200), p.parts[0])
        val ring = l.features[1]
        assertEquals("lake", ring.str("class")); assertEquals(true, ring.isPolygon)
        assertArrayEquals(intArrayOf(10, 10, 30, 10, 30, 30, 10, 30, 10, 10), ring.parts[0])
    }

    @Test fun readsGzippedTiles() {
        val raw = tile(); val z = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(z).use { it.write(raw) }
        assertEquals("Fairview", Mvt.read(z.toByteArray())["place"]!!.features[0].str("name"))
    }

    @Test fun mercatorRoundTrips() {
        val x = Mercator.x(-105.2108, 12.0); val y = Mercator.y(40.4875, 12.0)
        assertEquals(850, x.toInt()); assertEquals(1543, y.toInt())
        assertEquals(-105.2108, Mercator.lon(x, 12.0), 1e-9); assertEquals(40.4875, Mercator.lat(y, 12.0), 1e-9)
    }
}
