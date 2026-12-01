// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.min

/**
 * A text field whose caret does not blink.
 *
 * Android's caret blinks twice a second, and on this panel every blink is a frame the display
 * daemon has to consider: with a field focused it was re-sending the same strip of screen every
 * 1.5 s for as long as the keyboard stayed up. The stock caret is switched off and a steady one
 * is drawn here at the same place. Nothing else about the field changes.
 */
class SteadyEdit(ctx: Context) : EditText(ctx) {
    private val caret = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Design.INK; strokeWidth = Design.dpf(ctx, 2f) }
    init { isCursorVisible = false }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isFocused || selectionStart != selectionEnd) return
        // the caret is the text's colour: INK on the app's own surfaces, DIALOG_INK in the light dialogs
        caret.color = currentTextColor
        val l = layout ?: return
        val pos = selectionEnd.coerceIn(0, l.text.length)
        val line = l.getLineForOffset(pos)
        val x = l.getPrimaryHorizontal(pos) + totalPaddingLeft
        val top = l.getLineTop(line) + totalPaddingTop; val bottom = l.getLineBottom(line) + totalPaddingTop
        canvas.drawLine(x, top + 2f, x, bottom - 2f, caret)
    }
    override fun onSelectionChanged(selStart: Int, selEnd: Int) { super.onSelectionChanged(selStart, selEnd); invalidate() }
    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) { super.onFocusChanged(focused, direction, previouslyFocusedRect); invalidate() }
}

/**
 * Dialogs in this app's own style, as separate windows rather than views over the page.
 *
 * A window matters for one reason: the keyboard. A field inside the activity's own view tree has
 * to ask for the keyboard after it is laid out, and the activity's window then pans the whole page
 * to keep the field in view. A dialog window states up front that it wants the keyboard, so the
 * keyboard is requested the moment the window takes focus, and the window itself is placed in the
 * space above the keyboard; the page behind it does not move at all.
 */
object Modal {

    /**
     * No dim behind (a grey wash on this panel), no animation, the reader's hidden bars stay hidden, keyboard up with the
     * window. Over a screen that shows the status bar (Add books), the bars are left as they are: hiding them moved that
     * whole screen up under the card, and back down as it went (seen on the Go 7, 2026-09-24).
     */
    private fun prepare(d: Dialog, input: EditText?, act: Activity) {
        val w = d.window ?: return
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        w.setWindowAnimations(0)
        val barsShown = act.window?.decorView?.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.statusBars()) == true
        if (!barsShown) WindowCompat.getInsetsController(w, w.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (input != null) {
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            input.requestFocus()
        }
    }

    /** An AlertDialog holding a text field: the keyboard comes up with the dialog instead of on a second tap. */
    fun show(b: AlertDialog.Builder, input: EditText): AlertDialog {
        val d = b.create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        input.requestFocus()
        d.show()
        return d
    }

