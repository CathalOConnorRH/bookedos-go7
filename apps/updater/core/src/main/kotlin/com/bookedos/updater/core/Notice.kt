// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater.core

/**
 * The one line worth telling the person while the System update page is closed: an update was undone, one waits for
 * a restart, one is there to install. The Quick Panel shows it as a row (the panel has no notification list).
 */
object Notice {
    /**
     * [status] is what the engine last published (status.json), [offered] the name of the release the last check
     * found for this device. Null when there is nothing to tell.
     */
    fun line(status: Map<String, Any?>?, offered: String?): String? {
        val rolled = status?.get("rolled_back") as? Map<*, *>
        val pending = status?.get("pending") as? Map<*, *>
        val state = status?.get("state") as? String
        return when {
            rolled != null -> {
                val what = (rolled["name"] as? String)?.let { "The update to BookedOS $it" } ?: "The update"
                if (rolled["reason"] == "interrupted") "$what was interrupted" else "$what was undone"
            }
            state == "restart" && pending != null -> "BookedOS ${pending["name"]} is ready: restart to finish"
            state == "confirming" -> null            // the engine is busy with it; the next status says how it went
            offered != null -> "BookedOS $offered is available"
            else -> null
        }
    }
}
