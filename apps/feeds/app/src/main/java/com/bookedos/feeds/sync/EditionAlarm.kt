// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.sync

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.bookedos.feeds.Settings
import com.bookedos.feeds.data.Db
import com.bookedos.feeds.data.Editions
import com.bookedos.feeds.data.Store

/**
 * The Edition's time: an alarm at the next target (inexact, allowed while idle: a few minutes late is fine, waking the
 * tablet exactly is not worth the battery), then a refresh and the issue. Also after a restart (the alarm does not
 * survive one) and whenever a refresh ends ([RefreshState.runOnce] calls [make]).
 */
class EditionAlarm : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) { schedule(app); RefreshJob.schedule(app); return }
        // the next alarm first, then the refresh as a job (a broadcast has about a minute; a refresh can take longer)
        schedule(app)
        RefreshJob.edition(app)
    }

    companion object {
        fun schedule(ctx: Context) {
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, EditionAlarm::class.java).setAction("com.bookedos.feeds.EDITION"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            if (!Settings.editionOn(ctx)) { am.cancel(pi); return }
            val store = Store(Db.get(ctx).writableDatabase)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, Editions(store).next(System.currentTimeMillis(), Settings.editionTime(ctx)), pi)
        }

        /** After every refresh: the widgets drawn again, then the issue for the latest target if it is due and not made yet. */
        fun make(ctx: Context) {
            try { com.bookedos.feeds.Widgets.updateAll(ctx) } catch (_: Exception) {}
            if (!Settings.editionOn(ctx)) return
            try { Editions(Store(Db.get(ctx).writableDatabase)).makeIfDue(System.currentTimeMillis(), Settings.editionTime(ctx)) }
            catch (e: Exception) { android.util.Log.w("Feeds/edition", "edition not made", e) }
        }
    }
}
