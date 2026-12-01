// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService

/** After a restart (or an update of the app): back on if it was on and Android's OK for it still stands. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Blocker.init(ctx)
        if (!Blocker.wanted) return
        if (VpnService.prepare(ctx) != null) { Blocker.wanted = false; Blocker.offWhy = "Android needs your OK again: turn it on."; return }
        FilterService.start(ctx)
        ListJob.schedule(ctx)
    }
}
