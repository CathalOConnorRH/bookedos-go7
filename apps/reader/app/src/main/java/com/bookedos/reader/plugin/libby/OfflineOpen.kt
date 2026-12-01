// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

/**
 * How a Libby loan is opened on the reading screen: from Libby's servers (the pass, then its reader), or, with no
 * connection, from Libby's reader's own copy of the book on this device, at the reader's address of its last opening
 * ([LibbyStore.Offline]). The decision alone, so it can be checked without a screen.
 */
object OfflineOpen {
    sealed class Way
    /** Libby's servers: the pass, then the reader. */
    object Online : Way()
    /** The reader's own copy, at the address it was last opened at: nothing asked of Libby. */
    object Offline : Way()

    /**
     * Connected, Libby is asked, kept copy or not (the pass is renewed on the way, and the copy is the reader's to
     * keep up). Not connected, the copy is used when the person asked for one, the reader said it was complete, and
     * the address is known; the pass's expiry is left to the reader (it alone knows what its copy needs).
     */
    fun decide(online: Boolean, kept: LibbyStore.Offline?): Way = when {
        online -> Online
        kept == null || !kept.wanted || !kept.stored || kept.url.isBlank() -> Online
        else -> Offline
    }

    /** Why a loan did not open with no connection: what the person can do about it, in their words. */
    fun notConnected(kept: LibbyStore.Offline?): String = when {
        kept == null || !kept.wanted -> "No connection to Libby. Check Wi-Fi and try again, or open the book with Wi-Fi and turn on Download for offline in More."
        !kept.stored -> "No connection to Libby, and this book's download for offline did not finish. Open it with Wi-Fi to finish."
        else -> "No connection to Libby. Check Wi-Fi and try again."
    }
}
