// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.share

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.bookedos.files.data.Mime
import com.bookedos.files.data.Volumes
import com.bookedos.files.core.Stat
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The narrow door through which another app reads a file BookedFiles opens or shares: read-only content URIs
 * (content://com.bookedos.files.share/v/<volume>/<path>), granted per intent with FLAG_GRANT_READ_URI_PERMISSION
 * and so only for as long as the receiving activity needs it. Never file://. Every request is checked again from
 * scratch: segments may not be empty, "." or "..", the path must pass the volume's path policy (no app-private
 * folders, no Trash, no link out of its root), and it must be a regular file, opened without following a link.
 */
class FileShareProvider : ContentProvider() {

    override fun onCreate() = true

    /** The file behind [uri], or null if anything about it is not allowed. */
    private fun resolve(uri: Uri): File? {
        val ctx = context ?: return null
        if (uri.authority != AUTHORITY) return null
        val seg = uri.pathSegments
        if (seg.size < 3 || seg[0] != "v") return null
        if (seg.drop(1).any { it.isEmpty() || it == "." || it == ".." || it.contains('/') || it.contains('\u0000') }) return null
        val vol = Volumes.list(ctx).firstOrNull { it.id == seg[1] } ?: return null
        var p: Path = vol.root.toPath()
        for (s in seg.drop(2)) p = p.resolve(s)
        return try {
            val checked = Volumes.policy(ctx).check(p)
            val st = Stat.of(checked) ?: return null
            if (!st.isFile || st.isLink) return null
            val real = checked.toRealPath()
            if (!real.startsWith(vol.root.toPath().toRealPath())) return null
            real.toFile()
        } catch (_: Exception) { null }
    }

    override fun getType(uri: Uri): String? = resolve(uri)?.let { Mime.of(it.name) }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = resolve(uri) ?: return null
        val cols = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        val c = MatrixCursor(cols.toTypedArray(), 1)
        c.addRow(cols.map { if (it == OpenableColumns.DISPLAY_NAME) f.name else f.length() })
        return c
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Read only")
        val f = resolve(uri) ?: throw FileNotFoundException("Not available")
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()

    companion object {
        const val AUTHORITY = "com.bookedos.files.share"

        fun uriFor(ctx: Context, path: String): Uri? {
            val p = Paths.get(path).toAbsolutePath().normalize()
            val vol = Volumes.of(ctx, p) ?: return null
            val rel = vol.root.toPath().relativize(p)
            val b = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("v").appendPath(vol.id)
            for (s in rel) b.appendPath(s.toString())
            return b.build()
        }
    }
}
