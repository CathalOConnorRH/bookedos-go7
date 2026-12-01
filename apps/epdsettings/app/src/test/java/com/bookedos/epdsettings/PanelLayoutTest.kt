// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelLayoutTest {
    private val nearby = "tile:com.google.android.gms/com.google.android.gms.nearby.sharing.SharingTileService"

    @Test fun nothingSavedIsTheDefault() {
        assertEquals(PanelLayout.DEFAULT, PanelLayout.parse(null))
        assertEquals(PanelLayout.DEFAULT, PanelLayout.parse(PanelLayout.serialize(PanelLayout.DEFAULT)))
    }

    @Test fun anEmptyPanelIsKept() {
        assertEquals(emptyList<String>(), PanelLayout.parse(PanelLayout.serialize(emptyList())))
    }

    @Test fun unknownAndRepeatedKeysAreDropped() {
        assertEquals(listOf("wifi", "night"), PanelLayout.parse("wifi, gone ,night,wifi"))
    }

    @Test fun appTilesAreKeptWhenWellFormed() {
        assertEquals(listOf("dark", nearby), PanelLayout.parse("dark,$nearby,tile:nocomponent,tile:/x,tile:a/"))
        assertTrue(PanelLayout.known(nearby))
        assertFalse(PanelLayout.isRow(nearby))
    }

    @Test fun appsAndTheirQuickMenuOptionsAreKeys() {
        val chrome = PanelLayout.app("com.android.chrome"); val newTab = PanelLayout.shortcut("com.android.chrome", "new-tab-shortcut")
        assertEquals(listOf(chrome, newTab), PanelLayout.parse("$chrome,$newTab,app:,app:bad/pkg,sc:com.x,sc:/id,sc:com.x/"))
        assertEquals("com.android.chrome", PanelLayout.appOf(chrome)); assertEquals(null, PanelLayout.shortcutIdOf(chrome))
        assertEquals("com.android.chrome", PanelLayout.appOf(newTab)); assertEquals("new-tab-shortcut", PanelLayout.shortcutIdOf(newTab))
        assertFalse(PanelLayout.isRow(chrome)); assertFalse(PanelLayout.isRow(newTab))
        assertEquals("tiles, not settings rows", listOf(listOf("wifi", chrome, newTab)), PanelLayout.blocks(listOf("wifi", chrome, newTab)))
    }

    @Test fun hiddenIsEveryOtherBuiltInInEnumOrder() {
        val hidden = PanelLayout.hidden(listOf("settings", "wifi", nearby))
        assertEquals(PanelItem.values().size - 2, hidden.size)
        assertEquals(PanelItem.STATUS, hidden.first())
        assertFalse(PanelItem.WIFI in hidden)
        assertTrue("the new system tiles can be added", PanelItem.DARK in hidden && PanelItem.DND in hidden)
    }

    @Test fun movingStopsAtTheEnds() {
        val l = listOf("wifi", "bt", nearby)
        assertEquals(listOf("bt", "wifi", nearby), PanelLayout.move(l, "bt", -1))
        assertEquals(l, PanelLayout.move(l, "wifi", -1))
        assertEquals(l, PanelLayout.move(l, nearby, 1))
        assertEquals(listOf("wifi", nearby, "bt"), PanelLayout.move(l, "bt", 1))
    }

    @Test fun tilesFormGridLinesAndRowsStandAlone() {
        val keys = listOf("wifi", "bt", "bright", "clean", "eink", nearby, "power", "settings")
        assertEquals(listOf(listOf("wifi", "bt"), listOf("bright"), listOf("clean", "eink", nearby, "power"), listOf("settings")), PanelLayout.blocks(keys))
        assertEquals("the default: five rows, then two lines of tiles (Dark theme on the last)", 7, PanelLayout.blocks(PanelLayout.DEFAULT).size)
        assertEquals("the default is the owner's own panel on the Go 7 (2026-11-19)",
            "status,bright,warm,refresh,rotate,wifi,bt,airplane,eink,sleep,power,settings,dark", PanelLayout.serialize(PanelLayout.DEFAULT))
        assertTrue("Dark theme is on the panel by default", "dark" in PanelLayout.DEFAULT)
    }
    // ---------------------------------------------------------------- the editor's drag (2026-10-08)

    @Test fun anItemMovesToAnIndexOfTheOthers() {
        val k = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "c", "a", "d"), PanelLayout.moveTo(k, "a", 2))
        assertEquals(listOf("d", "a", "b", "c"), PanelLayout.moveTo(k, "d", 0))
        assertEquals("past the end: last", listOf("b", "c", "d", "a"), PanelLayout.moveTo(k, "a", 99))
        assertEquals("unknown: nothing changes", k, PanelLayout.moveTo(k, "x", 1))
    }

    /** A row across the page, then four tiles on one line, as the editor draws them. */
    private val slots = listOf(
        PanelLayout.Slot("bright", 0f, 0f, 400f, 50f, true),
        PanelLayout.Slot("wifi", 0f, 60f, 100f, 130f, false),
        PanelLayout.Slot("bt", 100f, 60f, 200f, 130f, false),
        PanelLayout.Slot("clean", 200f, 60f, 300f, 130f, false),
        PanelLayout.Slot("power", 300f, 60f, 400f, 130f, false),
    )

    @Test fun overATileItsHalvesAreBeforeAndAfter() {
        // wifi dragged over clean: left half before clean (index 1 of the others: bright, bt, clean, power), right half after
        assertEquals(2, PanelLayout.dropIndex(slots, "wifi", 210f, 90f))
        assertEquals(3, PanelLayout.dropIndex(slots, "wifi", 290f, 90f))
        assertEquals(listOf("bright", "bt", "clean", "wifi", "power"), PanelLayout.moveTo(slots.map { it.key }, "wifi", 3))
    }

    @Test fun overARowItsHalvesAreAboveAndBelow() {
        assertEquals(0, PanelLayout.dropIndex(slots, "power", 200f, 10f))
        assertEquals(1, PanelLayout.dropIndex(slots, "power", 200f, 40f))
    }

    @Test fun overItselfItStays() {
        assertEquals(1, PanelLayout.dropIndex(slots, "wifi", 50f, 90f))
        assertEquals(listOf("bright", "wifi", "bt", "clean", "power"), PanelLayout.moveTo(slots.map { it.key }, "wifi", 1))
    }

    @Test fun pastEverythingTheNearestDecides() {
        assertEquals("below the last tile, its right half: last", 4, PanelLayout.dropIndex(slots, "bright", 390f, 400f))
        assertEquals("far left of the tiles: before the first of the others (for the row, its own place)", 0, PanelLayout.dropIndex(slots, "bright", -50f, 90f))
    }
}
