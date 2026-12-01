// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import android.content.Context
import android.content.Intent

/**
 * Libby's reader run unseen over the library to download a loan for reading offline (2026-10-16: "when I select
 * download for offline ... it auto opens the book. don't have it auto open the book"). Libby keeps its copy in its own
 * reader's storage, so that reader has to run; here it runs in a see-through window that takes no touch, draws nothing
 * and closes once the copy is complete (LibbyReadActivity.unseen). A watchdog closes it after [LIMIT_MS] whatever the
 * state; the shelf says "Downloading" until the copy is complete, and the next opening of the book carries on from there.
 */
class LibbyDownloadActivity : LibbyReadActivity() {
    override val unseen = true
    private val watchdog = Runnable { if (!isFinishing) { report(intent.getStringExtra(EXTRA_TITLE).orEmpty(), null); com.bookedos.reader.ui.PanelClean.toast(this, "Still downloading: it carries on the next time the book is opened", long = true); finish() } }

    override fun onStart() { super.onStart(); window.decorView.postDelayed(watchdog, LIMIT_MS) }
    override fun onDestroy() { window.decorView.removeCallbacks(watchdog); super.onDestroy() }

    companion object {
        const val LIMIT_MS = 180_000L
        /** How far each download running now has got, by Libby title id (0..99), for the shelf's line. */
        val progress = java.util.concurrent.ConcurrentHashMap<String, Int>()
        /** Told when a download's progress moves on by a step of [STEP] or more, or the download ends. */
        val watchers = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
        /** The shelf's line moves on in steps of this (each a small panel update), not at every look. */
        const val STEP = 10
        fun report(titleId: String, pct: Int?) {
            val was = progress[titleId]
            if (pct == null) { progress.remove(titleId) } else {
                val p = pct.coerceIn(0, 99)
                if (was != null && p / STEP == was / STEP) return
                progress[titleId] = p
            }
            for (w in watchers) w()
        }
        fun start(ctx: Context, cardId: String, titleId: String, kind: String, title: String) {
            progress[titleId] = 0; for (w in watchers) w()   // the shelf says "Downloading" at once
            ctx.startActivity(Intent(ctx, LibbyDownloadActivity::class.java)
                .putExtra(EXTRA_CARD, cardId).putExtra(EXTRA_TITLE, titleId).putExtra(EXTRA_KIND, kind).putExtra(EXTRA_NAME, title))
        }
    }
}
