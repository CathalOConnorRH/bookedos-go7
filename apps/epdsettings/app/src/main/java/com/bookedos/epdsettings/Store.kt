// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.Context
import java.io.File

/**
 * Where the app and the bridge meet: the app's device-protected files directory
 * (/data/user_de/0/com.bookedos.epdsettings/files). Unlike the external files directory
 * it exists before the first unlock after a reboot, which is when the lock screen, the sleep
 * screen and the event feed are needed most. The bridge (root) tails the files there.
 */
object Store {
    fun dir(ctx: Context): File = ctx.createDeviceProtectedStorageContext().filesDir.also { it.mkdirs() }
    fun file(ctx: Context, name: String): File = File(dir(ctx), name)
    /** The Clean screen trigger. */
    fun touchRefresh(ctx: Context) { try { file(ctx, "refresh").writeText(System.currentTimeMillis().toString()) } catch (_: Exception) {} }
}
