// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.weather.core

/**
 * The foreground's one pending update after the tablet wakes (agreed plan 2026-11-30, "Wake"). The tablet sleeps with
 * Wi-Fi off, so Weather often resumes a second or two before the network is back. Instead of recording a failure:
 *
 * - [shown] (resume, a forecast tab, another place): due and a usable network now gives the place to update at once;
 *   due and no usable network leaves one pending request for that place, and the page says "Waiting for Wi-Fi";
 * - [network]: on a transition to a usable network (a new network, or one regained), the pending request is used once,
 *   if it is still due; repeated callbacks for the same network start nothing;
 * - [failedOffline]: an attempt that found no network answering waits for the next network once more, and then
 *   updates even if the saved forecast is recent (the person asked for it);
 * - [clear] on pause, leaving the forecast tabs or changing place. Nothing runs in the background, nothing times out.
 */
class Wake {
    /** The place waiting for a network, or null. */
    var pending: String? = null; private set
    /** The network last seen usable; a callback for the same one is not a transition. */
    private var lastUsable: Long? = null
    /** The pending update was asked for (an Update that found no network): it runs whether or not it is due. */
    private var asked = false

    val waiting: Boolean get() = pending != null

    fun shown(placeId: String, due: Boolean, network: Long?, usable: Boolean): String? {
        pending = null; asked = false
        lastUsable = if (usable && network != null) network else null
        if (!due) return null
        if (usable) return placeId
        pending = placeId
        return null
    }

    fun network(network: Long?, usable: Boolean, due: (String) -> Boolean): String? {
        if (network == null || !usable) { if (network == null || network == lastUsable) lastUsable = null; return null }
        val transition = network != lastUsable
        lastUsable = network
        if (!transition) return null
        val p = pending ?: return null
        val wanted = asked
        pending = null; asked = false
        return p.takeIf { wanted || due(it) }
    }

    fun failedOffline(placeId: String) { pending = placeId; asked = true }

    fun clear() { pending = null; asked = false }
}
