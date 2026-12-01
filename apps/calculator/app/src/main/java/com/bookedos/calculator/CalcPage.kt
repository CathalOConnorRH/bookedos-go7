// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Paint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.calculator.core.Angle
import com.bookedos.calculator.core.Budget
import com.bookedos.calculator.core.CalcError
import com.bookedos.calculator.core.CalcSession
import com.bookedos.calculator.core.Display
import com.bookedos.calculator.core.Evaluator
import com.bookedos.calculator.core.Num
import com.bookedos.calculator.core.NumberInput
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Icon
import com.bookedos.ui.Ui
import java.util.concurrent.Future

/**
 * The calculator: the sum as typed and its answer in large type over the keys (2026-11-17: "No tape function
 * is needed. Make the calculations and calculated number larger. Calculated number needs the ability to be copied").
 * Copy sits beside the answer (a long press on the answer copies too); a long press on the sum pastes. Functions swaps
 * the same key area for the scientific keys. The sum survives process death (saved on every key). Ans and memory stay.
 */
class CalcPage(host: CalculatorActivity) : CalculatorActivity.Page(host) {
    override val title = "Calculator"
    private val ctx = host
    private val session = CalcSession()
    private val prefs = host.getSharedPreferences("tape", android.content.Context.MODE_PRIVATE)
    private var functions = false
    private var running: Future<*>? = null
    private var budget: Budget? = null
    /** What the line under the answer says ("Copied", the angle unit), until the next key. */
    private var note = ""

