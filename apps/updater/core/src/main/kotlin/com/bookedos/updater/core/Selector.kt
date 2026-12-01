// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

/** What the device runs now (from /system/etc/bookedos/version.json and the super table). */
data class Installed(
    val build: Long,
    val base: String,
    val device: String,
    /** True when super has the spare system partition a system release is written to. */
    val hasSpare: Boolean = false,
)

object Selector {
    /**
     * The newest release in [feed] this device can take, or null when it is up to date. The feed has already been
     * checked as a whole (Trust: its signature, its key list, this device's identity, the serial floor, expiry).
     * A release is only ever offered when its build is above the installed one: there is no way down. A kind or a
     * compression this updater does not handle is never offered.
     */
    fun pick(installed: Installed, feed: Feed): Release? =
        feed.releases.filter { r ->
            r.supported && r.build > installed.build && installed.build >= r.minBuild && when (r.kind) {
                Kind.PATCH -> r.base == installed.base
                Kind.SYSTEM -> installed.hasSpare
                else -> false
            }
        }.maxByOrNull { it.build }
}
