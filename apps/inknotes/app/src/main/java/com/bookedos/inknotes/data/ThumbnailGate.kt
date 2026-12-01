// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.data

/**
 * Says whether a page's picture for the notebook list needs writing again.
 *
 * Added 2026-09-26. The picture was redrawn and written as a PNG every time the first page was
 * left, even when nothing on it had changed: a screen going off and on, or a look at another app,
 * each paid a copy of every stroke, a render and a file write. A page's revision goes up with every
 * change, the paper included, so the same page at the same revision draws the same picture. The
 * page is compared by identity: a page opened again is a new object and is always written once.
 */
/**
 * A page's picture is missing, or older than the page's own file: something was written on the page after the picture
 * was made (sweep of 2026-10-01). False for a page with no file: nothing was ever written on it, and paper is its picture.
 */
fun thumbnailIsStale(pageFile: java.io.File, thumbFile: java.io.File): Boolean =
    pageFile.exists() && (!thumbFile.exists() || thumbFile.lastModified() < pageFile.lastModified())

class ThumbnailGate {

    private var page: Any? = null
    private var revision = 0

    @Synchronized fun shouldWrite(page: Any, revision: Int, fileExists: Boolean): Boolean =
        !fileExists || page !== this.page || revision != this.revision

    /** Record a picture that was actually written. Called from the thread that wrote it. */
    @Synchronized fun written(page: Any, revision: Int) { this.page = page; this.revision = revision }
}
