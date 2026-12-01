// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.keyboard.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.bookedos.keyboard.render.PressFeedback
import com.bookedos.keyboard.render.Tokens

/**
 * The keyboard's settings: turning it on, then the few things worth choosing. Short names, no hint lines, every
 * control inline (a switch, a stepper, a row of choices), no dialog and no animation. Ink on paper, following the
 * system's theme; the keyboard itself follows its own theme setting.
 */
class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var statusButton: TextView
    private val dark get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val ink get() = if (dark) Tokens.WHITE else Tokens.BLACK
    private val paper get() = if (dark) Tokens.BLACK else Tokens.WHITE

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        // the page itself takes the first focus, so it opens without the keyboard; the field is typed in when tapped
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24f).toInt(), dp(28f).toInt(), dp(24f).toInt(), dp(24f).toInt()); isFocusableInTouchMode = true }
        col.addView(wordmark(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20f).toInt() })

        // turning it on: Android's own pages, as no app may switch a keyboard on by itself
        val statusRow = row()
        status = text("", 18f)
        statusButton = button("") {}
        statusRow.addView(status, LinearLayout.LayoutParams(0, -2, 1f)); statusRow.addView(statusButton)
        col.addView(statusRow, rowParams())

        col.addView(gap(16f))
        col.addView(choices("Theme", listOf("System", "Light", "Dark"), prefs.theme.ordinal) { prefs.theme = ThemeChoice.entries[it] }, rowParams())
        col.addView(stepper("Height"), rowParams())
        col.addView(toggle("Number row", prefs.numberRow) { prefs.numberRow = it }, rowParams())
        col.addView(toggle("Suggestions", prefs.suggestions) { prefs.suggestions = it }, rowParams())
        col.addView(toggle("Autocorrection", prefs.autocorrect) { prefs.autocorrect = it }, rowParams())
        col.addView(toggle("Capitals", prefs.autoCaps) { prefs.autoCaps = it }, rowParams())
        col.addView(toggle("Double-space period", prefs.doubleSpace) { prefs.doubleSpace = it }, rowParams())
        col.addView(toggle("Next-word suggestions", prefs.predictions) { prefs.predictions = it }, rowParams())
        col.addView(choices("Key press", listOf("Minimal", "Outline", "Invert"), prefs.feedback.ordinal) { prefs.feedback = PressFeedback.entries[it] }, rowParams())
        col.addView(toggle("Key click", prefs.keyClick) { prefs.keyClick = it }, rowParams())

        col.addView(gap(20f))
        col.addView(EditText(this).apply {
            hint = "Type here"; setTextColor(ink); setHintTextColor(ink); textSize = 18f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            background = box(paper, ink, 1f); setPadding(dp(14f).toInt(), dp(12f).toInt(), dp(14f).toInt(), dp(12f).toInt())
            minLines = 2
        }, LinearLayout.LayoutParams(-1, -2))

        col.addView(gap(28f))
        col.addView(text("About", 18f, bold = true).apply { isAccessibilityHeading = true })
        col.addView(about(), rowParams())

        // edge to edge (Android 15 and later): the bars and the keyboard are insets this page keeps clear itself, so the
        // field being typed in is above the keyboard and scrolled into view, never under it. The insets pad a frame
        // around the scroll view, which so becomes shorter: a scroll view takes its own padding for visible area, and
        // padded by the keyboard it took the field under the keyboard for on screen and never moved (seen on the device
        // 2026-10-09). Scrolled into view after the layout that takes the keyboard in, and after each line it grows by.
        val pad = col.paddingBottom
        val scroll = ScrollView(this).apply { setBackgroundColor(paper); addView(col); isFillViewport = true }
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(paper); addView(scroll, android.widget.FrameLayout.LayoutParams(-1, -1)) }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            col.setPadding(col.paddingLeft, col.paddingTop, col.paddingRight, pad)
            imeUp = insets.getInsets(WindowInsets.Type.ime()).bottom > 0
            WindowInsets.CONSUMED
        }
        scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (imeUp) (currentFocus as? EditText)?.let { f -> f.requestRectangleOnScreen(android.graphics.Rect(0, 0, f.width, f.height), true) }
        }
        setContentView(root)
    }

    /** The keyboard is up over this page (from the window's insets). */
    private var imeUp = false

    // ---------------------------------------------------------------- which keyboard is in use

    /** Android changes its keyboard a moment after its picker closes: the line follows the setting itself. */
    private val keyboardSetting = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refreshStatus()
    }

    override fun onStart() {
        super.onStart()
        for (k in listOf(Settings.Secure.DEFAULT_INPUT_METHOD, Settings.Secure.ENABLED_INPUT_METHODS))
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(k), false, keyboardSetting)
        refreshStatus()
    }

    override fun onStop() { contentResolver.unregisterContentObserver(keyboardSetting); super.onStop() }

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) refreshStatus() }

    /** This build grants the keyboard WRITE_SECURE_SETTINGS (adb pm grant; see CHECKLIST.md): it can then switch itself on. */
    private fun canSelectItself() = checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun refreshStatus() {
        val imm = getSystemService(InputMethodManager::class.java) ?: return
        val ours = imm.inputMethodList.firstOrNull { it.packageName == packageName } ?: return
        val enabled = imm.enabledInputMethodList.any { it.id == ours.id }
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val currentName = imm.inputMethodList.firstOrNull { it.id == current }?.loadLabel(packageManager)?.toString()
        when {
            current == ours.id -> {
                status.text = "In use"; statusButton.text = "Change"
                statusButton.setOnClickListener { imm.showInputMethodPicker() }
            }
            !enabled && !canSelectItself() -> {
                status.text = "Not turned on"; statusButton.text = "Turn on"
                statusButton.setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            }
            else -> {
                status.text = if (currentName != null) "Using $currentName" else "Another keyboard is in use"
                statusButton.text = "Use this one"
                statusButton.setOnClickListener { if (canSelectItself()) select(ours.id) else imm.showInputMethodPicker() }
            }
        }
    }

    /**
     * Turned on (if it was not) and made the keyboard in use, as the system's own `ime set` does. The list of turned-on
     * keyboards cannot be read as a setting by an app built for Android 14 and later, so it comes from the keyboard
     * manager; if Android refuses the write anyway, its own picker opens instead.
     */
    private fun select(id: String) {
        val imm = getSystemService(InputMethodManager::class.java) ?: return
        try {
            val cr = contentResolver
            val enabled = imm.enabledInputMethodList.map { it.id }
            if (id !in enabled) Settings.Secure.putString(cr, Settings.Secure.ENABLED_INPUT_METHODS, (enabled + id).joinToString(":"))
            Settings.Secure.putString(cr, Settings.Secure.DEFAULT_INPUT_METHOD, id)
        } catch (e: SecurityException) {
            imm.showInputMethodPicker()
        }
        refreshStatus()
    }

    // ---------------------------------------------------------------- pieces

    /** The page's title, the app's name in Montserrat Bold (bundled, assets/fonts, SIL Open Font License), set a little tight. */
    private fun wordmark() = TextView(this).apply {
        text = getString(com.bookedos.keyboard.R.string.app_name)
        typeface = runCatching { android.graphics.Typeface.createFromAsset(assets, "fonts/Montserrat-Bold.ttf") }.getOrDefault(android.graphics.Typeface.DEFAULT_BOLD)
        setTextColor(ink); textSize = 25f; letterSpacing = -0.02f; includeFontPadding = false; maxLines = 1
    }

    /** The app's name and version, who made it, and the credit the next-word table's licence asks for (assets/dict/NOTICE). */
    private fun about() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(0, dp(10f).toInt(), 0, dp(4f).toInt())
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        addView(text(getString(com.bookedos.keyboard.R.string.app_name), 18f))
        for (s in listOf("Version $version", "A BookedOS Development app, made in 2026", "Next words: Tatoeba (CC BY 2.0 FR)"))
            addView(text(s, 15f).apply { setPadding(0, dp(4f).toInt(), 0, 0) })
    }

    private fun text(s: String, sizeSp: Float, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = sizeSp; setTextColor(ink); typeface = if (bold) Tokens.LABEL else Tokens.TEXT
    }

    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56f).toInt() }
    private fun rowParams() = LinearLayout.LayoutParams(-1, -2)
    private fun gap(h: Float) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h).toInt()) }

    private fun box(fill: Int, stroke: Int, strokeDp: Float, radiusDp: Float = Tokens.CORNER) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radiusDp); setStroke(maxOf(1, Math.round(dp(strokeDp))), stroke)
    }

    private fun button(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 16f; typeface = Tokens.LABEL; setTextColor(ink); gravity = Gravity.CENTER
        background = box(paper, ink, 1.5f); setPadding(dp(18f).toInt(), dp(10f).toInt(), dp(18f).toInt(), dp(10f).toInt())
        minimumHeight = dp(48f).toInt(); minimumWidth = dp(96f).toInt()
        setOnClickListener { onClick() }
    }

    /** A label and a row of choices, the chosen one ink with paper on it. */
    private fun choices(label: String, names: List<String>, chosen: Int, onPick: (Int) -> Unit): View {
        val r = row()
        r.addView(text(label, 18f), LinearLayout.LayoutParams(0, -2, 1f))
        val group = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cells = names.mapIndexed { i, n ->
            TextView(this).apply {
                text = n; textSize = 15f; typeface = Tokens.LABEL; gravity = Gravity.CENTER
                setPadding(dp(14f).toInt(), 0, dp(14f).toInt(), 0); minimumHeight = dp(44f).toInt()
            }
        }
        fun paint(sel: Int) = cells.forEachIndexed { i, c ->
            c.setTextColor(if (i == sel) paper else ink); c.background = box(if (i == sel) ink else paper, ink, 1f)
        }
        cells.forEachIndexed { i, c ->
            c.setOnClickListener { paint(i); onPick(i) }
            group.addView(c, LinearLayout.LayoutParams(-2, dp(44f).toInt()).apply { if (i > 0) leftMargin = dp(6f).toInt() })
        }
        paint(chosen)
        r.addView(group)
        return r
    }

    private fun stepper(label: String): View {
        val r = row()
        r.addView(text(label, 18f), LinearLayout.LayoutParams(0, -2, 1f))
        val value = text("${prefs.heightPct}%", 17f).apply { gravity = Gravity.CENTER; minWidth = dp(64f).toInt() }
        fun step(d: Int) { prefs.heightPct = prefs.heightPct + d; value.text = "${prefs.heightPct}%" }
        r.addView(button("−") { step(-Prefs.HEIGHT_STEP) }.apply { minimumWidth = dp(52f).toInt() })
        r.addView(value)
        r.addView(button("+") { step(Prefs.HEIGHT_STEP) }.apply { minimumWidth = dp(52f).toInt() })
        return r
    }

    private fun toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit): View {
        val r = row()
        r.addView(text(label, 18f), LinearLayout.LayoutParams(0, -2, 1f))
        val t = Toggle(this, on, ink, paper)
        t.contentDescription = label
        t.setOnClickListener { t.on = !t.on; onChange(t.on) }
        r.addView(t, LinearLayout.LayoutParams(dp(56f).toInt(), dp(48f).toInt()))
        r.setOnClickListener { t.performClick() }
        return r
    }

    /** A switch drawn in ink: an outlined track, the knob at the left when off; filled, knob in paper at the right, when on. */
    private class Toggle(context: Context, initial: Boolean, private val ink: Int, private val paper: Int) : View(context) {
        var on = initial; set(v) { field = v; invalidate(); sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED) }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val d = context.resources.displayMetrics.density
        init { isClickable = true; isFocusable = true }
        override fun onDraw(c: Canvas) {
            val h = 26f * d; val w = 46f * d
            val r = RectF((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
            val sw = Math.round(1.5f * d).toFloat()
            p.style = if (on) Paint.Style.FILL else Paint.Style.STROKE; p.strokeWidth = sw; p.color = ink
            val rr = RectF(r); if (!on) rr.inset(sw / 2f, sw / 2f)
            c.drawRoundRect(rr, h / 2f, h / 2f, p)
            p.style = Paint.Style.FILL; p.color = if (on) paper else ink
            val k = h / 2f - 4f * d
            c.drawCircle(if (on) r.right - h / 2f else r.left + h / 2f, r.centerY(), k, p)
        }
        override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.Switch"; info.isCheckable = true; info.isChecked = on
        }
    }

}
