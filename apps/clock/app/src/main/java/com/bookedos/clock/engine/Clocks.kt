// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.engine

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.bookedos.clock.model.Now

/** The three clocks read together (see [Now]). The tests put their own in [fake] to stage restarts and clock changes. */
object Clocks {

    @Volatile var fake: (() -> Now)? = null

    fun now(ctx: Context): Now = fake?.invoke() ?: Now(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootId(ctx))

    /**
     * Settings.Global.BOOT_COUNT: one more at every start of the device, readable before the first unlock. 0 if it cannot
     * be read; the since-boot clock going backwards still tells a restart apart then.
     */
    fun bootId(ctx: Context): Int = try {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, 0)
    } catch (_: Exception) { 0 }
}