    /**
     * A question in the note card's style, for the few the app asks over a page: a heading, a few lines (which may
     * carry bold words), and two buttons, the one that changes nothing outlined and the other filled. Back, or a tap
     * outside when [cancelable], is the same as [no]. [onGone] runs when the card has closed for any reason. [extra]: a
     * view of the caller's between the lines and the buttons (a switch that goes with the answer).
     */
    fun ask(act: Activity, title: String, body: CharSequence, no: String, yes: String, onYes: () -> Unit, onNo: () -> Unit = {}, cancelable: Boolean = true, onGone: () -> Unit = {}, extra: View? = null): Dialog {
        val ctx: Context = act
        val dm = ctx.resources.displayMetrics
        fun dp(v: Float) = Design.dp(ctx, v)
        val d = Dialog(ctx)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        var answered = false
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = Design.dpf(ctx, 16f); setColor(Design.PAPER); setStroke(dp(2f), Design.INK) }
            setPadding(dp(24f), dp(20f), dp(24f), dp(16f))
        }
        panel.addView(Design.text(ctx, title, 18f, 500).apply { setLineSpacing(0f, 1.15f) })
        panel.addView(Design.text(ctx, "", 15f, 400).apply { text = body; setLineSpacing(0f, 1.35f); setPadding(0, dp(10f), 0, dp(6f)) })
        if (extra != null) panel.addView(extra)
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(14f), 0, 0) }
        fun button(label: String, filled: Boolean, f: () -> Unit) = Design.text(ctx, label, 14.5f, 500, if (filled) Design.PAPER else Design.INK).apply {
            gravity = Gravity.CENTER; setPadding(dp(18f), 0, dp(18f), 0); maxLines = 1
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44f)).apply { leftMargin = dp(10f) }
            background = GradientDrawable().apply { cornerRadius = Design.dpf(ctx, Design.BOX_RADIUS_DP); setColor(if (filled) Design.INK else Design.PAPER); setStroke(dp(1.5f), Design.INK) }
            isClickable = true; setOnClickListener { answered = true; d.dismiss(); f() }
        }
        row.addView(Design.spacer(ctx))
        row.addView(button(no, false, onNo))
        row.addView(button(yes, true, onYes))
        panel.addView(row)
        d.setContentView(panel)
        prepare(d, null, act)
        d.setCancelable(cancelable); d.setCanceledOnTouchOutside(cancelable)
        d.window?.setLayout(min(dm.widthPixels - dp(48f), dp(560f)), ViewGroup.LayoutParams.WRAP_CONTENT)
        d.window?.setGravity(Gravity.CENTER)
        d.setOnShowListener { PanelClean.dialogShown(d) }
        d.setOnDismissListener { if (!answered) onNo(); onGone(); PanelClean.dialogGone(d, act) }
        d.show()
        return d
    }

    /**
     * The note editor: a card in the middle of the screen with the passage it belongs to, a writing
     * box, and Cancel and Save (and Delete when editing). [onGone] runs when the card has closed for
     * any reason, so the page under it can be repainted.
     */
    fun note(act: Activity, passage: String, initial: String, onSave: (String) -> Unit, onDelete: (() -> Unit)?, onGone: () -> Unit) {
        val ctx: Context = act
        val dm = ctx.resources.displayMetrics
        val landscape = dm.widthPixels > dm.heightPixels
        fun dp(v: Float) = Design.dp(ctx, v)
        val d = Dialog(ctx)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = Design.dpf(ctx, 16f); setColor(Design.PAPER); setStroke(dp(2f), Design.INK) }
            setPadding(dp(22f), dp(16f), dp(22f), dp(14f))
        }
        panel.addView(Design.text(ctx, if (onDelete == null) "New note" else "Edit note", 17f, 500))
        panel.addView(Design.text(ctx, "“${passage.take(220)}${if (passage.length > 220) "…" else ""}”", 14f, 400).apply {
            setTypeface(typeface, Typeface.ITALIC); maxLines = if (landscape) 2 else 3; ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.25f); setPadding(0, dp(8f), 0, dp(12f))
        })
        val input = SteadyEdit(ctx).apply {
            setText(initial); setSelection(initial.length); hint = "Write a note"
            setTextColor(Design.INK); setHintTextColor(Design.SECONDARY); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            gravity = Gravity.TOP; minLines = if (landscape) 3 else 5; maxLines = if (landscape) 5 else 9
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = GradientDrawable().apply { cornerRadius = Design.dpf(ctx, 12f); setColor(Design.PAPER); setStroke(dp(1.5f), Design.OUTLINE) }
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }
        panel.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(14f), 0, 0) }
        fun button(label: String, filled: Boolean, f: () -> Unit) = Design.text(ctx, label, 14.5f, 500, if (filled) Design.PAPER else Design.INK).apply {
            gravity = Gravity.CENTER; setPadding(dp(18f), 0, dp(18f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f)).apply { leftMargin = dp(10f) }
            background = GradientDrawable().apply { cornerRadius = Design.dpf(ctx, Design.BOX_RADIUS_DP); setColor(if (filled) Design.INK else Design.PAPER); setStroke(dp(1.5f), Design.INK) }
            isClickable = true; setOnClickListener { f() }
        }
        if (onDelete != null) row.addView(Design.text(ctx, "Delete", 14.5f, 500).apply {
            gravity = Gravity.CENTER; setPadding(dp(4f), 0, dp(12f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f))
            isClickable = true; setOnClickListener { d.dismiss(); onDelete() }
        })
        row.addView(Design.spacer(ctx))
        row.addView(button("Cancel", false) { d.dismiss() })
        row.addView(button("Save", true) { val t = input.text.toString().trim(); d.dismiss(); onSave(t) })
        panel.addView(row)
        d.setContentView(panel)
        prepare(d, input, act)
        d.window?.setLayout(min(dm.widthPixels - dp(48f), dp(560f)), ViewGroup.LayoutParams.WRAP_CONTENT)
        d.window?.setGravity(Gravity.CENTER)
        d.setOnShowListener { PanelClean.dialogShown(d) }
        d.setOnDismissListener { onGone(); PanelClean.dialogGone(d, act) }
        d.show()
    }
}
