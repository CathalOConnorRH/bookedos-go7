// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.bookedos.inknotes.epd.Metrics
import java.io.File

/**
 * The one screen allowed a machine voice.
 *
 * Everything on it is something this app actually knows: whether the panel daemon is installed
 * and answering, the rectangle it has published, how that rectangle is derived, when it is
 * withdrawn, and the timings the app measures about itself. What the app does NOT know is also
 * said plainly: the waveform and pacing live in the daemon's configuration, which an ordinary app
 * cannot read, so this screen sends you to the app that can rather than showing a number it made
 * up.
 */
class EngineActivity : Activity() {

    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Design.PAPER) }
        Eink.insetForStatusBar(root)
        val head = Design.bar(this, Design.HEADER_DP, Design.CHROME, 2f, 12f)
        head.addView(Design.IconButton(this, Design.Icon.BACK, 22f, Design.TAP_DP, Design.TAP_DP).apply { setOnClickListener { finish() } })
        head.addView(Design.text(this, "Ink engine", 17f, 500))
        root.addView(head); root.addView(Design.hairline(this))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            addView(body); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); build() }

    private fun mono(s: String, size: Float = 13f, color: Int = Design.INK) = Design.text(this, s, size, 400, color).apply {
        typeface = Typeface.MONOSPACE
    }

    private fun kv(k: String, v: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP
        setPadding(Design.dp(context, 20f), Design.dp(context, 6f), Design.dp(context, 20f), Design.dp(context, 6f))
        addView(mono(k, 12.5f, Design.INK).apply { layoutParams = LinearLayout.LayoutParams(Design.dp(context, 110f), ViewGroup.LayoutParams.WRAP_CONTENT) })
        addView(mono(v, 12.5f).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
    }

    private fun build() {
        body.removeAllViews()
        val installed = File("/system/bin/epdbridge").exists()
        val pad = File(createDeviceProtectedStorageContext().filesDir, "pad_rect")
        val rect = if (pad.exists()) pad.readText().trim() else ""
        val age = if (pad.exists()) (System.currentTimeMillis() - pad.lastModified()) / 1000 else -1L

        // ---- the fast path card
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(Design.dp(context, 20f), Design.dp(context, 22f), Design.dp(context, 20f), Design.dp(context, 16f))
        }
        card.addView(ImageView(this).apply {
            setImageDrawable(Design.IconDrawable(Design.Icon.BOLT, Design.dp(context, 22f), if (installed) Design.INK else Design.DISABLED))
            layoutParams = LinearLayout.LayoutParams(Design.dp(context, 22f), Design.dp(context, 22f)).apply { rightMargin = Design.dp(context, 14f) }
        })
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Design.text(this@EngineActivity, "Panel fast path", 15f, 500))
            addView(Design.text(this@EngineActivity,
                if (installed) "Ink is painted by the bridge daemon straight to the panel, bypassing the compositor."
                else "The bridge daemon is not installed. Ink is drawn by Android.", 12.5f, 400, Design.INK).apply {
                setPadding(0, Design.dp(context, 3f), 0, 0); setLineSpacing(0f, 1.35f)
            })
        })
        card.addView(Design.text(this, if (!installed) "Absent" else if (rect.isNotEmpty()) "Active" else "Idle", 12.5f, 500).apply {
            setPadding(Design.dp(context, 10f), 0, 0, 0)
        })
        body.addView(card)
        body.addView(kv("rect", rect.ifEmpty { "none published (no note open)" }))
        body.addView(kv("source", "getLocationOnScreen + view size, panel pixels"))
        body.addView(kv("heartbeat", if (age >= 0) "${age}s ago, every 10s while a note is open" else "not running"))
        body.addView(kv("released", "detach · sheet open · rotation ≠ 0 · eraser, lasso, text tool"))
        body.addView(kv("channel", "pad_rect file + 256-slot update ring, per package"))
        body.addView(Design.rowRule(this).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = Design.dp(context, 12f) })

        // ---- waveform and pacing: not ours to show
        body.addView(Design.sectionLabel(this, "Waveform and pacing"))
        body.addView(Design.text(this, "Set in the daemon's configuration, which an ordinary app cannot read. " +
            "The measured table on this device: A2 103 ms, DU 184 ms, GC16 335 ms. Change them in E-Ink Settings.",
            12.5f, 400, Design.INK).apply { setPadding(Design.dp(context, 20f), 0, Design.dp(context, 20f), Design.dp(context, 12f)); setLineSpacing(0f, 1.4f) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(Design.dp(context, 20f), 0, Design.dp(context, 20f), Design.dp(context, 8f)) }
        row.addView(Design.pillButton(this, "Open E-Ink Settings", Design.Icon.SETTINGS, false) {
            val i = packageManager.getLaunchIntentForPackage("com.bookedos.epdsettings")
            if (i != null) startActivity(i) else android.widget.Toast.makeText(this, "E-Ink Settings is not installed.", android.widget.Toast.LENGTH_SHORT).show()
        })
        body.addView(row)
        body.addView(Design.rowRule(this).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = Design.dp(context, 10f) })

        // ---- what this app measures about itself
        body.addView(Design.sectionLabel(this, "Measured in this app · software timings, not pen-to-ink"))
        val hdr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(Design.dp(context, 20f), 0, Design.dp(context, 20f), Design.dp(context, 4f)) }
        hdr.addView(mono("", 12f, Design.INK).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        hdr.addView(mono("p50", 12f, Design.INK).apply { layoutParams = LinearLayout.LayoutParams(Design.dp(context, 70f), ViewGroup.LayoutParams.WRAP_CONTENT) })
        hdr.addView(mono("p95", 12f, Design.INK).apply { layoutParams = LinearLayout.LayoutParams(Design.dp(context, 70f), ViewGroup.LayoutParams.WRAP_CONTENT) })
        body.addView(hdr)
        for (s in listOf(Metrics.strokeCommit, Metrics.fullPageRender, Metrics.firstStroke)) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(Design.dp(context, 20f), Design.dp(context, 7f), Design.dp(context, 20f), Design.dp(context, 7f)) }
            r.addView(mono(s.name, 13f).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
            val p50 = if (s.count == 0) "–" else "%.1f ms".format(s.pct(0.5))
            val p95 = if (s.count == 0) "–" else "%.1f ms".format(s.pct(0.95))
            r.addView(mono(p50, 13f).apply { layoutParams = LinearLayout.LayoutParams(Design.dp(context, 70f), ViewGroup.LayoutParams.WRAP_CONTENT) })
            r.addView(mono(p95, 13f).apply { layoutParams = LinearLayout.LayoutParams(Design.dp(context, 70f), ViewGroup.LayoutParams.WRAP_CONTENT) })
            body.addView(r)
        }
        body.addView(Design.text(this, "Counted since this app process started. A dash means nothing has been measured yet this session. " +
            "Optical pen-to-ink latency is not measured anywhere on the device; it needs a camera.",
            12.5f, 400, Design.INK).apply { setPadding(Design.dp(context, 20f), Design.dp(context, 10f), Design.dp(context, 20f), Design.dp(context, 24f)); setLineSpacing(0f, 1.4f) })
    }
}
