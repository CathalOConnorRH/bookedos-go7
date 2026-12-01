// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.dict.Dictionary

/**
 * Dictionaries: the ones the app can download (free, StarDict form, from the StarDict project's mirror),
 * each with a Get or Remove tile and a progress line while it downloads, plus the user's own folder.
 *
 * A download belongs to the app (Dictionary.startInstall), not to this screen: leave and come back and the row still
 * shows it coming, with no second Get. While one runs, only its progress line changes, at most once a second; the list
 * is built again once, when it ends.
 */
class DictionariesActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var body: LinearLayout
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** The progress line of each row being downloaded, as built. */
    private val progressLines = HashMap<String, android.widget.TextView>()
    private var resumed = false
    private val tick = object : Runnable {
        override fun run() {
            if (!resumed) return
            // one ended since the list was built: built again, and why it stopped said, once
            if (progressLines.keys.any { Dictionary.progress(it) == null }) {
                val ended = progressLines.keys.toList()
                build()
                for (k in ended) Dictionary.takeFailure(k)?.let { why -> PanelClean.toast(this@DictionariesActivity, "Could not add ${Dictionary.OFFERS.firstOrNull { it.key == k }?.name ?: k}: $why", long = true) }
            } else for ((k, v) in progressLines) Dictionary.progress(k)?.let { p -> val t = progressText(p); if (v.text.toString() != t) v.text = t }
            if (progressLines.isNotEmpty()) main.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Design.setDark(Prefs(this).darkMode)
        prefs = Prefs(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Design.PAPER) }
        Eink.insetForStatusBar(root)
        root.addView(Design.header(this, "Dictionaries") { finish() }); root.addView(Design.hairline(this))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(InkScroll(this).apply { addView(body); isVerticalScrollBarEnabled = false; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume(); resumed = true
        Dictionary.clearLeftovers(this)   // what a download cut short by the process ending left, when none is under way
        build()
        // a download that stopped while no screen was open to say so
        for (o in Dictionary.OFFERS) Dictionary.takeFailure(o.key)?.let { PanelClean.toast(this, "Could not add ${o.name}: $it", long = true) }
    }

    override fun onPause() { resumed = false; main.removeCallbacks(tick); super.onPause() }

    private fun build() {
        body.removeAllViews()
        progressLines.clear()
        body.addView(Design.sectionLabel(this, "Available to download"))
        for (o in Dictionary.OFFERS) {
            val on = Dictionary.installed(this, o.key)
            val coming = Dictionary.progress(o.key)
            val busy = coming != null
            body.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(Design.dp(context, 20f), Design.dp(context, 12f), Design.dp(context, 20f), Design.dp(context, 12f))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(Design.text(context, o.name, 15.5f, 500))
                    addView(Design.text(context, o.about, 13f, 400, Design.SECONDARY).apply { setPadding(0, Design.dp(context, 3f), 0, 0); setLineSpacing(0f, 1.25f) })
                    addView(Design.text(context, if (coming != null) progressText(coming) else if (o.bytes >= 1_000_000) "${o.bytes / 1_000_000} MB" else "${o.bytes / 1000} KB", 12f, 400, Design.TERTIARY).apply {
                        setPadding(0, Design.dp(context, 4f), 0, 0)
                        if (busy) progressLines[o.key] = this
                    })
                })
                val label = when { busy -> "…"; on -> "Remove"; else -> "Get" }
                addView(Design.text(context, label, 13.5f, 500, if (!on && !busy) Design.PAPER else Design.INK).apply {
                    gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(Design.dp(context, 78f), Design.dp(context, 36f)).apply { leftMargin = Design.dp(context, 12f) }
                    background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Design.dpf(context, Design.SMALL_RADIUS_DP); setColor(if (!on && !busy) Design.INK else Design.PAPER); setStroke(Design.dp(context, 1f), if (busy) Design.OUTLINE else Design.INK) }
                    setOnClickListener { if (Dictionary.anyInstalling()) return@setOnClickListener; if (on) { Dictionary.remove(this@DictionariesActivity, o.key); build() } else download(o) }
                })
            })
            body.addView(Design.rowRule(this))
        }
        body.addView(Design.sectionLabel(this, "Your own folder"))
        body.addView(Design.choiceRow(this, "StarDict folder", "", if (prefs.dictionaryDir.isBlank()) "Not set" else "Set", false) {
            // the folder picker, waited on: coming back from it is not the app being opened (ui/AppOpens.kt)
            try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 7); AppOpens.expectReturn() }
            catch (_: android.content.ActivityNotFoundException) { PanelClean.toast(this, "No file picker on this reader") }
        })
        body.addView(Design.rowRule(this))
        if (prefs.dictionaryDir.isNotBlank()) { body.addView(Design.choiceRow(this, "Forget the folder", "", "", false, checkable = false, chevron = false) { prefs.dictionaryDir = ""; Dictionary.forget(); build() }); body.addView(Design.rowRule(this)) }
        body.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 30f)) })
        main.removeCallbacks(tick)
        if (progressLines.isNotEmpty() && resumed) main.postDelayed(tick, TICK_MS)
    }

    private fun download(o: Dictionary.Companion.Offer) {
        if (Dictionary.startInstall(this, o)) build()
    }

    private fun progressText(p: Dictionary.Companion.Progress): String =
        if (p.done <= 0L) "Downloading…" else "Downloading ${p.done / 1_000_000} of ${p.total / 1_000_000} MB"

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7 && resultCode == RESULT_OK && data?.data != null) {
            contentResolver.takePersistableUriPermission(data.data!!, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.dictionaryDir = data.data.toString(); Dictionary.forget(); build()
        }
    }

    private companion object {
        /** The progress line changes at most this often: each change is a panel update. */
        const val TICK_MS = 1000L
    }
}
