// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.DigitsKeyListener
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.ui.Palette
import com.bookedos.ui.Ui

/** The calculator's own pieces on top of com.bookedos.ui. */
object Widgets {
    /**
     * A key: outlined, its label in ink; [main] fills it (equals). [chosen] fills it too, for a mode that is on. Taps
     * act on the up stroke like any button; no press feedback is drawn (no ripple, no animation).
     */
    fun key(ctx: Context, label: String, description: String = label, main: Boolean = false, sizeSp: Float = 22f, onClick: () -> Unit): TextView =
        Ui.text(ctx, label, sizeSp, if (main) 700 else 500, if (main) Palette.PAPER else Palette.INK).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            background = Ui.rounded(ctx, if (main) Palette.INK else Palette.PAPER, if (main) null else Palette.OUTLINE, 12f, 1.5f)
            isClickable = true; isFocusable = true
            contentDescription = description
            isSoundEffectsEnabled = false
            setOnClickListener { onClick() }
        }

    /** A grid of keys: [rows] of equal-width cells, gaps between, each row the same height. */
    fun grid(ctx: Context, rows: List<List<View>>, gapDp: Float = 8f): LinearLayout = Ui.vertical(ctx).apply {
        val gap = Ui.dp(ctx, gapDp)
        rows.forEachIndexed { r, keys ->
            addView(Ui.horizontal(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { if (r > 0) topMargin = gap }
                keys.forEachIndexed { i, k ->
                    addView(k, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = gap })
                }
            })
        }
    }

    /** A number field typed on the keyboard's number pad, in the locale's form. */
    fun amountField(ctx: Context, sizeSp: Float, hint: String, onChange: (String) -> Unit): EditText = EditText(ctx).apply {
        setTextColor(Palette.INK)
        setHintTextColor(Palette.DISABLED)
        this.hint = hint
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        typeface = Ui.MEDIUM
        fontFeatureSettings = "tnum"
        includeFontPadding = false
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        keyListener = DigitsKeyListener.getInstance(ctx.resources.configuration.locales[0], true, true)
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        background = Ui.rounded(ctx, Palette.PAPER, Palette.INK, 10f, 1.5f)
        setPadding(Ui.dp(ctx, 12f), Ui.dp(ctx, 8f), Ui.dp(ctx, 12f), Ui.dp(ctx, 8f))
        minHeight = Ui.dp(ctx, Ui.TAP_DP)
        isCursorVisible = true
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { onChange(s?.toString() ?: "") }
        })
    }

    /**
     * The house cursor for an amount: a steady 3 dp ink bar (Units draws the same one by hand). Android draws it without
     * blinking on this device (the blink interval is set to never by the display daemon).
     */
    fun inkCursor(f: EditText) {
        f.textCursorDrawable = android.graphics.drawable.GradientDrawable().apply { setColor(Palette.INK); setSize(Ui.dp(f.context, 3f), 1) }
    }

    /** A plain text field (a label). */
    fun textField(ctx: Context, value: String, hint: String): EditText = EditText(ctx).apply {
        setText(value)
        setTextColor(Palette.INK)
        setHintTextColor(Palette.DISABLED)
        this.hint = hint
        setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_SP)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        background = Ui.rounded(ctx, Palette.PAPER, Palette.INK, 10f, 1.5f)
        setPadding(Ui.dp(ctx, 12f), Ui.dp(ctx, 10f), Ui.dp(ctx, 12f), Ui.dp(ctx, 10f))
        minHeight = Ui.dp(ctx, Ui.TAP_DP)
    }

    /** A paragraph in a sheet or page, with the page margins. */
    fun para(ctx: Context, s: CharSequence, sizeSp: Float = Ui.BODY_SP, weight: Int = 400): TextView =
        Ui.text(ctx, s, sizeSp, weight).apply {
            setPadding(Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 6f), Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 6f))
            layoutParams = Ui.matchWrap()
            gravity = Gravity.START
        }

    fun margins(v: View, ctx: Context, topDp: Float = 0f) {
        (v.layoutParams as? LinearLayout.LayoutParams ?: Ui.matchWrap()).let {
            it.leftMargin = Ui.dp(ctx, Ui.MARGIN_DP); it.rightMargin = Ui.dp(ctx, Ui.MARGIN_DP); it.topMargin = Ui.dp(ctx, topDp)
            v.layoutParams = it
        }
    }
}
