// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.bookedos.inknotes.data.Prefs
import com.bookedos.inknotes.epd.EpdBridgeBackend

/**
 * Settings, as the design has it: label, value, chevron, and no explanatory subtitle survives
 * except the one closing line. Every row here changes something real. The design's Autosave
 * switch is absent because saving is unconditional, and a switch that cannot be turned off would
 * be a lie about how the app works.
 */
class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Design.PAPER) }
        Eink.insetForStatusBar(root)
        val head = Design.bar(this, Design.HEADER_DP, Design.CHROME, 2f, 12f)
        head.addView(Design.IconButton(this, Design.Icon.BACK, 22f, Design.TAP_DP, Design.TAP_DP).apply { setOnClickListener { finish() } })
        head.addView(Design.text(this, "Settings", 17f, 500))
        root.addView(head); root.addView(Design.hairline(this))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            addView(body); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); build() }

    private fun build() {
        body.removeAllViews()

        body.addView(Design.sectionLabel(this, "Pen"))
        // default width: the same dots the rail uses, so the setting looks like the thing it sets
        val widthRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(Design.dp(context, 20f), 0, Design.dp(context, 14f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 58f))
        }
        widthRow.addView(Design.text(this, "Default width", 15f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val dots = floatArrayOf(4f, 7f, 10f, 14f)
        for (i in dots.indices) widthRow.addView(Design.NibButton(this, i, dots[i]).apply {
            setSelectedState(i == prefs.defaultWidthIndex)
            setOnClickListener { prefs.defaultWidthIndex = i; build() }
        })
        body.addView(widthRow)
        body.addView(Design.rowRule(this))
        body.addView(Design.switchRow(this, "Pressure sensitivity", prefs.pressure, true) { prefs.pressure = !prefs.pressure; build() })
        body.addView(Design.rowRule(this))
        body.addView(Design.switchRow(this, "Draw with finger", prefs.drawWithFinger, true) { prefs.drawWithFinger = !prefs.drawWithFinger; build() })

        body.addView(Design.sectionLabel(this, "Default Paper"))
        body.addView(Design.paperPicker(this, prefs.defaultTemplate) { prefs.defaultTemplate = it; build() })
        body.addView(Design.sheetNote(this, "New notes start with this paper. Any note can be changed from its menu."))

        body.addView(Design.sectionLabel(this, "Handwriting"))
        body.addView(navRow("Recognition", Prefs.languageName(prefs.language)) {
            startActivity(Intent(this, RecognitionActivity::class.java))
        })
        body.addView(Design.rowRule(this))
        body.addView(Design.switchRow(this, "Index handwriting for search", prefs.indexForSearch, true) { prefs.indexForSearch = !prefs.indexForSearch; build() })

        // Security (2026-09-22): the device's own lock, not a passcode invented here
        body.addView(Design.sectionLabel(this, "Security"))
        val secure = AppLock.deviceIsSecure(this)
        body.addView(Design.switchRow(this, "Require your screen lock", prefs.requireUnlock && secure, true) {
            if (secure) { prefs.requireUnlock = !prefs.requireUnlock; build() } else setALockFirst()
        })
        body.addView(Design.sheetNote(this, if (secure) "Ask for this device's unlock before the notes open."
            else "Set a screen lock on this device first, then this can be turned on."))

        body.addView(Design.sectionLabel(this, "Export"))
        body.addView(LinearLayout(this).apply {   /* label and value only, no chevron: it opens nothing */
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(Design.dp(context, 20f), 0, Design.dp(context, 20f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 58f))
            addView(Design.text(this@SettingsActivity, "Formats", 15f).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
            addView(Design.text(this@SettingsActivity, "PDF, PNG, text", 13f, 400, Design.INK))
        })
        /* 2026-09-21: no Ink engine row (the engine is not a choice and is not shown), no left-hand toolbar
           option, no "from the share button" hint, no "strokes are the source of truth" line. */

        // the last section (2026-11-19): the app's name, its version, who made it, and the credit the bundled
        // recogniser's licences ask for (assets/hwr LICENSE and NOTICE)
        body.addView(Design.sectionLabel(this, "About"))
        body.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Design.dp(context, 20f), Design.dp(context, 4f), Design.dp(context, 20f), Design.dp(context, 24f))
            addView(Design.text(this@SettingsActivity, applicationInfo.loadLabel(packageManager).toString(), 15f).apply { gravity = Gravity.START })
            val version = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
            for (line in listOf("Version $version", "A BookedOS Development app, made in 2026",
                    "Handwriting recognition: PP-OCRv6 (Apache 2.0), ONNX Runtime (MIT)"))
                addView(Design.text(this@SettingsActivity, line, 13f, 400, Design.INK).apply { gravity = Gravity.START; setPadding(0, Design.dp(context, 8f), 0, 0) })
        })
    }

    /** Nothing to ask for: say so, and offer the one screen that fixes it. */
    private fun setALockFirst() {
        Design.Card(this, "No screen lock yet") { }
            .note("Set a screen lock in Android's settings first.")
            .buttons(Triple("Not now", false) { false }, Triple("Open settings", true) {
                startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)); true
            })
            .show()
    }

    /**
     * Label, value, chevron: the design's row for anything that opens another screen.
     *
     * The value and the chevron are ink, not the light grey the palette reserves for them
     * (2026-09-23). A light grey is a tone on a backlit screen; on this panel it is
     * a dither pattern, and at 13sp the pattern is most of the letter. The value is the
     * answer to what the setting is set to, so it is the last thing that should be guessed
     * at. Size already separates it from the label, which is what the grey was doing.
     */
    private fun navRow(label: String, value: String, onClick: () -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(Design.dp(context, 20f), 0, Design.dp(context, 14f), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 58f))
        isClickable = true; setOnClickListener { onClick() }
        addView(Design.text(this@SettingsActivity, label, 15f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(Design.text(this@SettingsActivity, value, 13f, 400, Design.INK).apply { setPadding(0, 0, Design.dp(context, 6f), 0) })
        addView(android.widget.ImageView(this@SettingsActivity).apply {
            setImageDrawable(Design.IconDrawable(Design.Icon.CHEVRON_RIGHT, Design.dp(context, 20f), Design.INK))
            layoutParams = LinearLayout.LayoutParams(Design.dp(context, 20f), Design.dp(context, 20f))
        })
    }
}
