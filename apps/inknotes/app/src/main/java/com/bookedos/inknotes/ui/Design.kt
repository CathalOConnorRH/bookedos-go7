// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.inknotes.ui

import android.widget.EditText

import com.bookedos.inknotes.data.label

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * BookedOS Notes v2 house style, taken from the design project rather than invented here.
 *
 * Two things about this panel decide the whole look and they are both hardware, not taste. There is
 * no color, so every state has to read as fill or outline. And an update costs about 100 ms, so
 * nothing animates and nothing moves that did not have to.
 *
 * The design is drawn at 632 x 840 dp, which is exactly the Go 7's 1264 x 1680 at 2x, so the
 * measurements below are the design's own numbers with no rescaling.
 *
 * Icons are drawn here rather than bundled. Material Symbols would be a 300 KB font for sixteen
 * glyphs, and on a monochrome panel a hairline geometric set at a known stroke width reads better
 * than a variable font we cannot tune. Each one is 24 units square and scales to whatever size the
 * caller asks for.
 */
object Design {

    // ------------------------------------------------------------------ color

    /** Text, strokes, and the fill of anything selected. Not pure black: the design's own value. */
    var INK = 0xFF0A0A09.toInt()

    /** The writing surface, and the only thing allowed to be pure white. */
    var PAPER = 0xFFFFFFFF.toInt()

    /** Header and tool rail. A half step off the paper so the writing area reads as the subject. */
    var CHROME = 0xFFFAFAF8.toInt()

    /** Every rule and divider in the app is this, one pixel, and nothing heavier. */
    var HAIRLINE = 0xFFE4E2DD.toInt()

    /**
     * Where grey is the message rather than a tone: a language that cannot be picked, a page the
     * conversion skipped, a switch that is off, the placeholder in an empty field.
     *
     * Never for text or an icon a person is meant to read (2026-09-23). This panel has no
     * grey. It dithers one, and at the sizes this app uses the dither pattern is most of the
     * letter, so a quieter tone reads as a worse print rather than as a lower rank. Everything
     * meant to be read is INK, and rank is carried by size, weight and position instead.
     *
     * There used to be a middle step at #8D8B84 for "Saved", timestamps and the meta line under a
     * title. Nothing uses it now and nothing should: on the Ink engine screen one paragraph in ink
     * beside two in that grey made the grey ones look misprinted, not secondary.
     */
    var TERTIARY = 0xFFA9A7A1.toInt()

    /** Undo and redo when their stack is empty. Still legible, clearly not pressable. */
    var DISABLED = 0xFFC6C4BE.toInt()

    /** The selected nib's background. The one fill that is neither ink nor paper. */
    var CHIP = 0xFFEEECE8.toInt()

    /**
     * Black paper, white ink, and the greys re-derived for them (2026-11-14: "a dark mode for notes would be great"),
     * the reader's dark palette. Set before any view of a screen is built (App: each Activity before its onCreate), from the
     * device's Dark theme. The page itself is drawn black on white and shown inverted (NoteCanvasView), so saved pages,
     * thumbnails and exports stay black on white.
     */
    var dark = false; private set
    fun setDark(on: Boolean) {
        dark = on
        com.bookedos.inknotes.epd.Palette.dark = on
        if (on) {
            INK = 0xFFFFFFFF.toInt(); PAPER = 0xFF000000.toInt(); CHROME = 0xFF0C0C0C.toInt(); HAIRLINE = 0xFF2A2A2A.toInt()
            TERTIARY = 0xFF7A7A76.toInt(); DISABLED = 0xFF4A4A48.toInt(); CHIP = 0xFF202020.toInt()
            SHEET_EDGE = 0xFF3A3A3A.toInt(); ROW_RULE = 0xFF1E1E1E.toInt(); OUTLINE = 0xFF3C3C3A.toInt(); FIELD = 0xFF161616.toInt()
        } else {
            INK = 0xFF0A0A09.toInt(); PAPER = 0xFFFFFFFF.toInt(); CHROME = 0xFFFAFAF8.toInt(); HAIRLINE = 0xFFE4E2DD.toInt()
            TERTIARY = 0xFFA9A7A1.toInt(); DISABLED = 0xFFC6C4BE.toInt(); CHIP = 0xFFEEECE8.toInt()
            SHEET_EDGE = 0xFFD6D4CE.toInt(); ROW_RULE = 0xFFEEECE8.toInt(); OUTLINE = 0xFFCFCDC7.toInt(); FIELD = 0xFFF2F0EC.toInt()
        }
    }

