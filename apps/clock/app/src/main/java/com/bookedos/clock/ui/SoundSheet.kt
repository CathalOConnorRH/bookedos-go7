// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import com.bookedos.clock.engine.AlarmPlayer
import com.bookedos.clock.engine.Sounds

/**
 * Picking a sound. A tap chooses it and plays it once, on the alarm stream at the alarm volume, so what is heard
 * here is what the morning will sound like. The sheet stops the sound when it closes.
 */
class SoundSheet(private val host: MainActivity, private var chosen: String, private val onPick: (String) -> Unit) :
    Design.Sheet(host, "Alarm sound", { host.closeSheet() }), MainActivity.Closable {

    private val ctx = host
    private val player = AlarmPlayer(ctx)
    private val rows = ArrayList<Pair<String, ImageView>>()

    init {
        val device = Sounds.deviceDefault(ctx)
        add("", "Device sound", device?.let { "Now ${it.title}. Follows the device's alarm sound if it changes." } ?: "")
        for (s in Sounds.all()) add(s.path, s.title, "")
        footer(Design.pill(ctx, "Done", true, Design.Icon.CHECK) { host.closeSheet() })
    }

    private fun add(path: String, title: String, sub: String) {
        val check = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(Design.dp(ctx, 24f), Design.dp(ctx, 24f))
        }
        rows += path to check
        body.addView(Design.row(ctx, title, sub, check) {
            chosen = path
            onPick(path)
            mark()
            player.start(path, gradual = false, loop = false)
        })
        body.addView(Design.hairline(ctx))
        mark()
    }

    private fun mark() {
        for ((p, v) in rows) {
            v.setImageDrawable(if (p == chosen) Design.IconDrawable(Design.Icon.CHECK, Design.dp(ctx, 24f), Design.INK) else null)
            v.visibility = View.VISIBLE
        }
    }

    override fun onClosed() = player.stop()
}
