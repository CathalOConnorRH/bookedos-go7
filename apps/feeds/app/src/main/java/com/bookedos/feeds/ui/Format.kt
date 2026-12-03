// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Times as the lists and articles show them, in the person's own words. */
object Format {
    /** "Just now", "12 min ago", "3 h ago", "Yesterday", "Mon", "Nov 28", "Nov 28, 2025" */
    fun ago(t: Long?, now: Long): String {
        if (t == null) return ""
        val d = now - t
        val today = com.bookedos.feeds.data.Store.startOfDay(now)
        return when {
            d < 60_000 -> "Just now"
            d < 3_600_000 -> "${d / 60_000} min ago"
            t >= today -> "${d / 3_600_000} h ago"
            t >= today - 86_400_000 -> "Yesterday"
            t >= today - 6 * 86_400_000 -> SimpleDateFormat("EEE", Locale.US).format(Date(t))
            SimpleDateFormat("yyyy", Locale.US).format(Date(t)) == SimpleDateFormat("yyyy", Locale.US).format(Date(now)) -> SimpleDateFormat("MMM d", Locale.US).format(Date(t))
            else -> SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(t))
        }
    }

    /** "Wednesday, December 2, 2026 at 7:42 AM" */
    fun long(t: Long?): String = if (t == null) "" else SimpleDateFormat("EEEE, MMMM d, yyyy 'at' h:mm a", Locale.US).format(Date(t))
}