    private val exprLine: TextView = Ui.text(ctx, "", EXPR_SP).apply {
        maxLines = 2; ellipsize = TextUtils.TruncateAt.START; gravity = Gravity.END or Gravity.BOTTOM
        layoutParams = Ui.weighted()
        contentDescription = "Expression"
    }
    private val resultLine: TextView = Ui.digits(ctx, "", RESULT_MAX_SP, 500).apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL; maxLines = 1
        layoutParams = Ui.weighted()
    }
    /** Copy, as an icon right of the answer (2026-11-18: "simplified like this, and be to the right of the number"). */
    private val copy = android.widget.ImageView(ctx).apply {
        setImageDrawable(com.bookedos.ui.IconDrawable(Icon.COPY, Ui.dp(ctx, 36f), com.bookedos.ui.Palette.INK, 2.2f))
        scaleType = android.widget.ImageView.ScaleType.CENTER
        layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 56f), Ui.dp(ctx, 56f)).apply { leftMargin = Ui.dp(ctx, 8f) }
        isClickable = true; isFocusable = true; contentDescription = "Copy answer"
        setOnClickListener { copyAnswer() }
    }
    private val noteLine: TextView = Ui.text(ctx, "", 16f, 700).apply { gravity = Gravity.END }
    private val keys = FrameLayout(ctx)

    /** The keys' full height: five rows of 64 dp, the gaps and the bottom padding. */
    private val keysFull = Ui.dp(ctx, 5 * 64f + 4 * 8f + 10f)

    /**
     * The page: the display takes what the keys leave. At the largest text sizes the display's lines grow until the
     * column no longer fits, and then the keys give up what is missing instead of running under the tabs.
     */
    override val view: View = object : LinearLayout(ctx) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            keys.layoutParams.height = keysFull
            super.onMeasure(widthSpec, heightSpec)
            if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) return
            val display = getChildAt(0)
            val need = Ui.dpText(ctx, EXPR_SP * 2.6f) + Ui.dp(ctx, RESULT_MIN_SP * 1.5f) + Ui.dpText(ctx, 24f)
            val over = need + keysFull - MeasureSpec.getSize(heightSpec)
            if (over > 0 && display.measuredHeight < need) {
                keys.layoutParams.height = maxOf(keysFull / 2, keysFull - over)
                super.onMeasure(widthSpec, heightSpec)
            }
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        addView(Ui.vertical(ctx).apply {
            layoutParams = Ui.fill()
            setPadding(Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 12f), Ui.dp(ctx, 8f), Ui.dp(ctx, 6f))
            addView(Ui.horizontal(ctx).apply {
                layoutParams = Ui.fill()
                gravity = Gravity.BOTTOM
                addView(exprLine)
                // a tap deletes one; held, it clears all (2026-11-18)
                addView(Ui.iconButton(ctx, Icon.BACKSPACE, "Backspace") { key { session.backspace() } }.apply {
                    setOnLongClickListener { key { session.clear() }; true }
                })
            })
            addView(Ui.horizontal(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                gravity = Gravity.CENTER_VERTICAL
                addView(resultLine)
                addView(copy)
            })
            addView(noteLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, 24f)).apply { rightMargin = Ui.dp(ctx, 12f) })
            addOnLayoutChangeListener { _, l, _, r, _, ol, _, or_, _ -> if (r - l != or_ - ol) fitResult() }
        })
        addView(Ui.hairline(ctx))
        addView(keys.apply {
            setPadding(Ui.dp(ctx, 12f), Ui.dp(ctx, 10f), Ui.dp(ctx, 12f), Ui.dp(ctx, 10f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, keysFull)
        })
    }

    init {
        prefs.getString("session", null)?.let { session.restore(it) }
        // a long press on the sum pastes the clipboard's text, read in the locale's form; on the answer, copies it
        exprLine.setOnLongClickListener {
            val clip = ctx.getSystemService(ClipboardManager::class.java)?.primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
            if (!text.isNullOrBlank()) paste(text)
            true
        }
        resultLine.setOnLongClickListener { copyAnswer(); true }
        buildKeys()
        renderEntry()
    }

    override fun headerActions(h: HeaderView) {
        h.addText("Functions", chosen = functions) { functions = !functions; buildKeys(); renderEntry(); host.refreshChrome() }
    }

    override fun save() { prefs.edit().putString("session", session.save()).apply() }

    // ------------------------------------------------------------------ keys

    private fun buildKeys() {
        keys.removeAllViews()
        fun k(label: String, insert: String = label, desc: String = label) = Widgets.key(ctx, label, desc, sizeSp = KEY_SP) { key { session.insert(insert) } }
        val grid = if (!functions) Widgets.grid(ctx, listOf(
            listOf(Widgets.key(ctx, "C", "Clear", sizeSp = KEY_SP) { key { session.clear() } }, k("("), k(")"), k("÷", desc = "Divide")),
            listOf(k("7"), k("8"), k("9"), k("×", desc = "Times")),
            listOf(k("4"), k("5"), k("6"), k("−", desc = "Minus")),
            listOf(k("1"), k("2"), k("3"), k("+", desc = "Plus")),
            listOf(k("%", desc = "Percent"), k("0"), k(ctx.separators.decimal.toString(), ".", "Decimal point"),
                Widgets.key(ctx, "=", "Equals", main = true, sizeSp = KEY_SP) { equals() }),
        )) else Widgets.grid(ctx, listOf(
            listOf(k("sin", "sin("), k("cos", "cos("), k("tan", "tan("), k("sin⁻¹", "asin(", "Arc sine"), k("cos⁻¹", "acos(", "Arc cosine"), k("tan⁻¹", "atan(", "Arc tangent")),
            listOf(k("ln", "ln("), k("log", "log("), k("log2", "log2("), k("π", desc = "Pi"), k("e"), k("Ans", desc = "Last answer")),
            listOf(k("x²", "²", "Square"), k("xʸ", "^", "Power"), k("√", desc = "Square root"), k("ʸ√x", "ʸ√", "Root"), k("1/x", "⁻¹", "Reciprocal"), k("n!", "!", "Factorial")),
            listOf(k("EE", "E", "Times ten to the"), k("abs", "abs("), k("mod", desc = "Modulo"), k("("), k(")"),
                Widgets.key(ctx, if (session.angle == Angle.DEG) "DEG" else "RAD", "Angle unit") { session.angle = if (session.angle == Angle.DEG) Angle.RAD else Angle.DEG; buildKeys(); renderEntry(); save() }),
            listOf(Widgets.key(ctx, "M+", "Memory add") { memory(1) }, Widgets.key(ctx, "M−", "Memory subtract") { memory(-1) },
                k("MR", "M", "Memory recall"), Widgets.key(ctx, "MC", "Memory clear") { session.memoryClear(); renderEntry(); save() },
                Widgets.key(ctx, "123", "Number keys") { functions = false; buildKeys(); renderEntry(); host.refreshChrome() },
                Widgets.key(ctx, "=", "Equals", main = true) { equals() }),
        ).map { row -> row.onEach { (it as TextView).setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f) } })
        keys.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun key(change: () -> Unit) {
        if (running != null) cancel()
        note = ""
        change()
        renderEntry()
        save()
    }

    private fun memory(sign: Int) {
        note = if (!session.memoryAdd(sign)) "Nothing to add yet" else ""
        renderEntry(); save()
    }

    private fun copyAnswer() {
        val r = session.result
        if (r == null || session.error != null) return
        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Answer", r.v.stripTrailingZeros().toPlainString()))
        note = "Copied"
        renderNote()
    }

    // ------------------------------------------------------------------ equals, off the UI thread

    private fun equals() {
        if (running != null) return
        val expr = session.toEvaluate() ?: return          // R3: a repeated equals does nothing
        val b = Budget.forMillis(5_000)
        budget = b
        val ctxEval = session.context(b)
        running = host.worker.submit {
            val outcome: Any = try { Evaluator.evaluate(expr, ctxEval) } catch (e: CalcError) { e } catch (e: StackOverflowError) { CalcError("Too complex") }
            host.main.post { finish(expr, outcome) }
        }
        // Cancel stays on screen while it works: the equals key becomes Cancel only if it takes a moment
        host.main.postDelayed({ if (running != null) showCancel() }, 400)
    }

    private fun showCancel() {
        note = "Working"; renderNote()
        host.actions.set(com.bookedos.ui.ActionRow.Action("Cancel", filled = true) { cancel() })
    }

    private fun cancel() {
        budget?.cancel()
        running?.cancel(true)
        running = null; budget = null
        note = ""
        host.refreshChrome()
        renderEntry()
    }

    private fun finish(expr: String, outcome: Any) {
        if (running == null) return                         // cancelled
        running = null; budget = null
        note = ""
        host.refreshChrome()
        when (outcome) {
            is Num -> session.accept(expr, outcome)
            is CalcError -> session.reject(expr, outcome.message ?: "Error")
        }
        renderEntry()
        save()
    }

    // ------------------------------------------------------------------ drawing

    /** The answer for what is typed: the result once equals is pressed, an error in words, or nothing yet. */
    fun answerText(): String = when {
        session.error != null -> session.error!!
        session.result != null -> Display.text(session.result!!, host.separators)
        else -> ""
    }

    private fun renderEntry() {
        val sep = host.separators
        exprLine.text = Display.expression(session.expression, sep).ifEmpty { "0" }
        exprLine.contentDescription = "Expression ${exprLine.text}"
        resultLine.text = answerText()
        resultLine.contentDescription = "Answer ${resultLine.text}"
        copy.visibility = if (session.result != null && session.error == null) View.VISIBLE else View.INVISIBLE
        fitResult()
        renderNote()
    }

    /** The angle unit shows only while it matters: the function keys are up, or the sum has a trig function. */
    private fun renderNote() {
        val trig = functions || Regex("(sin|cos|tan)").containsMatchIn(session.expression)
        val angle = if (!trig) "" else if (session.angle == Angle.RAD) "Radians" else "Degrees"
        noteLine.text = note.ifEmpty { angle }
    }

    /** The answer as large as fits: up to [RESULT_MAX_SP], down to [RESULT_MIN_SP] for a long one; errors at 22 sp. */
    private fun fitResult() {
        val w = resultLine.width.takeIf { it > 0 } ?: return
        val px = if (session.error != null) Ui.dpf(ctx, 22f) * Ui.fontScale(ctx) else {
            val p = Paint(resultLine.paint).apply { textSize = 100f }
            val byWidth = (w - resultLine.paddingLeft - resultLine.paddingRight) * 100f / maxOf(1f, p.measureText(resultLine.text.toString()))
            minOf(Ui.dpf(ctx, RESULT_MAX_SP), maxOf(Ui.dpf(ctx, RESULT_MIN_SP), byWidth * 0.98f))
        }
        if (kotlin.math.abs(resultLine.textSize - px) > 0.5f) resultLine.setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
        resultLine.ellipsize = if (session.error != null) TextUtils.TruncateAt.END else TextUtils.TruncateAt.START
    }

    /** Paste: the clipboard's text in the locale's form, or the reason it is unclear on the note line. */
    fun paste(text: String) {
        try { key { session.set(NumberInput.normalizePaste(text, host.separators)) } }
        catch (e: NumberInput.Rejected) { note = e.message ?: ""; renderNote() }
    }

    private companion object {
        const val EXPR_SP = 34f
        const val RESULT_MAX_SP = 92f
        const val RESULT_MIN_SP = 34f
        const val KEY_SP = 30f
    }
}
