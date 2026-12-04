// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.updater

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * One line for the rest of the system to show: an update is there, one waits for a restart, one was undone
 * (core/Notice). The Quick Panel asks for it and shows it as a row.
 *
 * Open to every app on purpose, and safe to be: it takes no argument, changes nothing, and answers every caller with
 * the same sentence the System update page shows (and, during setup only, the install check code). Everything else a provider can do is refused.
 */
class NoticeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val context = context ?: return null
        if (method == "install_code") return Bundle().apply { putString("code", installCode(context)) }
        if (method != "notice") return null
        val text = try { Updates(context).notice() } catch (_: Exception) { null }
        return Bundle().apply { putString("text", text ?: "") }
    }

    /** The installer's check code for setup's first screen (E-Ink Settings draws it there: notifications are hidden until
        setup is done, 2026-12-03). Empty once setup is finished; the code is of no use but to the installer's question. */
    private fun installCode(context: android.content.Context): String {
        if (android.provider.Settings.Secure.getInt(context.contentResolver, "user_setup_complete", 0) == 1) return ""
        val check = try { Updates(context).status()?.get("install_check") as? Map<*, *> } catch (_: Exception) { null }
        return (check?.get("code") as? String)?.takeIf { it.length == 6 && it.all(Char::isDigit) } ?: ""
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
