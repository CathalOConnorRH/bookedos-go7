// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The user's pictures (2026-10-11): the crop that covers the panel, the grey file the display service reads, and when
 *  the powered-off picture is shown inverted (the display service's off_invert decides the same). */
class UserPicturesTest {
    private val W = UserPictures.PANEL_W
    private val H = UserPictures.PANEL_H

    @Test fun aPictureOfThePanelsOwnShapeIsKeptWhole() {
        assertEquals(UserPictures.Box(0, 0, 1264, 1680), UserPictures.coverCrop(1264, 1680, W, H))
        assertEquals(UserPictures.Box(0, 0, 2528, 3360), UserPictures.coverCrop(2528, 3360, W, H))
    }

    @Test fun aWidePictureLosesItsSidesEvenly() {
        val b = UserPictures.coverCrop(4000, 3000, W, H)   // a landscape photo
        assertEquals(0, b.top); assertEquals(3000, b.bottom)
        val cw = b.right - b.left
        assertEquals("the panel's shape", 3000.0 * W / H, cw.toDouble(), 1.0)
        assertTrue("centred (an odd margin splits within a pixel)", kotlin.math.abs((4000 - b.right) - b.left) <= 1)
    }

    @Test fun aTallPictureLosesItsTopAndBottomEvenly() {
        val b = UserPictures.coverCrop(1000, 3000, W, H)
        assertEquals(0, b.left); assertEquals(1000, b.right)
        val ch = b.bottom - b.top
        assertEquals("the panel's shape", 1000.0 * H / W, ch.toDouble(), 1.0)
        assertTrue("centred", kotlin.math.abs((3000 - b.bottom) - b.top) <= 1)
    }

    @Test fun theGreyFileReadsBackAsWritten() {
        val px = ByteArray(W * H) { (it % 251).toByte() }
        val f = UserPictures.pgm(W, H, px)
        assertTrue("the header the display service's fscanf reads", String(f, 0, 17).startsWith("P5\n1264 1680\n255\n"))
        val (w, h, back) = UserPictures.readPgm(f)!!
        assertEquals(W, w); assertEquals(H, h); assertArrayEquals(px, back)
    }

    @Test fun anythingElseIsNotAGreyFile() {
        assertNull(UserPictures.readPgm("P6\n2 2\n255\n".toByteArray() + ByteArray(12)))   // colour
        assertNull(UserPictures.readPgm("P5\n2 2\n65535\n".toByteArray() + ByteArray(8)))  // 16-bit
        assertNull(UserPictures.readPgm("P5\n2 2\n255\n".toByteArray() + ByteArray(3)))    // cut short
        assertNull(UserPictures.readPgm(ByteArray(0)))
    }

    @Test fun thePoweredOffPictureInvertsOnlyAgainstTheTheme() {
        assertTrue("following, Dark theme, a light picture", UserPictures.offInverted(true, true, true))
        assertFalse("following, Dark theme, a dark picture", UserPictures.offInverted(true, true, false))
        assertTrue("following, light theme, the built-in dark picture: the light version", UserPictures.offInverted(true, false, false))
        assertFalse("following, light theme, a light picture", UserPictures.offInverted(true, false, true))
        assertFalse("not following: as chosen, whatever the theme", UserPictures.offInverted(false, false, false) || UserPictures.offInverted(false, true, true))
    }
}
