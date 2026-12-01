// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import java.io.File

/*
 * NOT REACHABLE: Android's pull-down shade has been blocked since 2026-09-08 (send-disable-flag statusbar-expansion
 * quick-settings). The Quick Panel the owner uses is QuickPanelActivity; build tile features there.
 */
/**
 * Quick Settings tiles for the pull-down shade. Each one edits the same config file the
 * settings app writes, so the bridge picks the change up within a second. Long-press goes to
 * TileHoldActivity: on the light tiles it keeps the light showing now for the app in front.
 */

/** Opens the E-Ink control panel over the shade: mode buttons, brightness, warmth, clean. */
class ModeTile : TileService() {
    private var panel: android.app.Dialog? = null

    override fun onStartListening() = render()

    override fun onStopListening() { panel?.dismiss(); panel = null }

    override fun onClick() {
        // one panel at a time: a second tap while one is open would stack dialogs the
        // close button cannot reach
        panel?.let { if (it.isShowing) { it.dismiss() }; panel = null }
        Log.i("EpdTiles", "opening the panel")
        val dialog = Panel.build(this) {
            panel?.dismiss(); panel = null
            // 2026-09-26: through the shared helper, as the action tiles do; the bare Intent overload throws
            // UnsupportedOperationException for this app (targetSdk 36) on Android 14 and up
            TileIntents.collapseTo(this, TileIntents.openApp(this), R.drawable.ic_tile_eink)
        }
        dialog.setOnDismissListener { panel = null; render() }
        panel = dialog
        showDialog(dialog)
    }

    private fun render() {
        val t = qsTile ?: return
        val c = ConfigStore.load(this)
        t.label = "E-Ink: ${c.mode.title}"
        t.subtitle = "Tap for controls"
        t.state = Tile.STATE_ACTIVE
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile_eink)
        t.updateTile()
    }
}

/** Forces one full clean redraw of the screen (clears ghosting). */
class CleanTile : TileService() {
    override fun onStartListening() = render()

    override fun onClick() {
        Store.touchRefresh(this)
        render()
    }

    private fun render() {
        val t = qsTile ?: return
        t.label = "Clean screen"
        t.subtitle = "Full redraw"
        t.state = Tile.STATE_INACTIVE
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile_clean)
        t.updateTile()
    }
}

/** Steps the warm light through 0, 8, 16, 24, 32. */
class WarmTile : TileService() {
    override fun onStartListening() = render()

    override fun onClick() {
        val c = ConfigStore.load(this)
        val ls = shownLightScope(this); val cur = c.lightOf(ls).second
        val next = if (cur >= 32) 0 else ((cur / 8) + 1) * 8
        ConfigStore.save(this, c.withLight(ls, w = next))
        render()
    }

    private fun render() {
        val t = qsTile ?: return
        val c = ConfigStore.load(this)
        t.label = "Warm light: ${c.lightOf(shownLightScope(this)).second}"
        t.subtitle = "Tap to step"
        t.state = if (c.lightOf(shownLightScope(this)).second > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile_warm)
        t.updateTile()
    }
}

/** Steps the white light (brightness) through 0, 8, 16, 24, 32. */
class BrightTile : TileService() {
    override fun onStartListening() = render()

    override fun onClick() {
        val c = ConfigStore.load(this)
        val ls = shownLightScope(this); val cur = c.lightOf(ls).first
        val next = if (cur >= 32) 0 else ((cur / 8) + 1) * 8
        ConfigStore.save(this, c.withLight(ls, c = next))
        render()
    }

    private fun render() {
        val t = qsTile ?: return
        val c = ConfigStore.load(this)
        t.label = "Bright light: ${c.lightOf(shownLightScope(this)).first}"
        t.subtitle = "Tap to step"
        t.state = if (c.lightOf(shownLightScope(this)).first > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile_bright)
        t.updateTile()
    }
}

object TileIntents {
    fun openApp(ctx: android.content.Context) = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * Fold the shade away and bring up [screen] from [tile]. From Android 14 a tile may start an activity only as a
     * PendingIntent: the Intent overload is deprecated there and, for an app targeting 34 or later, throws
     * UnsupportedOperationException. Every tile that opens a screen goes through here (2026-09-26: moved out of
     * OneShotTile so the E-Ink tile and the action tiles take the same path). [requestCode] keeps each tile's
     * PendingIntent its own; the tiles pass their icon's resource id.
     */
    fun collapseTo(tile: TileService, screen: Intent, requestCode: Int) {
        val launch = Intent(screen).setFlags(screen.flags or Intent.FLAG_ACTIVITY_NEW_TASK)
        when {
            Build.VERSION.SDK_INT < 34 -> @Suppress("DEPRECATION") tile.startActivityAndCollapse(launch)
            else -> tile.startActivityAndCollapse(PendingIntent.getActivity(tile, requestCode, launch, PendingIntent.FLAG_IMMUTABLE))
        }
    }
}
