// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Commands from the bridge for things only the app can do: a scroll gesture (accessibility),
 * cycling the ink boost or the preset of the app in front. Sent as
 *   am broadcast -n com.bookedos.epdsettings/.CmdReceiver -a com.bookedos.epdsettings.CMD --es cmd X --es pkg P
 */
class CmdReceiver : BroadcastReceiver() {
    companion object { const val ACTION = "com.bookedos.epdsettings.CMD" }
    override fun onReceive(ctx: Context, intent: Intent) {
        val cmd = intent.getStringExtra("cmd") ?: return
        val pkg = intent.getStringExtra("pkg")?.takeIf { it.isNotBlank() } ?: "*"
        android.util.Log.i("EinkCmd", "$cmd for $pkg")
        when (cmd) {
            "scroll_up", "scroll_down" -> EinkEventService.scroll(cmd == "scroll_down", pkg)
            "cover_renew" -> EinkEventService.coverRenew()
            "cover_sleep" -> EinkEventService.coverSleep(pkg == "armed")
            "state_sync" -> EinkEventService.stateSync()
            "ink_cycle" -> {
                val c = ConfigStore.load(ctx); val cur = c.scope(pkg).enh
                val next = when (cur) { "off" -> "text"; "text" -> "all"; else -> "off" }
                ConfigStore.save(ctx, c.withScopeEnh(pkg, enh = next))
                EinkEventService.toast(ctx, "Ink boost: " + when (next) { "text" -> "Text only"; "all" -> "Everything"; else -> "Off" })
            }
            "preset_next" -> {
                val c = ConfigStore.load(ctx); val names = Profile.presets.map { it.name }
                val i = names.indexOf(c.presetOf[pkg]); val p = Profile.presets[(i + 1) % names.size]
                ConfigStore.save(ctx, c.applyProfile(pkg, p))
                EinkEventService.toast(ctx, "Preset: ${p.name}")
            }
        }
    }
}
