// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater

import com.bookedos.updater.core.Json
import java.io.File
import java.io.FileOutputStream

/**
 * The one request in flight that must survive the app's process: an install or a restart (agreed design, point 6).
 *
 * The engine deletes a request file before it acts, runs an install to the end, and only then publishes. An app that
 * died in between would read an idle status and could offer a second install. So the app keeps {id, action, at, name}
 * in pending.json while one of these is out, sends no request of its own meanwhile, and works out from each status
 * read whether it is over ([reconcile]).
 */
data class Marker(val id: String, val action: String, val at: Long, val name: String?) {
    val deadlineMs: Long get() = if (action == INSTALL) INSTALL_MS else RESTART_MS

    companion object {
        const val INSTALL = "install"
        const val RESTART = "restart"
        // A whole system took 25 minutes to unpack and check on a Go 7 (2026-12-05, 1.1.8: the page gave up at 15 and
        // offered the install again while the engine was still writing it).
        const val INSTALL_MS = 90 * 60_000L
        const val RESTART_MS = 90_000L
    }
}

sealed class Outcome {
    /** Still in flight: keep showing it and keep reading the status. */
    object Keep : Outcome()
    /** Over. [error] is the engine's answer when it named this request. */
    data class Done(val error: String?) : Outcome()
    /** Past its deadline with no word from the engine: dropped, the page shows the engine's status and [message]. */
    data class Expired(val message: String) : Outcome()
}

object Pending {
    /**
     * Whether [m] is over, from one read of the engine's [status]. Order matters: the engine's own answer first, then
     * the state that proves the work is past (a successful install publishes state "restart", which a later answer to
     * the daily job cannot hide), then the deadline.
     */
    fun reconcile(m: Marker, status: Map<String, Any?>?, now: Long): Outcome {
        if (status != null && status["handled"] == m.id) return Outcome.Done(status["error"] as? String)
        val state = status?.get("state") as? String
        when (m.action) {
            Marker.INSTALL -> if (state == "restart" || state == "confirming" || status?.get("rolled_back") != null) return Outcome.Done(null)
            // a restart only runs from state "restart": any other state means the device restarted or moved on
            Marker.RESTART -> if (state != null && state != "restart") return Outcome.Done(null)
        }
        if (now - m.at > m.deadlineMs || now < m.at - 60_000) return Outcome.Expired(
            if (m.action == Marker.INSTALL) "The install did not finish. Try again." else "The device did not restart. Try again."
        )
        return Outcome.Keep
    }

    fun read(f: File): Marker? = try {
        @Suppress("UNCHECKED_CAST")
        val m = Json.parse(f.readText()) as Map<String, Any?>
        Marker(m["id"] as String, m["action"] as String, m["at"] as Long, m["name"] as? String)
    } catch (_: Exception) { null }

    fun write(f: File, m: Marker) {
        val tmp = File(f.path + ".tmp")
        FileOutputStream(tmp).use {
            it.write(Json.write(linkedMapOf("id" to m.id, "action" to m.action, "at" to m.at, "name" to m.name)).toByteArray()); it.fd.sync()
        }
        tmp.renameTo(f)
    }
}
