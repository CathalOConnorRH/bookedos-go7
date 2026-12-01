// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The volume panel, in place of Android's.
 *
 * SystemUI's dialog cannot be edited on this build (it is Google-signed), and it shows call and
 * ring volume on a device that makes no calls. The bridge opens this instead when a side button
 * is pressed with the stock volume mapping: the first press arrives as an intent extra and is
 * applied here, and while this panel is in front the rocker keys come straight to it, so a held
 * button repeats the way Android's own does.
 *
 * Collapsed, it is one vertical Media column at the right edge with a pull tab on its left; the
 * tab opens it to Media, Notifications, Alarm and System sounds side by side, each headed by its icon (System:
 * touch and keyboard sounds, which Android keeps at the ring level on this device). A long
 * press on minus mutes a stream (the button then shows the crossed speaker); a long press on plus
 * brings the level back to what it was. Nothing else. Black on white, big targets, no animation;
 * it closes itself three seconds after the last touch or key (five when expanded), or at once
 * on a tap outside the card.
 */
class VolumeActivity : Activity() {

    private class Row(val name: String, val stream: Int)
    private val rows = listOf(
        Row("Media", AudioManager.STREAM_MUSIC),
        Row("Notifications", AudioManager.STREAM_NOTIFICATION),
        Row("Alarm", AudioManager.STREAM_ALARM),
        // system sounds: touch, key clicks, charging, the screen lock (Android ties this stream to the ring level)
        Row("System", AudioManager.STREAM_SYSTEM),
    )
    private lateinit var audio: AudioManager
    private lateinit var card: LinearLayout
    private lateinit var columns: LinearLayout
    private lateinit var pull: Pull
    private var active = 0
    private var expanded = false
    private val handler = Handler(Looper.getMainLooper())
    private val closer = Runnable { finish() }
    /** The level each stream had before it was muted, kept across openings of the panel. */
    private val lastNonZero: IntArray get() = remembered

    /** The panel's size: every part of the card at 81% of its designed dp on the Go 7 (90%, then 10% less, 2026-11-20); its place on
     *  the screen is not scaled. The compact panel (narrow screens, the Palma) has its own sizes and keeps them. */
    private val SCALE get() = if (compact) 1f else 0.81f
    private fun dp(v: Int) = (v * resources.displayMetrics.density * SCALE).toInt()
    private fun rawDp(v: Int) = (v * resources.displayMetrics.density).toInt()
    /** The panel's two inks: black on white, or white on black in Dark theme ([Ink]). */
    private val ink get() = Ink.fg(this)
    private val paper get() = Ink.bg(this)

