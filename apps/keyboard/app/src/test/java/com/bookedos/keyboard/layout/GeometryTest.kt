// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The boards placed on the Go 7's panel (1264 px wide portrait, 1680 landscape, density 340/160). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GeometryTest {

    private val density = 340f / 160f
    private fun dp(px: Float) = px / density

    private fun all(o: LayoutOptions) = Board.entries.map { Layouts.of(it, o) }

    @Test fun everyRowIsTenUnits() {
        for (o in listOf(LayoutOptions(), LayoutOptions(numberRow = true), LayoutOptions(variant = Variant.EMAIL), LayoutOptions(variant = Variant.URL),
                         LayoutOptions(variant = Variant.PASSWORD), LayoutOptions(signed = true, decimal = true)))
            for (l in all(o)) for (r in l.rows) assertEquals("${l.board} row", 10f, r.keys.sumOf { it.width.toDouble() }.toFloat(), 0.001f)
    }

    @Test fun numberPadHasBackspaceAndEnterBesideZeroAndNoBlankKeys() {
        val plain = Layouts.number(LayoutOptions())
        assertEquals(listOf(KeyKind.BACKSPACE, KeyKind.CHAR, KeyKind.ENTER), plain.rows[3].keys.map { it.kind })
        assertEquals("0", plain.rows[3].keys[1].label)
        assertTrue(plain.rows.flatMap { it.keys }.none { it.kind == KeyKind.SPACE || it.kind == KeyKind.GAP })
        val both = Layouts.number(LayoutOptions(signed = true, decimal = true))
        assertEquals(listOf("-", ".", ","), both.rows.take(3).map { it.keys.last().label })
        assertTrue(both.rows.flatMap { it.keys }.none { it.kind == KeyKind.SPACE })
    }

    @Test fun touchTargetsAreAtLeast48dpInPortrait() {
        for (l in all(LayoutOptions(numberRow = true))) {
            val p = Geometry.place(l, 1264, density, landscape = false, heightScale = 1f, strip = true, bottomInsetPx = 51)
            for (k in p.keys) {
                assertTrue("${l.board} ${k.key.label} ${k.key.kind} target ${dp(k.hit.width())} wide", dp(k.hit.width()) >= 48f)
                val minH = if (k.row == 0 && l.rows[0].height < 1f) 44f else 48f   // the number row is a little lower
                assertTrue("${l.board} ${k.key.label} target ${dp(k.hit.height())} high", dp(k.hit.height()) >= minH)
            }
        }
    }

    @Test fun keysStayInsideAndDoNotOverlap() {
        for (landscape in listOf(false, true)) for (l in all(LayoutOptions(numberRow = true))) {
            val w = if (landscape) 1680 else 1264
            val p = Geometry.place(l, w, density, landscape, 1f, true, 51)
            for (k in p.keys) {
                assertTrue(k.box.left >= 0 && k.box.right <= w && k.box.top >= p.strip!!.bottom && k.box.bottom <= p.height)
                assertTrue("whole pixels", k.box.left == Math.round(k.box.left).toFloat() && k.box.top == Math.round(k.box.top).toFloat())
            }
            for (a in p.keys) for (b in p.keys) if (a !== b) assertTrue("${a.key.label}/${b.key.label} overlap", !android.graphics.RectF.intersects(a.box, b.box))
        }
    }

    @Test fun aRowsTargetsCoverTheWholeWidth() {
        val l = Layouts.letters(LayoutOptions())
        val p = Geometry.place(l, 1264, density, false, 1f, true, 0)
        for (r in l.rows.indices) {
            val row = p.keys.filter { it.row == r }.sortedBy { it.hit.left }
            assertEquals(0f, row.first().hit.left, 0.01f)
            assertEquals(1264f, row.last().hit.right, 0.01f)
            row.zipWithNext().forEach { (a, b) -> assertEquals("no dead strip between ${a.key.label} and ${b.key.label}", a.hit.right, b.hit.left, 0.01f) }
        }
    }

    @Test fun theStripKeepsItsHeight() {
        val l = Layouts.letters(LayoutOptions())
        val a = Geometry.place(l, 1264, density, false, 1f, true, 51)
        val b = Geometry.place(Layouts.symbols(LayoutOptions()), 1264, density, false, 1f, true, 51)
        assertEquals(a.strip!!.height(), b.strip!!.height(), 0f)
        assertEquals("the same height on both boards: nothing jumps when the board changes", a.height, b.height)
    }

    @Test fun heightSettingScalesTheRows() {
        val l = Layouts.letters(LayoutOptions())
        val small = Geometry.place(l, 1264, density, false, 0.8f, true, 0).height
        val big = Geometry.place(l, 1264, density, false, 1.25f, true, 0).height
        assertTrue(big > small)
    }

    @Test fun lettersAreNeverNarrowerThanAUnit() {
        val p = Geometry.place(Layouts.letters(LayoutOptions()), 1264, density, false, 1f, true, 0)
        for (k in p.keys) if (k.key.isLetter) assertTrue("${k.key.label} ${k.hit.width()} against ${p.unitPx}", k.hit.width() >= p.unitPx - 1f)
    }
}
