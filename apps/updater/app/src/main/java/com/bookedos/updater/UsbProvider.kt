// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.bookedos.updater.core.Json
import com.bookedos.updater.core.Staging
import java.util.Base64

/**
 * The device's side of the USB update (docs/specs/UPDATES.md, "Updating over USB"): the web updater page at
 * ota.bookedos.dev talks to the device over adb and asks this provider, through `adb shell content call`:
 *
 *   check    a normal check, as the System update page does it (key list, then the feed the person picked); the reply
 *            names the offer (build, payload path, size, hash, the notes' path, at most 8 KiB of notes) or "up to date"
 *   offer    the same answer from the last check, without the network
 *   staging  where to put the payload: /data/local/tmp/bookedos-staging/<id>/ as chunk-0000 ... (16 MiB each, pushed
 *            under a .part name and renamed when whole), keys.json and feed.json fetched from the paths given
 *   install  start the install from that folder (arg: the staging id); the root engine checks everything again
 *   status   the engine's state, the request it last answered and its error
 *   restart  restart into the installed update, only when the engine is waiting for one
 *
 * Every reply also carries b64: the whole reply as base64 JSON, one token the page can cut out of `content call`'s
 * Bundle print without parsing it (a message with a comma or a brace in it would break that print).
 *
 * Only the shell user may call (adb, with the computer approved on the device). The page carries bytes and decides
 * nothing: the device chose the feed, and the engine trusts nothing it is handed.
 *
 *   adb shell content call --uri content://com.bookedos.updater.usb --method check
 *   adb shell content call --uri content://com.bookedos.updater.usb --method install --arg 2026112001-5f530ac67be1
 */
class UsbProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (Binder.getCallingUid() != SHELL_UID) return answer(mapOf("result" to "error", "message" to "Only adb's shell may ask this"))
        val context = context ?: return answer(mapOf("result" to "error", "message" to "Not ready"))
        val updates = Updates(context)
        return try {
            answer(when (method) {
                "check" -> { updates.check(); updates.offerReply() ?: error("The check kept nothing") }
                "offer" -> updates.offerReply() ?: mapOf("result" to "error", "message" to "Check first")
                "staging" -> {
                    val o = updates.offerReply() ?: return answer(mapOf("result" to "error", "message" to "Check first"))
                    if (o["result"] != "offer") o else linkedMapOf(
                        "result" to "ok", "staging_id" to o["staging_id"], "staging_dir" to o["staging_dir"],
                        "chunk_size" to o["chunk_size"], "chunks" to o["chunks"], "chunk_names" to "chunk-%04d",
                        "keys_file" to Staging.KEYS, "keys_path" to o["keys_path"], "feed_file" to Staging.FEED, "feed_path" to o["feed_path"],
                        "payload_path" to o["payload_path"], "size" to o["size"], "sha256" to o["sha256"],
                    )
                }
                "install" -> install(updates, arg)
                "status" -> status(updates)
                "restart" -> restart(updates)
                else -> mapOf("result" to "error", "message" to "Unknown method")
            })
        } catch (e: Exception) {
            answer(mapOf("result" to "error", "message" to (e.message ?: "The request did not work")))
        }
    }

    private fun install(updates: Updates, sid: String?): Map<String, Any?> {
        if (sid == null || !Staging.ID.matches(sid)) return mapOf("result" to "error", "message" to "Give the staging id")
        val offer = updates.offerReply()
        if (offer?.get("staging_id") != sid) return mapOf("result" to "error", "message" to "That is not the update this device offers: check again")
        if (Pending.read(updates.pendingFile) != null) return mapOf("result" to "error", "message" to "An install is already under way")
        if (!updates.enoughPower()) return mapOf("result" to "error", "message" to "Charge to 30% or plug in, then install.")
        val id = updates.request("install-staged", extra = mapOf("staging" to sid))
        return mapOf("result" to "ok", "request" to id)
    }

    private fun restart(updates: Updates): Map<String, Any?> {
        if (updates.status()?.get("state") != "restart") return mapOf("result" to "error", "message" to "Nothing is waiting for a restart")
        return mapOf("result" to "ok", "request" to updates.request("restart"))
    }

    private fun status(updates: Updates): Map<String, Any?> {
        val s = updates.status() ?: return mapOf("result" to "ok", "state" to "unknown")
        val pending = s["pending"] as? Map<*, *>
        val installed = s["installed"] as? Map<*, *>
        return linkedMapOf(
            "result" to "ok", "state" to s["state"], "handled" to s["handled"], "error" to s["error"],
            "pending_name" to pending?.get("name"), "installed_name" to installed?.get("name"), "installed_build" to installed?.get("build"),
            "rolled_back" to ((s["rolled_back"] as? Map<*, *>)?.get("name")),
        )
    }

    private fun answer(m: Map<String, Any?>): Bundle = Bundle().apply {
        val kept = m.filterValues { it != null }.mapValues { (_, v) -> if (v is Int) v.toLong() else v }
        putString("b64", Base64.getEncoder().encodeToString(Json.write(kept).toByteArray(Charsets.UTF_8)))
        for ((k, v) in m) when (v) {
            null -> {}
            is String -> putString(k, v)
            is Long -> putLong(k, v)
            is Int -> putLong(k, v.toLong())
            is Boolean -> putBoolean(k, v)
            else -> putString(k, v.toString())
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        /** android.os.Process.SHELL_UID: adb's shell. Root (0) is not let in either. */
        const val SHELL_UID = 2000
    }
}
