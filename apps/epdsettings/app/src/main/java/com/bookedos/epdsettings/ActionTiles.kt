// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Sleep, Screenshot and Power menu as quick settings tiles. Each tile does its own job, the same way the quick
 * panel's buttons do (2026-09-26): Sleep writes SLEEP_REQUEST to the bridge's event feed, Power opens our power
 * menu, and Screenshot asks the running accessibility service, the one part of this app allowed to take a
 * screenshot, to take it. Only Screenshot depends on that service, so only Screenshot shows as unavailable while
 * the service is off, and a tap then opens Accessibility settings.
 */
abstract class OneShotTile(private val label: String, private val iconRes: Int) : TileService() {
    /** Whether a tap can do its job right now; the tile greys out when it cannot. */
    protected open fun ready(): Boolean = true
    /** The subtitle shown while the tile is greyed out. */
    protected open val notReadyHint: String = ""
    protected abstract fun act()

    private val glyph by lazy { Icon.createWithResource(this, iconRes) }

    override fun onStartListening() {
        val tile = qsTile ?: return
        val ok = ready()
        tile.label = label
        tile.icon = glyph
        tile.state = if (ok) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
        tile.subtitle = if (ok) "" else notReadyHint
        tile.updateTile()
    }

    override fun onClick() = act()

    /** Fold the shade away and bring up [screen]. The body lives in TileIntents.collapseTo (2026-09-26), shared with the E-Ink tile. */
    protected fun collapseTo(screen: Intent) = TileIntents.collapseTo(this, screen, iconRes)
}

class SleepTile : OneShotTile("Sleep", R.drawable.ic_tile_sleep) {
    /* the bridge shows the sleep screen and sleeps the device, the power button's path */
    override fun act() = EinkEventService.emit(this, "SLEEP_REQUEST")
}

class PowerTile : OneShotTile("Power menu", R.drawable.ic_tile_power) {
    override fun act() = collapseTo(Intent(this, PowerMenuActivity::class.java))
}

class ScreenshotTile : OneShotTile("Screenshot", R.drawable.ic_tile_screenshot) {
    override val notReadyHint = "Enable the E-Ink accessibility service"
    override fun ready() = EinkEventService.running()
    override fun act() {
        if (!EinkEventService.screenshotSoon()) collapseTo(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }
}