    /** For a layer of black-drawn ink (the stroke renderer's) shown on dark notes: each channel to 255 minus itself. */
    val inkInvert = android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)) }

    // ------------------------------------------------------------------ measurement

    const val HEADER_DP = 56f
    const val RAIL_DP = 54f
    const val TAP_DP = 48f          // the smallest thing that can be hit while holding a stylus
    const val TOOL_W_DP = 44f
    const val TOOL_H_DP = 40f
    const val NIB_W_DP = 34f
    const val TOOL_RADIUS_DP = 9f

    fun dp(ctx: Context, v: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics
    ).toInt()

    fun dpf(ctx: Context, v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics
    )

    // ------------------------------------------------------------------ icons

    /**
     * The icon set, drawn as paths in a 24 x 24 box.
     *
     * Outlined at one weight in design units (DesignIconPaths.STROKE_UNITS), so every size has the same visual weight.
     * Anything thinner disappears into the panel's own texture once A2 has been over it.
     */
    enum class Icon { ZOOM, BACK, CHEVRON_DOWN, BOLT, SHARE, MORE, PEN, MARKER, ERASER, LASSO, TEXT,
        UNDO, REDO, COPY, MOVE, MOVE_DOWN, DELETE, PIN, CHECK, SEARCH, ADD, PAGES, SETTINGS,
        CLOSE, SAVE, CHEVRON_RIGHT, FOLDER, PDF, SORT, NOTE, ARROW_UP, ARROW_DOWN }

    /** Paths that are stroked, and the dots that are filled: DesignIconPaths. */
    private fun strokePath(icon: Icon): Path? = DesignIconPaths.strokePath(icon)
    private fun fillPath(icon: Icon): Path? = DesignIconPaths.fillPath(icon)

    /**
     * An icon at a given size and color.
     *
     * The stroke is scaled with the icon rather than fixed, so a 15 dp pin and a 22 dp back arrow
     * have the same visual weight. Anti-aliasing is on: the chrome is redrawn by Android with a
     * quality waveform, not by the ink path, so it gets the panel's full gray range.
     */
    class IconDrawable(private val icon: Icon, private val sizePx: Int, private var tint: Int,
                       private val strokeUnits: Float = DesignIconPaths.STROKE_UNITS) : Drawable() {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        override fun getIntrinsicWidth() = sizePx
        override fun getIntrinsicHeight() = sizePx

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = minOf(b.width(), b.height()) / 24f
            if (s <= 0f) return
            stroke.color = tint; fill.color = tint
            stroke.strokeWidth = strokeUnits   /* in design units: the canvas.scale below sets the physical width once (it was strokeUnits * s, scaled twice, so the weight grew with the square of the size) */
            val save = canvas.save()
            canvas.translate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f)
            canvas.scale(s, s)
            strokePath(icon)?.let { canvas.drawPath(it, stroke) }
            fillPath(icon)?.let { canvas.drawPath(it, fill) }
            canvas.restoreToCount(save)
        }

        fun recolor(c: Int) { if (c != tint) { tint = c; invalidateSelf() } }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("deprecated in Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    // ------------------------------------------------------------------ components

    /**
     * A round-cornered icon button.
     *
     * Selection inverts it: ink fill, paper glyph. That is one update and reads at arm's length,
     * where a tint change or a shadow would read as nothing at all.
     */
    class IconButton(
        ctx: Context, val icon: Icon, sizeDp: Float = 21f,
        wDp: Float = TOOL_W_DP, hDp: Float = TOOL_H_DP
    ) : ImageView(ctx) {
        private val glyph = IconDrawable(icon, dp(ctx, sizeDp), INK)
        private var on = false
        private var enabledTint = INK

        init {
            setImageDrawable(glyph)
            scaleType = ScaleType.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(ctx, wDp), dp(ctx, hDp))
            isClickable = true
            isFocusable = true
            setSelectedState(false)
        }

        fun setSelectedState(v: Boolean) {
            on = v
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(context, TOOL_RADIUS_DP)
                setColor(if (v) INK else Color.TRANSPARENT)
            }
            glyph.recolor(if (v) PAPER else enabledTint)
        }

        /** Undo and redo go gray rather than vanishing, so the rail keeps its shape. */
        private var available: Boolean? = null
        fun setAvailable(v: Boolean) {
            if (available == v) return   // a re-tint invalidates: this is called on every pen-up, and a rail frame per stroke is a panel update per stroke
            available = v
            enabledTint = if (v) INK else DISABLED
            isEnabled = v
            if (!on) glyph.recolor(enabledTint)
        }

        /** For the inverted select rail, where the whole bar is ink and the glyphs are paper. */
        fun setOnDark() {
            enabledTint = PAPER
            glyph.recolor(PAPER)
        }
    }

    /** The nib sizes, shown as the dot they will actually draw rather than as a number. */
    class NibButton(ctx: Context, val nibIndex: Int, private val dotDp: Float) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK }
        private var on = false
        /** The brush the pen lays down: the size is drawn as a short stroke of it, not a plain dot. */
        var brush: com.bookedos.inknotes.ink.Tool? = null
            set(v) { if (field != v) { field = v; sample = null; invalidate() } }
        private val renderer = com.bookedos.inknotes.ink.StrokeRenderer()
        private var sample: com.bookedos.inknotes.ink.Stroke? = null

        init {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, NIB_W_DP), dp(ctx, TOOL_H_DP))
            isClickable = true
            setSelectedState(false)
        }

        fun setSelectedState(v: Boolean) {
            on = v
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(context, TOOL_RADIUS_DP)
                setColor(Color.TRANSPARENT)
                if (v) setStroke(dp(context, 2f), INK)   /* 2026-09-21: a black outline, not the light grey chip: the grey box ghosted on every size change */
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val b = brush
            val r = dpf(context, dotDp) / 2f
            if (b == null) { canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, r, paint); return }
            // the same dot, in the brush's own material: grain for the dry media, a blur for the
            // soft round, a wash for pressure opacity, plain ink for the rest
            val st = sample ?: run {
                val cx = getWidth() / 2f; val cy = getHeight() / 2f
                val pts = floatArrayOf(cx - 0.01f, cy, 0.54f, 0f, cx + 0.01f, cy, 0.54f, 8f)
                com.bookedos.inknotes.ink.Stroke.of(1L, b, 1f, pts).also { sample = it }
            }
            // the renderer draws ink black, as on the page: inverted on dark notes, as the page is shown
            val sc = if (dark) canvas.saveLayer(null, inkInvert) else -1
            renderer.drawDot(canvas, st, getWidth() / 2f, getHeight() / 2f, r)
            if (sc >= 0) canvas.restoreToCount(sc)
        }
    }

    // ------------------------------------------------------------------ building blocks

    fun hairline(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(HAIRLINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    /** A vertical hairline, the one used between the tools and the nibs. */
    fun vrule(ctx: Context, heightDp: Float = 26f, marginDp: Float = 10f): View = View(ctx).apply {
        setBackgroundColor(HAIRLINE)
        layoutParams = LinearLayout.LayoutParams(1, dp(ctx, heightDp)).apply {
            leftMargin = dp(ctx, marginDp); rightMargin = dp(ctx, marginDp)
            gravity = Gravity.CENTER_VERTICAL
        }
    }

    fun spacer(ctx: Context): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
    }

    fun bar(ctx: Context, heightDp: Float, bg: Int, padLeftDp: Float = 0f, padRightDp: Float = 0f):
        LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(bg)
        setPadding(dp(ctx, padLeftDp), 0, dp(ctx, padRightDp), 0)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, heightDp)
        )
    }

    private val brandFaces = HashMap<String, android.graphics.Typeface>()
    /** The wordmark's faces (Montserrat, bundled): "Bold" for the first word, "Regular" for the second. */
    fun brandTypeface(ctx: Context, weight: String = "Bold"): android.graphics.Typeface =
        brandFaces.getOrPut(weight) { try { android.graphics.Typeface.createFromAsset(ctx.assets, "fonts/Montserrat-$weight.ttf") } catch (_: Exception) { if (weight == "Bold") android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT } }

    /** "Booked" bold, the second word regular, in the boot logo's lettering. */
    fun brandText(ctx: Context, first: String, second: String): CharSequence =
        android.text.SpannableString(first + second).apply {
            setSpan(android.text.style.TypefaceSpan(brandTypeface(ctx, "Bold")), 0, first.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.TypefaceSpan(brandTypeface(ctx, "Regular")), first.length, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    fun text(ctx: Context, s: String, sizeSp: Float, weight: Int = 400, color: Int = INK): TextView =
        TextView(ctx).apply {
            text = s
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            typeface = android.graphics.Typeface.create(
                android.graphics.Typeface.SANS_SERIF,
                if (weight >= 500) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
            )
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
        }

    /**
     * The "Ink paused" pill.
     *
     * It is not decoration. Every sheet in this app covers the writing rectangle, and when that
     * happens the app withdraws its pad_rect so the daemon stops painting raw pen straight to the
     * panel. The pill is the honest report of that, and "Saved" is what shows the rest of the time.
     */
    fun pausedPill(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(ctx, 10f), 0, dp(ctx, 10f), 0)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(ctx, 15f)
            setColor(INK)
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, 30f)
        )
        addView(ImageView(ctx).apply {
            setImageDrawable(IconDrawable(Icon.BOLT, dp(ctx, 15f), PAPER))
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 15f), dp(ctx, 15f)).apply {
                rightMargin = dp(ctx, 6f)
            }
        })
        addView(text(ctx, "Ink paused", 11.5f, 500, PAPER))
    }

    // ------------------------------------------------------------------ sheets

    /** The one border the design uses that is not the hairline: the lip of a sheet. */
    var SHEET_EDGE = 0xFFD6D4CE.toInt()

    /** The lighter rule used between rows inside a sheet. */
    var ROW_RULE = 0xFFEEECE8.toInt()

    /** The outline on an unselected segment or an outline button. */
    var OUTLINE = 0xFFCFCDC7.toInt()

    /**
     * A sheet.
     *
     * It fills the screen and is clickable, so nothing behind it can be drawn on or tapped while it
     * is up. That matters more here than in most apps: the daemon paints from the digitizer without
     * knowing a sheet exists, so the view being on top is not by itself enough. The caller pairs
     * this with withdrawing pad_rect, and the header says "Ink paused" while it is open.
     */
    class Sheet(ctx: Context, title: String, onClose: () -> Unit) : FrameLayout(ctx) {

        /** Rows go in here. */
        val content: LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        init {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = true      // swallow everything aimed at the paper underneath
            val panel = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(PAPER)
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
            }
            panel.addView(View(ctx).apply {
                setBackgroundColor(SHEET_EDGE)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            })
            val head = bar(ctx, 58f, PAPER, 20f, 6f)
            head.addView(text(ctx, title, 17f, 500).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            head.addView(IconButton(ctx, Icon.CLOSE, 22f, TAP_DP, TAP_DP).apply {
                setOnClickListener { onClose() }
            })
            panel.addView(head)
            panel.addView(hairline(ctx))
            panel.addView(content)
            addView(panel)
        }
    }

    /** The segmented control the design uses for every "which of these" choice. */
    fun segmented(ctx: Context, labels: List<String>, selected: Int, onPick: (Int) -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44f)
            ).apply {
                leftMargin = dp(ctx, 20f); rightMargin = dp(ctx, 20f); topMargin = dp(ctx, 18f)
            }
            labels.forEachIndexed { i, label ->
                val on = i == selected
                addView(text(ctx, label, 12.5f, 500, if (on) PAPER else INK).apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        setColor(if (on) INK else PAPER)
                        setStroke(1, if (on) INK else OUTLINE)
                        val r = dpf(ctx, 8f)
                        cornerRadii = when (i) {
                            0 -> floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
                            labels.size - 1 -> floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                            else -> FloatArray(8)
                        }
                    }
                    setOnClickListener { onPick(i) }
                })
            }
        }

    /** A section label inside a sheet: "Format", "Default Paper", and so on. In ink: mid-grey dithers into grain here (2026-09-22). */
    fun sectionLabel(ctx: Context, s: String): TextView =
        text(ctx, s, 15f, 600, INK).apply {   /* the size of the rows it heads, not smaller than them (2026-09-22) */
            setPadding(dp(ctx, 20f), dp(ctx, 20f), dp(ctx, 20f), dp(ctx, 10f))
        }

    /**
     * A choice row: a check slot that stays reserved whether or not it is ticked, a title with a
     * subtitle under it, and a value on the right. The slot is reserved on purpose, so picking a
     * different row does not shift every title sideways by 22 dp.
     */
    fun choiceRow(
        ctx: Context, title: String, hint: String, value: String, checked: Boolean, onPick: () -> Unit
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(ctx, 20f), 0, dp(ctx, 20f), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 62f))
        setOnClickListener { onPick() }
        addView(ImageView(ctx).apply {
            if (checked) setImageDrawable(IconDrawable(Icon.CHECK, dp(ctx, 20f), INK))
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 22f), dp(ctx, 20f)).apply {
                rightMargin = dp(ctx, 14f)
            }
        })
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(text(ctx, title, 15f))
            if (hint.isNotEmpty()) addView(text(ctx, hint, 12.5f, 400, INK).apply {
                setPadding(0, dp(ctx, 4f), 0, 0)
            })
        })
        if (value.isNotEmpty()) addView(text(ctx, value, 13f, 400, INK))
    }

    /** A row with a switch. The track fills when on, which is the only state change on the panel. */
    fun switchRow(ctx: Context, label: String, on: Boolean, enabled: Boolean, onToggle: () -> Unit):
        LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(ctx, 20f), 0, dp(ctx, 20f), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 58f))
        if (enabled) setOnClickListener { onToggle() }
        addView(text(ctx, label, 15f, 400, if (enabled) INK else TERTIARY).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 48f), dp(ctx, 28f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(ctx, 14f)
                setColor(if (on) INK else PAPER)
                setStroke(1, if (on) INK else OUTLINE)
            }
            addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (on) PAPER else TERTIARY)
                }
                layoutParams = FrameLayout.LayoutParams(dp(ctx, 20f), dp(ctx, 20f), Gravity.CENTER_VERTICAL).apply {
                    leftMargin = dp(ctx, if (on) 23f else 3f)
                }
            })
        })
    }

    /** The two buttons at the foot of a sheet: one outlined, one filled. */
    fun pillButton(ctx: Context, label: String, icon: Icon, filled: Boolean, onClick: () -> Unit):
        LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 52f), 1f)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(ctx, 26f)
            setColor(if (filled) INK else PAPER)
            if (!filled) setStroke(1, OUTLINE)
        }
        setOnClickListener { onClick() }
        addView(ImageView(ctx).apply {
            setImageDrawable(IconDrawable(icon, dp(ctx, 19f), if (filled) PAPER else INK))
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 19f), dp(ctx, 19f)).apply {
                rightMargin = dp(ctx, 8f)
            }
        })
        addView(text(ctx, label, 14.5f, 500, if (filled) PAPER else INK))
    }

    /** The closing line of a sheet: what the button you are about to press actually does. In ink, like every other line: grey dithers into grain on this panel. */
    fun sheetNote(ctx: Context, s: String): TextView =
        text(ctx, s, 12.5f, 400, INK).apply {
            setPadding(dp(ctx, 20f), 0, dp(ctx, 20f), dp(ctx, 18f))
            setLineSpacing(0f, 1.5f)
            gravity = Gravity.START
        }

    /** A rule between rows inside a sheet, lighter than the hairline that separates regions. */
    fun rowRule(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(ROW_RULE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    /**
     * A card in the middle of the screen, the app's own dialog (2026-09-21: "match the style of the new
     * note modal"). Title, then any of: a line of text, a text field, a view, a list of options, and a row of
     * pill buttons. No dim behind, no animation: both are extra frames on the panel for nothing. Option and
     * button handlers return true when they open another card or screen, false when the card was the end of
     * it; in the second case, and on Cancel or Back, [onClosed] runs so the screen under the card can be
     * repainted clean (the daemon's partial pass leaves the card's outline behind).
     */
    class Card(private val act: android.app.Activity, title: String, private val onShown: (() -> Unit)? = null, private val onClosed: () -> Unit) {
        private val d = android.app.Dialog(act)
        private val body: LinearLayout
        private var chained = false
        private fun dp(v: Float) = dp(act, v)
        init {
            d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            body = LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply { cornerRadius = dpf(act, 16f); setColor(PAPER); setStroke(dp(2f), INK) }
                setPadding(dp(22f), dp(18f), dp(22f), dp(16f))
            }
            body.addView(text(act, title, 18f, 500).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        }
        /** A line under the title, in secondary: what is about to happen, or what this is. */
        /* Everything on a card is ink: mid-grey type dithers into grain on this panel (2026-09-21) */
        fun note(s: String): Card { body.addView(text(act, s, 14f, 400, INK).apply { setPadding(0, dp(10f), 0, 0); setLineSpacing(0f, 1.3f) }); return this }
        /** A small label over a field or a picker. */
        fun label(s: String): Card { body.addView(text(act, s, 12.5f, 500, INK).apply { setPadding(0, dp(16f), 0, dp(6f)) }); return this }
        fun field(initial: String, hint: String): EditText {
            val e = EditText(act).apply {
                setTextColor(INK); setHintTextColor(INK); this.hint = hint
                setText(initial); setSelection(text.length)
                textSize = 16f; isSingleLine = true; isCursorVisible = false
                background = GradientDrawable().apply { cornerRadius = dpf(act, 10f); setColor(PAPER); setStroke(dp(1.5f), OUTLINE) }
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            }
            body.addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return e
        }
        fun content(v: View): Card { body.addView(v); return this }
        /**
         * Tappable rows, a rule between them. The handler gets the index; true means it opened something else.
         * [emphasis] rows (Delete, Remove) are set in the same ink but a shade heavier, not in red: this panel has no red.
         */
        fun options(labels: List<String>, emphasis: Set<Int> = emptySet(), onPick: (Int) -> Boolean): Card {
            val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10f), 0, 0) }
            for ((i, l) in labels.withIndex()) {
                if (i > 0) list.addView(rowRule(act))
                list.addView(text(act, l, 15.5f, if (i in emphasis) 600 else 400).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4f), 0, dp(4f), 0)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50f))
                    isClickable = true; setOnClickListener { chained = true; d.dismiss(); if (!onPick(i)) onClosed() }
                })
            }
            body.addView(list)
            return this
        }
        /** Buttons at the foot, right-aligned: outlined ones first, the filled one last. */
        fun buttons(vararg b: Triple<String, Boolean, () -> Boolean>): Card {
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(16f), 0, 0) }
            row.addView(spacer(act))
            for ((label, filled, f) in b) row.addView(text(act, label, 14.5f, 500, if (filled) PAPER else INK).apply {
                gravity = Gravity.CENTER; setPadding(dp(20f), 0, dp(20f), 0)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42f)).apply { leftMargin = dp(10f) }
                background = GradientDrawable().apply { cornerRadius = dpf(act, 21f); setColor(if (filled) INK else PAPER); setStroke(dp(1.5f), INK) }
                isClickable = true; setOnClickListener { chained = true; d.dismiss(); if (!f()) onClosed() }
                made.add(this)
            })
            body.addView(row)
            return this
        }
        private val made = ArrayList<TextView>()
        /** The buttons [buttons] made, in the order given: for a label or a state that changes while the card is up. */
        val buttonViews: List<TextView> get() = made
        /**
         * Closes the card from code. [chained] when another card is taking its place, so the screen under it is
         * not repainted for a card that is still covering it.
         */
        fun dismiss(chained: Boolean = false) { this.chained = chained; d.dismiss() }
        fun cancel(label: String = "Cancel"): Triple<String, Boolean, () -> Boolean> = Triple(label, false) { false }
        fun show(widthDp: Float = 520f) {
            d.setContentView(body)
            d.window?.let { w ->
                w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                w.setWindowAnimations(0)
                w.setLayout(minOf(act.resources.displayMetrics.widthPixels - dp(48f), dp(widthDp)), ViewGroup.LayoutParams.WRAP_CONTENT)
                w.setGravity(Gravity.CENTER)
            }
            d.setOnDismissListener { if (!chained) onClosed() }   /* Back or a tap outside: the card was the end of it */
            d.show()
            onShown?.invoke()   /* the card's own paint is the daemon's partial pass; the caller may follow it with a clean one */
        }
    }

    /**
     * The four papers as small covers in a row, the chosen one ringed and labelled in ink, the others in
     * secondary. Used by Settings (the default) and by the New note card (this note's paper).
     */
    fun paperPicker(ctx: Context, selected: com.bookedos.inknotes.data.Template, onPick: (com.bookedos.inknotes.data.Template) -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(ctx, 20f), dp(ctx, 4f), dp(ctx, 20f), dp(ctx, 12f))
            for (t in com.bookedos.inknotes.data.Template.entries) {
                val on = t == selected
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener { onPick(t) }
                    addView(PaperView(ctx).apply {
                        template = t; ringDp = if (on) 2.5f else 0f; pitchDp = 7f
                        layoutParams = LinearLayout.LayoutParams(dp(ctx, 62f), dp(ctx, 80f))
                    })
                    addView(text(ctx, t.label(), 12.5f, if (on) 500 else 400, INK).apply {
                        // the column centres the paper, but a TextView added to a vertical
                        // LinearLayout is MATCH_PARENT wide, so without this the name sat against
                        // the left edge of the column instead of under its paper (2026-09-23)
                        gravity = Gravity.CENTER
                        setPadding(0, dp(ctx, 8f), 0, 0)
                    })
                })
            }
        }

    // ------------------------------------------------------------------ paper

    /** The neutral field behind the search box. The only tinted surface in the app. */
    var FIELD = 0xFFF2F0EC.toInt()

    /**
     * A rectangle of paper: the template drawn as the design draws its covers, plus an optional
     * page picture over it, an optional ring, and an optional marked region for a search hit.
     * Used for notebook covers, page thumbnails and search results, so the three cannot drift.
     */
    class PaperView(ctx: Context) : View(ctx) {
        var template: com.bookedos.inknotes.data.Template = com.bookedos.inknotes.data.Template.RULED
        var bitmap: android.graphics.Bitmap? = null
        /** Ring width in dp; 0 for the hairline border only. */
        var ringDp = 0f
        /** A region of the page, in fractions 0..1 of its width and height, drawn as the design's hit box. */
        var mark: RectF? = null
        /** Ruling pitch in dp, scaled to the view rather than the page so covers look like covers. */
        var pitchDp = 9f

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        /* 2026-09-21: previews are read on a 16-level panel from a few feet away: a near-white rule (#EEECE8) and a
           #CDCBC5 dot were invisible there ("impossible to see"). Mid greys and a bigger dot instead. */
        private val ruleP = Paint().apply { color = 0xFF8C8A85.toInt(); strokeWidth = 1.5f * context.resources.displayMetrics.density }
        private val dotP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6E6C66.toInt() }
        private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)   /* nearest-neighbour scaling dropped most of a thumbnail's stroke pixels */

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            paint.style = Paint.Style.FILL; paint.color = PAPER
            c.drawRect(0f, 0f, w, h, paint)
            val bmp = bitmap
            if (bmp != null) {
                /* The page keeps its own proportions (2026-09-21: stretched to a wide cover it looked "all weird",
                   The owner): scaled to fill the view, anchored at the top, the overflow cropped. A tall slot shows the
                   whole page nearly exactly; a wide one shows the top of the page, the way a cover would. */
                val s = maxOf(w / bmp.width, h / bmp.height)
                val dw = bmp.width * s; val dh = bmp.height * s
                val dst = RectF((w - dw) / 2f, 0f, (w - dw) / 2f + dw, dh)
                /* dark notes: the page's picture (saved black on white) shown as the page is, white on black */
                bmpP.colorFilter = if (dark) android.graphics.ColorMatrixColorFilter(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)) else null
                c.save(); c.clipRect(0f, 0f, w, h); c.drawBitmap(bmp, null, dst, bmpP); c.restore()
            } else {
                val step = dpf(context, pitchDp)
                when (template) {
                    com.bookedos.inknotes.data.Template.RULED -> { var y = step; while (y < h) { c.drawLine(0f, y, w, y, ruleP); y += step } }
                    com.bookedos.inknotes.data.Template.GRID -> {
                        var y = step; while (y < h) { c.drawLine(0f, y, w, y, ruleP); y += step }
                        var x = step; while (x < w) { c.drawLine(x, 0f, x, h, ruleP); x += step }
                    }
                    com.bookedos.inknotes.data.Template.DOTTED -> {
                        var y = step; while (y < h) { var x = step; while (x < w) { c.drawCircle(x, y, 1.6f * context.resources.displayMetrics.density, dotP); x += step }; y += step }
                    }
                    com.bookedos.inknotes.data.Template.BLANK -> {}
                }
            }
            mark?.let { m ->
                paint.style = Paint.Style.FILL; paint.color = 0x29_0A0A09
                val r = RectF(m.left * w, m.top * h, m.right * w, m.bottom * h)
                c.drawRect(r, paint)
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f * context.resources.displayMetrics.density; paint.color = INK
                c.drawRect(r, paint)
            }
            paint.style = Paint.Style.STROKE
            if (ringDp > 0f) {
                paint.strokeWidth = dpf(context, ringDp); paint.color = INK
                val i = paint.strokeWidth / 2f
                c.drawRect(i, i, w - i, h - i, paint)
            } else {
                paint.strokeWidth = 1f; paint.color = HAIRLINE
                c.drawRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, paint)
            }
        }
    }

    /** "8m", "Tue", "Sep 9": how the design writes a time in a list row. */
    fun whenLabel(at: Long): String {
        if (at <= 0) return ""
        val d = System.currentTimeMillis() - at
        val m = d / 60_000; val h = d / 3_600_000
        return when {
            m < 1 -> "now"
            m < 60 -> "${m}m"
            h < 24 -> "${h}h"
            d < 7L * 86_400_000 -> java.text.SimpleDateFormat("EEE", java.util.Locale.getDefault()).format(java.util.Date(at))
            else -> java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(java.util.Date(at))
        }
    }

    /** The design's round icon button with an outline, as in the library's bottom bar. */
    fun roundOutlineButton(ctx: Context, icon: Icon, enabled: Boolean, onClick: () -> Unit): ImageView =
        ImageView(ctx).apply {
            setImageDrawable(IconDrawable(icon, dp(ctx, 21f), if (enabled) INK else DISABLED))
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 54f), dp(ctx, 54f)).apply { leftMargin = dp(ctx, 10f) }
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(PAPER); setStroke(1, OUTLINE) }
            isClickable = enabled
            if (enabled) setOnClickListener { onClick() }
        }

    /** Wrap a view so it can sit centered in a fixed-size tap target. */
    fun tap(ctx: Context, v: View, wDp: Float = TAP_DP, hDp: Float = TAP_DP): FrameLayout =
        FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, wDp), dp(ctx, hDp))
            addView(v, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            ))
        }
}
