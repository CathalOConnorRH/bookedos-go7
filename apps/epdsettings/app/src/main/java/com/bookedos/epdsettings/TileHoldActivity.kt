// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * What a long press on one of our Quick Settings tiles opens. On the E-Ink, Bright light and Warm light tiles it keeps
 * the light showing now (brightness and warmth) as the app in front's own, like the app's page in E-Ink Settings does;
 * on any other tile it opens E-Ink Settings, as Android did before.
 */
class TileHoldActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // read before this window shows: once it does, the bridge reports this app as the one in front
        val state = try { Store.file(this, "state").readLines() } catch (_: Exception) { emptyList() }
        val fg = state.firstOrNull { it.startsWith("fg=") }?.substringAfter('=')?.trim().orEmpty()
        @Suppress("DEPRECATION")
        val tile = intent.getParcelableExtra<ComponentName>(Intent.EXTRA_COMPONENT_NAME)?.className.orEmpty()
        val lightTile = tile.endsWith(".ModeTile") || tile.endsWith(".WarmTile") || tile.endsWith(".BrightTile")
        when {
            !lightTile -> startActivity(TileIntents.openApp(this))
            fg.isEmpty() || fg == packageName || fg == "com.android.systemui" ->
                Toast.makeText(applicationContext, "Open an app first", Toast.LENGTH_SHORT).show()
            else -> {
                val c = ConfigStore.load(this)
                ConfigStore.save(this, c.lightSavedFor(fg, shownLightScope(this)))
                val name = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(fg, 0)).toString() } catch (_: Exception) { fg }
                Toast.makeText(applicationContext, "Light saved for $name", Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }
}
