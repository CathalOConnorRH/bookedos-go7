// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import com.bookedos.files.data.Entry
import com.bookedos.files.data.Kind
import com.bookedos.files.data.Mime
import com.bookedos.files.data.Ref
import com.bookedos.files.share.FileShareProvider

/**
 * Handing a file to another app: always a content URI with a read grant for that one intent, never file://. Books
 * (EPUB, PDF, MOBI and the rest of BookedReader's types) go to BookedReader when it is installed; the person can still
 * pick another app with Open with.
 */
object Opener {
    const val READER = "com.bookedos.reader"

    fun uri(host: FilesActivity, e: Entry): Uri? = when (val r = e.ref) {
        is Ref.Local -> FileShareProvider.uriFor(host, r.path)
        is Ref.Saf -> host.saf.docUri(Uri.parse(r.tree), r.doc)
        is Ref.InZip -> null
    }

    private fun installed(host: FilesActivity, pkg: String) = try { host.packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }

    /** Open the way a tap does: inside BookedFiles if it can show it, else the right app. */
    fun open(host: FilesActivity, e: Entry) {
        if (e.ref !is Ref.InZip) host.app.db.addRecent(e.ref.key, e.name)
        when {
            e.ref is Ref.InZip && Mime.previewable(e.name, e.mime) -> host.openSheet(PreviewSheet(host, e))
            e.ref is Ref.InZip -> host.notice("Extract to open", "Use Extract here, then open the file from its folder.")
            e.kind == Kind.TEXT || e.kind == Kind.IMAGE -> host.openSheet(PreviewSheet(host, e))
            else -> view(host, e, chooser = false)
        }
    }

    fun view(host: FilesActivity, e: Entry, chooser: Boolean) {
        val u = uri(host, e) ?: return host.notice("Can't open", "This file can't be handed to another app.")
        val mime = Mime.of(e.name, e.mime)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(u, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!chooser && mime in Mime.READER && installed(host, READER)) i.setPackage(READER)
        try {
            host.startActivity(if (chooser) Intent.createChooser(i, "Open with") else i)
        } catch (_: ActivityNotFoundException) {
            if (!chooser) showDetails(host, e) else host.notice("No app opens this", "Share it, or keep it here.")
        } catch (_: SecurityException) { host.notice("Can't open", "Access lost") }
    }

    /** A file nothing opens: its details, Open with and Share. */
    private fun showDetails(host: FilesActivity, e: Entry) { host.openSheet(PropertiesSheet(host, e, noApp = true)) }

    fun share(host: FilesActivity, items: List<Entry>) {
        val uris = items.filter { !it.isDir }.mapNotNull { uri(host, it) }
        if (uris.isEmpty()) return host.notice("Nothing to share", "Folders can't be shared. Compress them first.")
        val mime = items.map { Mime.of(it.name, it.mime) }.distinct().singleOrNull() ?: "*/*"
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        i.type = mime
        i.clipData = ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { host.startActivity(Intent.createChooser(i, "Share")) } catch (_: ActivityNotFoundException) { host.notice("No app to share with", "Nothing on this device takes this file.") }
    }
}
