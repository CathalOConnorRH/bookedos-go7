// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.bookedos.inknotes.data.Prefs
import com.bookedos.inknotes.recognize.ModelState
import com.bookedos.inknotes.recognize.Recognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where recognition stands, and which language it reads.
 *
 * The design drew this as the "recognition unavailable" empty state. On this build it is rarely
 * empty: the recogniser (open source, PP-OCRv6 on ONNX Runtime) and its model are inside the app,
 * so the state card says what is true right now (on this device, or unavailable with the reason).
 */
class RecognitionActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var body: LinearLayout
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val states = HashMap<String, ModelState>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Design.PAPER) }
        Eink.insetForStatusBar(root)
        val head = Design.bar(this, Design.HEADER_DP, Design.CHROME, 2f, 12f)
        head.addView(Design.IconButton(this, Design.Icon.BACK, 22f, Design.TAP_DP, Design.TAP_DP).apply { setOnClickListener { finish() } })
        head.addView(Design.text(this, "Recognition", 17f, 500))
        root.addView(head); root.addView(Design.hairline(this))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            addView(body); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        })
        setContentView(root)
        build(); refresh()
    }

    override fun onDestroy() { super.onDestroy(); scope.cancel() }

    private fun refresh() {
        scope.launch {
            for ((tag, _) in Prefs.LANGUAGES) {
                val r = Recognizer(this@RecognitionActivity, tag)
                states[tag] = withContext(Dispatchers.IO) { r.refreshState() }
                r.close()
            }
            build()
        }
    }

    private fun build() {
        body.removeAllViews()
        val tag = prefs.language
        val st = states[tag]

        // ---- the state card
        val (title, line) = when (st) {
            null -> "Checking the ${Prefs.languageName(tag)} model" to "One moment."
            is ModelState.Ready -> "${Prefs.languageName(tag)} is on this device" to
                "Recognition runs entirely here. Nothing is sent off the device."
            is ModelState.Unavailable -> "${Prefs.languageName(tag)} is unavailable" to st.reason
            else -> "Recognition is not ready" to ""
        }
        body.addView(Design.text(this, title, 17f, 500).apply { setPadding(Design.dp(context, 20f), Design.dp(context, 24f), Design.dp(context, 20f), 0) })
        body.addView(Design.text(this, line, 13.5f, 400, Design.INK).apply {
            setPadding(Design.dp(context, 20f), Design.dp(context, 8f), Design.dp(context, 20f), Design.dp(context, 16f)); setLineSpacing(0f, 1.4f)
        })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(Design.dp(context, 20f), 0, Design.dp(context, 20f), Design.dp(context, 6f)) }
        actions.addView(Design.pillButton(this, "Check again", Design.Icon.UNDO, false) { refresh() })
        body.addView(actions)
        body.addView(Design.rowRule(this).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = Design.dp(context, 14f) })

        // ---- languages
        body.addView(Design.sectionLabel(this, "Languages"))
        for ((t, name) in Prefs.LANGUAGES) {
            val s = states[t]
            val meta = when (s) {
                null -> "Checking"
                is ModelState.Ready -> "On this device"
                is ModelState.Unavailable -> "Unavailable"
                else -> ""
            }
            val state = if (s is ModelState.Unavailable) "Unavailable" else ""
            body.addView(Design.rowRule(this))
            val row = Design.choiceRow(this, name, meta, state, t == tag) {
                if (s !is ModelState.Unavailable) { prefs.language = t; build() }
            }
            if (s is ModelState.Unavailable) (row.getChildAt(1) as LinearLayout).let { col ->
                (col.getChildAt(0) as android.widget.TextView).setTextColor(Design.TERTIARY)
            }
            body.addView(row)
        }
        body.addView(Design.rowRule(this))

        // ---- background recognition
        body.addView(Design.sectionLabel(this, "Background recognition"))
        body.addView(Design.switchRow(this, "Read pages for search when you leave them", prefs.indexForSearch, true) {
            prefs.indexForSearch = !prefs.indexForSearch; build()
        })
        body.addView(Design.sheetNote(this, "Runs on the way out of a page, never while the pen is down. " +
            "Your edits to recognised text are kept and never overwritten by a later pass.").apply {
            setPadding(paddingLeft, Design.dp(context, 10f), paddingRight, Design.dp(context, 24f))
        })
    }
}