    private companion object {
        /** Process-wide, so a mute in one showing of the panel can be undone in the next. */
        val remembered = IntArray(4) { 3 }
    }
    /** A narrow screen (the Palma, 412 dp wide): every part of the panel smaller, about two thirds of the Go 7's height. */
    private val compact by lazy { resources.configuration.screenWidthDp < 480 }
    /** The control size: plus, minus and the bar's width. */
    private val BTN get() = if (compact) 40 else 48
    /** The bar's height. */
    private val BAR get() = if (compact) 150 else 240
    /** One column: the control plus padding each side. */
    private val COL_DP get() = if (compact) 52 else 64
    /** The pull tab on the card's left edge: wide enough to tap, narrow enough to read as a handle. */
    private val PULL_DP get() = if (compact) 24 else 30

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(0, 0)
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val host = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { finish() }
        }
        card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(if (compact) 16 else 22).toFloat(); setColor(paper); setStroke(dp(2), ink) }
            setPadding(0, dp(8), dp(10), dp(12))
            layoutParams = FrameLayout.LayoutParams(dp(COL_DP + 10 + PULL_DP), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = rawDp(72); rightMargin = rawDp(14)
            }
            isClickable = true      // taps on the card must not fall through to the closer
        }
        // the pull: a slim tab down the card's left edge, the side the panel grows from. Its
        // chevron points left when there is more to show and right when the panel can fold back.
        pull = Pull(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(PULL_DP), ViewGroup.LayoutParams.MATCH_PARENT)
            setOnClickListener { expanded = !expanded; if (!expanded) active = 0; render(); arm() }
        }
        card.addView(pull)
        columns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        card.addView(columns)
        host.addView(card)
        setContentView(host)
        // Theme.Translucent does not draw its own bar backgrounds, so the system paints the status
        // and navigation bars opaque black over whatever app is underneath. Lay this window out
        // edge to edge and draw the bars ourselves, transparent, with dark icons over the white app.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        val lightBars = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.decorView.windowInsetsController?.setSystemBarsAppearance(if (Ink.night(this)) 0 else lightBars, lightBars)   /* light icons over a dark app in Dark theme */

        render()
        val dir = intent.getIntExtra("dir", 0)
        if (dir != 0) adjust(dir)
        arm()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        val dir = intent.getIntExtra("dir", 0)
        if (dir != 0) adjust(dir)
        arm()
    }

    private fun arm() { handler.removeCallbacks(closer); handler.postDelayed(closer, if (expanded) 5000 else 3000) }

    override fun onPause() { super.onPause(); handler.removeCallbacks(closer); finish() }

    private fun adjust(dir: Int) {
        val r = rows[active]
        val max = audio.getStreamMaxVolume(r.stream)
        val cur = audio.getStreamVolume(r.stream)
        val next = (cur + dir).coerceIn(0, max)
        if (next != cur) audio.setStreamVolume(r.stream, next, 0)
        render()
    }

    private fun setLevel(i: Int, level: Int) {
        val r = rows[i]
        audio.setStreamVolume(r.stream, level.coerceIn(0, audio.getStreamMaxVolume(r.stream)), 0)
        render()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> { adjust(+1); arm(); return true }
            KeyEvent.KEYCODE_VOLUME_DOWN -> { adjust(-1); arm(); return true }
            KeyEvent.KEYCODE_BACK -> { finish(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) true else super.onKeyUp(keyCode, event)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean { arm(); return super.dispatchTouchEvent(ev) }

    /** A framed square holding either a label or a glyph; tap and long press are separate acts. */
    private fun squareButton(label: String?, size: Int, onLong: (() -> Unit)? = null, onClick: () -> Unit) = FrameLayout(this).apply {
        background = GradientDrawable().apply { cornerRadius = dp(if (compact) 10 else 12).toFloat(); setColor(paper); setStroke(dp(2), ink) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        if (label != null) addView(TextView(this@VolumeActivity).apply {
            text = label; textSize = (if (compact) 17f else 20f) * SCALE; setTextColor(ink); gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }) else addView(SpeakerIcon(this@VolumeActivity, muted = true).apply {
            layoutParams = FrameLayout.LayoutParams(dp(size - 12), dp(size - 16), Gravity.CENTER)
        })
        setOnClickListener { onClick(); arm() }
        if (onLong != null) setOnLongClickListener { onLong(); arm(); true }
    }

    /** One vertical control: plus on top, the bar, minus, then the name and mute. */
    private fun column(i: Int): LinearLayout {
        val r = rows[i]
        val sel = i == active
        val max = audio.getStreamMaxVolume(r.stream)
        val cur = audio.getStreamVolume(r.stream)
        if (cur > 0) lastNonZero[i] = cur
        // System sounds show their own steps (7): a press there moves exactly one cell (2026-11-20)
        val cells = if (r.stream == AudioManager.STREAM_SYSTEM) max else audio.getStreamMaxVolume(rows[0].stream)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            val pad = if (compact) 6 else 8
            setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
            layoutParams = LinearLayout.LayoutParams(dp(COL_DP), ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i > 0) leftMargin = dp(8) }
            setOnClickListener { active = i; render(); arm() }
            // the stream's icon heads the column: note, bell, clock. The active one is drawn heavier.
            addView(StreamIcon(this@VolumeActivity, i, sel).apply {
                contentDescription = r.name
                layoutParams = LinearLayout.LayoutParams(dp(BTN), dp(if (compact) 28 else 36)).apply { bottomMargin = dp(2) }
                setOnClickListener { active = i; render(); arm() }
            })
            // long press on plus restores the level held before a mute; the button itself never changes
            addView(squareButton("+", BTN, onLong = { active = i; if (cur == 0) setLevel(i, lastNonZero[i].coerceAtLeast(1)) }) { active = i; setLevel(i, cur + 1) })
            // every bar shows the same number of cells as Media's, so Alarm and Notifications (7 steps)
            // look like Media (25 steps) instead of a stack of fat blocks; the level maps proportionally
            addView(VBar(this@VolumeActivity, cur, max, cells) { level -> active = i; setLevel(i, level); arm() }.apply {
                layoutParams = LinearLayout.LayoutParams(dp(BTN), dp(BAR)).apply { topMargin = dp(if (compact) 6 else 8); bottomMargin = dp(if (compact) 6 else 8) }
            })
            // long press on minus mutes; while muted the button shows the crossed speaker instead of the sign
            addView(squareButton(if (cur == 0) null else "−", BTN, onLong = { active = i; setLevel(i, 0) }) { active = i; setLevel(i, cur - 1) })
        }
    }

    private fun render() {
        // The card's width is set per state rather than wrapped: wrapped, the frame kept the
        // collapsed width on expansion and squeezed the second column to a sliver.
        // expanded, the pull is gone: the panel folds back on its own, or on a tap outside the card
        val pullW = if (expanded) 0 else PULL_DP
        // width = columns + right pad + either the pull (collapsed) or a matching left pad (expanded)
        (card.layoutParams as FrameLayout.LayoutParams).width = dp((if (expanded) rows.size * COL_DP + (rows.size - 1) * 8 + 10 else COL_DP) + 10 + pullW)
        card.setPadding(if (expanded) dp(10) else 0, dp(8), dp(10), dp(12))
        (pull.layoutParams as LinearLayout.LayoutParams).width = dp(pullW)
        card.requestLayout()
        columns.removeAllViews()
        if (expanded) for (i in rows.indices) columns.addView(column(i))
        else columns.addView(column(0))
        pull.back = expanded; pull.invalidate()
    }
    /** The drawer pull: a bare chevron centred in the tab, left to open, right to fold back. */
    private class Pull(ctx: Context) : View(ctx) {
        var back = false
        private val d = ctx.resources.displayMetrics.density
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Ink.fg(ctx); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 2.75f * d
        }
        private val path = android.graphics.Path()
        override fun onDraw(c: Canvas) {
            val cx = width / 2f; val cy = height / 2f
            val half = 8f * d; val depth = 5f * d
            val tip = if (back) cx + depth / 2f else cx - depth / 2f
            val tail = if (back) cx - depth / 2f else cx + depth / 2f
            path.rewind(); path.moveTo(tail, cy - half); path.lineTo(tip, cy); path.lineTo(tail, cy + half)
            c.drawPath(path, line)
        }
    }

    /** Stream glyphs on a 40-unit grid: 0 a music note, 1 a bell, 2 an alarm clock, 3 a gear (system sounds). Heavier when active. */
    private class StreamIcon(ctx: Context, private val kind: Int, private val active: Boolean) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Ink.fg(ctx); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            strokeWidth = (if (active) 3f else 2f) * d
        }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ink.fg(ctx); style = Paint.Style.FILL }
        /** the gear's own strokes, fixed: the active weight (3 dp) filled its small ring and hub into a blob. Teeth
         *  short, square-ended and heavier than the ring, so they read as teeth, not rays; active, the ring is a little heavier. */
        private val gear = Paint(line).apply { strokeWidth = (if (active) 2.4f else 2f) * d }
        private val tooth = Paint(line).apply { strokeCap = Paint.Cap.BUTT; strokeWidth = 4.4f * d }
        private val path = android.graphics.Path()
        override fun onDraw(c: Canvas) {
            val u = height / 40f; val cx = width / 2f; val cy = height / 2f
            path.rewind()
            when (kind) {
                0 -> { // note: stem with a flag, head at the foot
                    c.drawCircle(cx - 4 * u, cy + 8 * u, 5 * u, ink)
                    c.drawLine(cx + 1 * u, cy + 8 * u, cx + 1 * u, cy - 12 * u, line)
                    path.moveTo(cx + 1 * u, cy - 12 * u); path.quadTo(cx + 8 * u, cy - 10 * u, cx + 10 * u, cy - 3 * u)
                    c.drawPath(path, line)
                }
                1 -> { // bell: dome with a lip, clapper below
                    path.moveTo(cx - 11 * u, cy + 6 * u); path.lineTo(cx - 8 * u, cy + 2 * u); path.lineTo(cx - 8 * u, cy - 4 * u)
                    path.quadTo(cx - 8 * u, cy - 13 * u, cx, cy - 13 * u); path.quadTo(cx + 8 * u, cy - 13 * u, cx + 8 * u, cy - 4 * u)
                    path.lineTo(cx + 8 * u, cy + 2 * u); path.lineTo(cx + 11 * u, cy + 6 * u); path.close()
                    c.drawPath(path, line)
                    c.drawLine(cx - 3 * u, cy + 10 * u, cx + 3 * u, cy + 10 * u, line)
                }
                3 -> { // gear: a ring with eight teeth round a hub
                    c.drawCircle(cx, cy, 9 * u, gear); c.drawCircle(cx, cy, 3.5f * u, gear)
                    for (k in 0 until 8) {
                        val a = Math.toRadians(k * 45.0); val ca = Math.cos(a).toFloat(); val sa = Math.sin(a).toFloat()
                        c.drawLine(cx + 9 * u * ca, cy + 9 * u * sa, cx + 13 * u * ca, cy + 13 * u * sa, tooth)
                    }
                }
                else -> { // alarm clock: face, hands, two ears
                    c.drawCircle(cx, cy + 1 * u, 11 * u, line)
                    c.drawLine(cx, cy + 1 * u, cx, cy - 5 * u, line); c.drawLine(cx, cy + 1 * u, cx + 4 * u, cy + 4 * u, line)
                    c.drawLine(cx - 8 * u, cy - 10 * u, cx - 12 * u, cy - 6 * u, line); c.drawLine(cx + 8 * u, cy - 10 * u, cx + 12 * u, cy - 6 * u, line)
                }
            }
        }
    }

    /** A speaker glyph drawn by hand: body and cone, then sound waves, or a cross when muted. */
    private class SpeakerIcon(ctx: Context, private val muted: Boolean) : View(ctx) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ink.fg(ctx); style = Paint.Style.FILL }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ink.fg(ctx); style = Paint.Style.STROKE; strokeWidth = 3f; strokeCap = Paint.Cap.ROUND }
        private val path = android.graphics.Path()
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val u = h / 40f                       // the glyph is designed on a 40-unit grid
            val cx = w / 2f - 4 * u; val cy = h / 2f
            path.rewind()
            path.moveTo(cx - 9 * u, cy - 4 * u); path.lineTo(cx - 4 * u, cy - 4 * u); path.lineTo(cx + 2 * u, cy - 10 * u)
            path.lineTo(cx + 2 * u, cy + 10 * u); path.lineTo(cx - 4 * u, cy + 4 * u); path.lineTo(cx - 9 * u, cy + 4 * u); path.close()
            c.drawPath(path, ink)
            if (muted) {
                c.drawLine(cx + 6 * u, cy - 6 * u, cx + 16 * u, cy + 6 * u, line)
                c.drawLine(cx + 16 * u, cy - 6 * u, cx + 6 * u, cy + 6 * u, line)
            } else {
                val r1 = android.graphics.RectF(cx - 2 * u, cy - 6 * u, cx + 10 * u, cy + 6 * u)
                val r2 = android.graphics.RectF(cx - 2 * u, cy - 11 * u, cx + 16 * u, cy + 11 * u)
                c.drawArc(r1, -45f, 90f, false, line)
                c.drawArc(r2, -45f, 90f, false, line)
            }
        }
    }

    /** The level as a stack of cells filled from the bottom; a tap or a drag sets the level. */
    private class VBar(ctx: Context, private val cur: Int, private val max: Int, private val cells: Int, private val onPick: (Int) -> Unit) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ink.fg(ctx); style = Paint.Style.FILL }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ink.fg(ctx); style = Paint.Style.STROKE; strokeWidth = 2f }
        override fun onDraw(c: Canvas) {
            val n = if (cells > 0) cells else max; if (n <= 0 || max <= 0) return
            val lit = if (cur <= 0) 0 else (cur.toFloat() / max * n + 0.5f).toInt().coerceIn(1, n)
            val gap = 3f; val h = (height - gap * (n - 1)) / n
            val left = width * 0.2f; val right = width * 0.8f
            for (k in 0 until n) {
                val top = height - (k + 1) * h - k * gap
                if (k < lit) c.drawRect(left, top, right, top + h, fill) else c.drawRect(left + 1, top + 1, right - 1, top + h - 1, edge)
            }
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                val level = (((height - e.y) / height) * max + 0.5f).toInt().coerceIn(0, max)
                onPick(level)
            }
            return true
        }
    }
}
