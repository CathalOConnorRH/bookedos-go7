// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ZIP+4 and the towns round a ZIP code (2026-11-18). */
class TownsTest {
    @Test fun zipPlusFour() {
        assertEquals("14850", Search.zip5("14850-1234"))
        assertEquals("14850", Search.zip5(" 14850 1234 "))
        assertEquals("14850", Search.zip5("148501234"))
        assertEquals("45502", Search.zip5("45502"))
        assertNull(Search.zip5("1485"))
        assertNull(Search.zip5("Ithaca"))
        assertTrue(Search.urls("14850-1234").first().contains("name=14850&"))
    }

    @Test fun townsNearIthaca() {
        val text = java.io.File("../app/src/main/assets/us_towns.tsv").readText()
        val near = Towns.near(Towns.parse(text), 42.4406, -76.4966, "Ithaca", limit = 400)
        val names = near.map { it.first.name }
        assertTrue(names.toString(), "Cayuga Heights" in names && "Forest Home" in names)
        assertTrue("nearest first", near.zipWithNext().all { (a, b) -> a.second <= b.second })
        assertTrue("not the ZIP's own place", "Ithaca" !in names)
        // Etna has no population given but its own post office (13062), so it is known and ranks with the towns
        val etna = near.first { it.first.name == "Etna" }.first
        assertTrue(etna.post && etna.known)
        assertTrue("a crossroads is not", near.first { it.first.name == "Renwick" }.first.known.not())
        val known = near.sortedWith(compareBy({ !it.first.known }, { it.second })).take(20).map { it.first.name }
        assertTrue(known.toString(), "Etna" in known)
    }
}
