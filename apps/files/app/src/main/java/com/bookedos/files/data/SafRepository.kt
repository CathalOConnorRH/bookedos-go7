// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.bookedos.files.core.FilesException
import com.bookedos.files.core.PathPolicy
import com.bookedos.files.core.PolicyException
import com.bookedos.files.core.ProviderCaps
import com.bookedos.files.core.TreeBackend
import java.io.InputStream
import java.io.OutputStream

/** A folder the person picked through the system picker ("Selected folders only"), with its provider's name. */
data class SafLocation(val tree: Uri, val label: String, val provider: String)

/**
 * Selected folders (SAF). Only what the provider says it can do is offered (plan R1): rename, delete and move come from
 * each document's flags, and a delete here is permanent (no provider offers a Trash). A provider location may use the
 * network when opened; it is labelled as the provider's.
 */
class SafRepository(private val ctx: Context) {
    private val cr: ContentResolver = ctx.contentResolver

    fun locations(): List<SafLocation> = cr.persistedUriPermissions.filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }.map { p ->
        val auth = p.uri.authority ?: ""
        val provider = try { ctx.packageManager.resolveContentProvider(auth, 0)?.loadLabel(ctx.packageManager)?.toString() } catch (_: Exception) { null } ?: auth
        val name = try { stat(p.uri, DocumentsContract.getTreeDocumentId(p.uri))?.name } catch (_: Exception) { null }
            ?: DocumentsContract.getTreeDocumentId(p.uri).substringAfterLast(':').substringAfterLast('/').ifEmpty { "Folder" }
        SafLocation(p.uri, name, provider)
    }

    fun add(tree: Uri) {
        cr.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    fun remove(tree: Uri) {
        try { cr.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: SecurityException) {}
    }

    /** The grant is still held: checked before every use, so a revoked folder shows "Access lost", never stale rows. */
    fun granted(tree: Uri): Boolean = cr.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }

    fun docUri(tree: Uri, doc: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, doc)

    private val COLS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)

    fun stat(tree: Uri, doc: String): Entry? = cr.query(docUri(tree, doc), COLS, null, null, null)?.use { c -> if (c.moveToFirst()) row(tree, c) else null }

    private fun row(tree: Uri, c: android.database.Cursor): Entry {
        val mime = c.getString(2) ?: ""
        val isDir = mime == Document.MIME_TYPE_DIR
        val name = c.getString(1) ?: c.getString(0)
        return Entry(Ref.Saf(tree.toString(), c.getString(0)), name, isDir, if (c.isNull(3)) 0 else c.getLong(3),
            if (c.isNull(4)) 0 else c.getLong(4), if (isDir) "inode/directory" else Mime.of(name, mime), flags = c.getInt(5))
    }

    fun list(tree: Uri, doc: String, hidden: Boolean): List<Entry> {
        if (!granted(tree)) throw FilesException("Access lost")
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc)
        val out = ArrayList<Entry>()
        try {
            cr.query(uri, COLS, null, null, null)?.use { c -> while (c.moveToNext()) { val e = row(tree, c); if (hidden || !e.hidden) out += e } }
        } catch (x: SecurityException) { throw FilesException("Access lost") }
        return out
    }

    /** What the provider can do in a folder, for an item in it. */
    fun caps(folderFlags: Int, itemFlags: Int = folderFlags): ProviderCaps = ProviderCaps(
        write = folderFlags and Document.FLAG_DIR_SUPPORTS_CREATE != 0,
        createFolder = folderFlags and Document.FLAG_DIR_SUPPORTS_CREATE != 0,
        rename = itemFlags and Document.FLAG_SUPPORTS_RENAME != 0,
        delete = itemFlags and Document.FLAG_SUPPORTS_DELETE != 0,
        reread = itemFlags and Document.FLAG_VIRTUAL_DOCUMENT == 0,
        recoverableDelete = false,
        nativeMove = itemFlags and Document.FLAG_SUPPORTS_MOVE != 0,
    )

    fun open(tree: Uri, doc: String): InputStream {
        if (!granted(tree)) throw FilesException("Access lost")
        return cr.openInputStream(docUri(tree, doc)) ?: throw FilesException("Can't open")
    }

    fun newFolder(tree: Uri, parent: String, name: String): Uri {
        PathPolicy.nameProblem(name)?.let { throw PolicyException(it) }
        return DocumentsContract.createDocument(cr, docUri(tree, parent), Document.MIME_TYPE_DIR, name) ?: throw FilesException("Could not finish")
    }

    fun rename(tree: Uri, doc: String, name: String): Uri {
        PathPolicy.nameProblem(name)?.let { throw PolicyException(it) }
        return DocumentsContract.renameDocument(cr, docUri(tree, doc), name) ?: docUri(tree, doc)
    }

    /** Permanent: the person confirmed it in the sheet that says so. */
    fun delete(tree: Uri, doc: String) {
        if (!DocumentsContract.deleteDocument(cr, docUri(tree, doc))) throw FilesException("Could not delete")
    }

    /** The provider's own move inside one tree, offered only where its flags allow. */
    fun move(tree: Uri, doc: String, fromParent: String, toParent: String): Uri =
        DocumentsContract.moveDocument(cr, docUri(tree, doc), docUri(tree, fromParent), docUri(tree, toParent)) ?: throw FilesException("Could not move")

    /** The tree as the core's copy contract sees it. Document ids are the provider's. */
    fun backend(tree: Uri, folderFlags: Int): TreeBackend = object : TreeBackend {
        // what a new document will allow is not known until it exists; the folder's own flags stand in for it
        override val caps = caps(folderFlags, folderFlags)
        override fun exists(parent: String, name: String): Boolean = list(tree, parent, true).any { it.name.equals(name, ignoreCase = true) }
        override fun createFile(parent: String, name: String, mime: String): String {
            val u = DocumentsContract.createDocument(cr, docUri(tree, parent), mime, name) ?: throw FilesException("Could not finish")
            return DocumentsContract.getDocumentId(u)
        }
        override fun createFolder(parent: String, name: String): String = DocumentsContract.getDocumentId(newFolder(tree, parent, name))
        override fun openWrite(doc: String): OutputStream = cr.openOutputStream(docUri(tree, doc), "wt") ?: throw FilesException("Can't write")
        override fun openRead(doc: String): InputStream = open(tree, doc)
        override fun rename(doc: String, name: String): String = DocumentsContract.getDocumentId(
            DocumentsContract.renameDocument(cr, docUri(tree, doc), name) ?: docUri(tree, doc))
        override fun delete(doc: String) { DocumentsContract.deleteDocument(cr, docUri(tree, doc)) }
    }
}
