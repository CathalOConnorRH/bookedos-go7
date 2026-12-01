// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock

import androidx.test.core.app.ApplicationProvider
import com.bookedos.clock.model.Cities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** World clock search over the built-in GeoNames list (2026-11-17: Philadelphia and smaller cities were not found). */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class CitySearchTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun findsTheCitiesHeTyped() {
        val phil = Cities.searchPlaces(ctx, "Philadelphia").first()
        assertEquals("Philadelphia", phil.name); assertEquals("America/New_York", phil.zone)
        assertEquals("Pennsylvania, United States", phil.region)
        assertEquals("Scranton", Cities.searchPlaces(ctx, "scranton").first().name)
        assertEquals("partial names", "Philadelphia", Cities.searchPlaces(ctx, "phila").first().name)
    }

    @Test fun regionNarrowsIt() {
        assertTrue(Cities.searchPlaces(ctx, "springfield, ohio").all { it.region.startsWith("Ohio") })
        assertEquals("Scranton", Cities.searchPlaces(ctx, "scranton pa").first().name)
        assertEquals("Paris", Cities.searchPlaces(ctx, "paris france").first().name)
        assertEquals("Europe/Paris", Cities.searchPlaces(ctx, "paris").first().zone)
    }

    @Test fun keepsOldZoneEntriesReadable() {
        val old = Cities.entry("Asia/Tokyo")
        assertEquals("Tokyo", old.name); assertEquals("Asia/Tokyo", old.zone)
        val e = Cities.entry(Cities.searchPlaces(ctx, "scranton").first())
        assertEquals(e, Cities.entry(e.key))
    }

    @Test fun emptyAndUnknown() {
        assertTrue(Cities.searchPlaces(ctx, "  ").isEmpty())
        assertTrue(Cities.searchPlaces(ctx, "zzqxw").isEmpty())
    }
}
