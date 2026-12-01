// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigTest {
    @Test
    fun roundTrip() {
        val c = Config(mode = Mode.FAST, settleMs = 250, fullEvery = 7, warm = 12, cold = 20,
            apps = listOf(AppMode("com.android.chrome", Mode.A2), AppMode("com.google.android.apps.books", Mode.REGAL)))
        val back = Config.parse(c.serialize())
        assertEquals(c.copy(apps = c.apps.sortedBy { it.pkg }), back)
    }

    @Test
    fun defaultsAndClamping() {
        val c = Config.parse("mode=bogus\nsettle_ms=5\nfull_every=999\nwarm=-3\n# comment\njunk line\n")
        assertEquals(Mode.QUALITY, c.mode)
        assertEquals(60, c.settleMs)
        // 50: the parse clamp matches the slider on screen (0..50), and -1 is the one value below it,
        // "never", which only the Manual refresh switch writes.
        assertEquals(50, c.fullEvery)
        assertEquals(-1, Config.parse("full_every=-1\n").fullEvery)
        assertEquals(-1, Config.parse("full_every=-7\n").fullEvery)
        assertEquals(0, c.warm)
        assertTrue(c.apps.isEmpty())
    }

    @Test
    fun bridgeKeysPresent() {
        val text = Config().serialize()
        for (k in listOf("mode=", "settle_ms=", "full_every=", "cold=", "warm=", "animate=")) assertTrue(k, text.contains("\n$k"))
    }

    /**
     * clean_on_switch was a Boolean here, so 2 ("flash on every switch", which is the bridge's own
     * default) could never be written from this app at all, and reading a 2 back yielded true and
     * rewrote 1. The setting was silently demoted and could not be restored from the settings screen.
     */
    @Test
    fun cleanOnSwitchKeepsAllThreeStates() {
        assertEquals(0, Config.parse("clean_on_switch=0\n").cleanOnSwitch)
        assertEquals(1, Config.parse("clean_on_switch=1\n").cleanOnSwitch)
        assertEquals(2, Config.parse("clean_on_switch=2\n").cleanOnSwitch)
        assertEquals(2, Config.parse(Config(cleanOnSwitch = 2).serialize()).cleanOnSwitch)
        assertEquals(2, Config.parse("clean_on_switch=9\n").cleanOnSwitch)   // clamped, not dropped
    }

    /**
     * bold_text carries the font weight adjustment itself (150 = Medium, 300 = Bold), so Medium can be
     * chosen at the device scope and read back. 1 is what earlier builds wrote for bold.
     */
    @Test
    fun boldTextRoundTripsTheWeight() {
        val c = Config(boldText = 150)
        assertTrue(c.serialize().contains("\nbold_text=150\n"))
        assertEquals(150, Config.parse(c.serialize()).boldText)
        assertEquals(150, Config.parse(c.serialize()).scope("*").weight)
        assertEquals(300, Config.parse("bold_text=1\n").boldText)
        assertEquals(0, Config.parse("bold_text=0\n").boldText)
        assertEquals(150, Config().withScopeEnh("*", weight = 150).boldText)
        assertEquals(0, Config().withScopeEnh("*", weight = -1).boldText)
    }

    @Test
    fun volumePanelAndRetainedButtonKeys() {
        assertEquals(false, Config.parse("volume_panel=0\n").volumePanel)
        assertEquals(true, Config.parse(Config().serialize()).volumePanel)
        val text = Config.parse("btn_double=1\nbtn_double_ms=300\nscroll_clean=1\n").serialize()
        assertTrue(text.contains("btn_double=1")); assertTrue(text.contains("btn_double_ms=300")); assertTrue(!text.contains("scroll_clean"))
    }

    /**
     * The "Largest stroke update" slider used to write ink_tile=, a key the bridge parses into a
     * variable it reads NOWHERE, so the control did nothing at all while the counter beneath it
     * reported the real value and always disagreed with it. It now writes plot_tile=, and a leftover
     * ink_tile= line must be dropped rather than preserved forever as an unknown extra.
     */
    @Test
    fun strokeTileWritesTheKeyTheBridgeReads() {
        val text = Config(penTile = 64).serialize()
        assertTrue("writes plot_tile", text.contains("\nplot_tile=64"))
        assertTrue("no ink_tile", !text.contains("ink_tile="))
        assertEquals(64, Config.parse(text).penTile)
        val stale = Config.parse("ink_tile=400\n")
        assertEquals(32, stale.penTile)                                  // the retired key sets nothing
        assertTrue("ink_tile dropped", !stale.serialize().contains("ink_tile="))
    }

    /** Deep sleep (2026-09-27, its time the user's since 2026-10-04): 30 minutes by default, written as the bridge's minutes key. */
    /** Adaptive Refresh (2026-10-25): off by default, which the bridge sees as observe (telemetry only); a goal makes it adaptive;
     *  the Lab's switches map to disabled and safe; every combination round-trips through the file. */
    @Test fun adaptiveRefreshRoundTrips() {
        val c = Config()
        assertEquals("off", c.adaptive)
        assertTrue(c.serialize().lines().contains("engine_mode=observe"))
        assertTrue("no goal line while off", c.serialize().lines().none { it.startsWith("engine_goal=") })
        for (g in listOf("auto", "speed", "balanced", "quality")) {
            val a = c.copy(adaptive = g)
            assertTrue(a.serialize().lines().contains("engine_mode=adaptive"))
            assertTrue(a.serialize().lines().contains("engine_goal=$g"))
            assertEquals(a, Config.parse(a.serialize()))
        }
        val quiet = c.copy(engineTelemetry = false)
        assertTrue(quiet.serialize().lines().contains("engine_mode=disabled"))
        assertEquals(quiet, Config.parse(quiet.serialize()))
        val safe = c.copy(adaptive = "speed", engineSafe = true)
        assertTrue(safe.serialize().lines().contains("engine_mode=safe"))
        assertEquals(safe, Config.parse(safe.serialize()))
        val offSafe = c.copy(engineSafe = true)
        assertEquals(offSafe, Config.parse(offSafe.serialize()))
        assertEquals("the goal may come first in a hand-edited file", "quality", Config.parse("engine_goal=quality\nengine_mode=adaptive\n").adaptive)
        assertEquals("a goal with no adaptive mode stays off", "off", Config.parse("engine_goal=quality\n").adaptive)
        assertEquals("junk keeps the default", "off", Config.parse("engine_mode=turbo\n").adaptive)
    }

    @Test fun deepSleepTimeIsTheUsersAndRoundTrips() {
        val c = Config()
        assertEquals(30, c.deepSleepMin)
        assertTrue(c.serialize().lines().contains("deep_sleep_min=30"))
        for (m in SleepTimes.DEEP + 0) assertEquals(m, Config.parse(c.copy(deepSleepMin = m).serialize()).deepSleepMin)
        assertEquals("the 09-27 build wrote 30 or 0", 0, Config.parse("deep_sleep_min=0\n").deepSleepMin)
        assertEquals(45, Config.parse("deep_sleep_min=45\n").deepSleepMin)
        assertEquals(SleepTimes.MAX, Config.parse("deep_sleep_min=999999\n").deepSleepMin)
        assertEquals("junk keeps the default", 30, Config.parse("deep_sleep_min=soon\n").deepSleepMin)
    }

    /** Turning off when asleep (2026-10-04): off by default (a new behaviour of the bridge's), the minutes the user's. */
    @Test fun turningOffWhenAsleepIsOffByDefaultAndRoundTrips() {
        val c = Config()
        assertEquals(0, c.offAfterMin)
        assertTrue(c.serialize().lines().contains("off_after_min=0"))
        for (m in SleepTimes.OFF) assertEquals(m, Config.parse(c.copy(offAfterMin = m).serialize()).offAfterMin)
    }

    /** How a time reads on the slider and in the change history, and which stop a time set by hand shows at. */
    @Test fun sleepTimesReadPlainly() {
        assertEquals("off", SleepTimes.label(0))
        assertEquals("5 min", SleepTimes.label(5))
        assertEquals("1 h", SleepTimes.label(60))
        assertEquals("12 h", SleepTimes.label(720))
        assertEquals("1 h 30 min", SleepTimes.label(90))
        assertEquals("1 day", SleepTimes.label(1440))
        assertEquals("3 days", SleepTimes.label(4320))
        assertEquals(2, SleepTimes.index(SleepTimes.DEEP, 30))
        assertEquals("45 minutes shows at the 30 minute stop", 2, SleepTimes.index(SleepTimes.DEEP, 45))
        assertEquals(SleepTimes.DEEP.size - 1, SleepTimes.index(SleepTimes.DEEP, 100_000))
        for (stops in listOf(SleepTimes.DEEP, SleepTimes.OFF)) assertEquals(stops.sorted(), stops)
        assertTrue(SleepTimes.DEEP_DEFAULT in SleepTimes.DEEP && SleepTimes.OFF_DEFAULT in SleepTimes.OFF)
    }

    /** Reading (2026-10-17): BookedReader's mode without a rule, any app's by choice, kept through a save; per-app only. */
    @Test
    fun readingIsTheReadersDefaultAndAnyAppsChoice() {
        val c = Config.parse("mode=fast\n")
        assertEquals(Mode.READING, c.scope(READER_PKG).mode)
        assertEquals(Mode.FAST, c.scope("com.amazon.kindle").mode)
        val k = Config.parse(c.withScopeMode("com.amazon.kindle", Mode.READING).serialize())
        assertEquals(Mode.READING, k.scope("com.amazon.kindle").mode)
        assertTrue(k.serialize().contains("app=com.amazon.kindle:reading"))
        val r = Config.parse(c.withScopeMode(READER_PKG, Mode.FAST).serialize())
        assertEquals("a chosen mode for the reader sticks", Mode.FAST, r.scope(READER_PKG).mode)
        assertTrue(Mode.READING !in Mode.shown)
    }
}
