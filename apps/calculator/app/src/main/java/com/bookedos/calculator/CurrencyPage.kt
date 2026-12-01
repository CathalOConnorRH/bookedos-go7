// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.calculator.core.CalcError
import com.bookedos.calculator.core.Display
import com.bookedos.calculator.core.FxMath
import com.bookedos.calculator.core.NumberInput
import com.bookedos.calculator.core.RateSnapshot
import com.bookedos.ui.ActionRow
import com.bookedos.ui.Icon
import com.bookedos.ui.IconDrawable
import com.bookedos.ui.PagedListView
import com.bookedos.ui.Palette
import com.bookedos.ui.Rows
import com.bookedos.ui.Sheet
import com.bookedos.ui.Ui
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Currency
import java.util.Locale

/**
 * Currency: two currencies, each with its own amount; type in either and the other follows, Swap trades them over
 * (2026-11-17: "no save to tape, no manual rate. Swap is good, but also allow them to edit either number and
 * the other updates"; "Nobody will know what EBC means"). The rate and its date sit under them; Update rates is the one
 * action. Rates are the European Central Bank's, fetched when the page opens (Settings, on Wi-Fi, once a day at most).
 */
class CurrencyPage(host: CalculatorActivity) : CalculatorActivity.Page(host) {
    override val title = "Currency"
    private val ctx = host
    private val repo = host.rates
    private val prefs = host.getSharedPreferences("currency", android.content.Context.MODE_PRIVATE)
    private var from = prefs.getString("from", "USD")!!
    private var to = prefs.getString("to", "EUR")!!
    /** The side typed in last (0 the top, 1 the bottom): its amount is kept, the other is worked out from it. */
    private var typed = prefs.getInt("typed", 0)
    /** True while the page itself writes a field, so that write is not taken for typing. */
    private var quiet = false
    private var rate: BigDecimal? = null
    private var problem: String? = null
    private val dateFormat = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault())

    /** The chart's span: 5D, 1M, 3M (from the 90 days every update brings), 1Y, 5Y, Max (from the full history). */
    private var range = prefs.getString("range", "1M")!!.takeIf { it in RANGES } ?: "1M"

    private val equalsLine: TextView = Ui.text(ctx, "", 17f)
    private val bigLine: TextView = Ui.text(ctx, "", 40f, 500).apply { maxLines = 2; layoutParams = Ui.weighted() }
    private val sourceLine: TextView = Ui.text(ctx, "", 15f)
    private val swap = android.widget.ImageView(ctx).apply {
        setImageDrawable(IconDrawable(Icon.SWAP, Ui.dp(ctx, 26f), Palette.INK))
        scaleType = android.widget.ImageView.ScaleType.CENTER
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Palette.PAPER); setStroke(Ui.dp(ctx, 1.5f), Palette.INK)
        }
        layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 60f), Ui.dp(ctx, 60f)).apply { leftMargin = Ui.dp(ctx, 12f) }
        isClickable = true; isFocusable = true; contentDescription = "Swap currencies"
        setOnClickListener { swap() }
    }
    private val fromField: EditText = boxField { if (!quiet) { typed = 0; recompute() } }
    private val toField: EditText = boxField { if (!quiet) { typed = 1; recompute() } }
    private val fromName = boxName { pick(true) }
    private val toName = boxName { pick(false) }
    private val ranges = Ui.horizontal(ctx).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, Ui.TAP_DP)) }
    private val chart = RateChart(ctx)
    private val stateLine: TextView = Widgets.para(ctx, "", 15f, 700)

    /**
     * The top as a web search shows it (2026-11-18, with a picture), in ink: "1 US Dollar equals", the rate large
     * with a round Swap beside it, the rates' day and source; two boxes, the amount on the left and its currency on the
     * right; then the chart with its spans. Type in either box and the other follows.
     */
    override val view: View = Ui.vertical(ctx).apply {
        setPadding(Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 14f), Ui.dp(ctx, Ui.MARGIN_DP), 0)
        addView(equalsLine)
        addView(Ui.horizontal(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL; layoutParams = Ui.matchWrap()
            addView(bigLine); addView(swap)
        })
        addView(sourceLine)
        addView(box(fromField, fromName).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.dp(ctx, 16f) })
        addView(box(toField, toName).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.dp(ctx, 12f) })
        addView(ranges.also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.dp(ctx, 18f) })
        addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = Ui.dp(ctx, 8f) })
        addView(stateLine.apply { setPadding(0, Ui.dp(ctx, 4f), 0, Ui.dp(ctx, 4f)) })
    }

    init {
        quiet = true
        fromField.setText(prefs.getString("amount", "1"))
        toField.setText(prefs.getString("amountTo", ""))
        quiet = false
        buildRanges()
        render()
    }

    /** An amount inside a box: no frame of its own (the box draws it), large figures, the Units cursor. */
    private fun boxField(onChange: () -> kotlin.Unit): EditText = Widgets.amountField(ctx, 26f, "") { onChange(); if (!quiet) wake(this@CurrencyPage.focused()) }.apply {
        background = null
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f)
        Widgets.inkCursor(this)
        setOnTouchListener { v, e -> if (e.action == android.view.MotionEvent.ACTION_DOWN) v.post { wake(v as EditText) }; false }
        setOnFocusChangeListener { v, has -> if (has) wake(v as EditText) else (v as EditText).isCursorVisible = false }
    }

    private fun focused(): EditText? = if (fromField.hasFocus()) fromField else if (toField.hasFocus()) toField else null

    /** The cursor, as in Units: shown while typing and on a tap, gone once the keys rest 3 s (an empty box keeps it). */
    private var resting: EditText? = null
    private val hideCaret = Runnable { resting?.let { if (it.text.isNotEmpty()) it.isCursorVisible = false } }
    private fun wake(f: EditText?) {
        f ?: return
        f.isCursorVisible = true
        host.main.removeCallbacks(hideCaret)
        resting = f
        host.main.postDelayed(hideCaret, 3000L)
    }

    /** The currency's name in a box, with the open mark: a tap picks another. */
    private fun boxName(onClick: () -> kotlin.Unit) = Ui.horizontal(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(ctx, 14f), 0, Ui.dp(ctx, 12f), 0)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f)
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        addView(Ui.text(ctx, "", 18f).apply { layoutParams = Ui.weighted(); gravity = Gravity.END or Gravity.CENTER_VERTICAL; maxLines = 2 })
        addView(android.widget.ImageView(ctx).apply {
            setImageDrawable(IconDrawable(Icon.CHEVRON_DOWN, Ui.dp(ctx, 20f), Palette.INK))
            layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 20f), Ui.dp(ctx, 20f)).apply { leftMargin = Ui.dp(ctx, 10f) }
        })
    }

    private fun box(field: View, name: View) = Ui.horizontal(ctx).apply {
        background = Ui.rounded(ctx, Palette.PAPER, Palette.INK, 10f)
        setPadding(Ui.dp(ctx, 14f), 0, 0, 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, 64f))
        addView(field)
        addView(View(ctx).apply { setBackgroundColor(Palette.INK) }, LinearLayout.LayoutParams(Ui.dp(ctx, 1.5f), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            topMargin = Ui.dp(ctx, 12f); bottomMargin = Ui.dp(ctx, 12f)
        })
        addView(name)
    }

    /** The spans, chosen one filled. */
    private fun buildRanges() {
        ranges.removeAllViews()
        RANGES.forEachIndexed { i, r ->
            val on = r == range
            ranges.addView(Ui.text(ctx, r, 16f, if (on) 700 else 500, if (on) Palette.PAPER else Palette.INK).apply {
                gravity = Gravity.CENTER
                background = Ui.rounded(ctx, if (on) Palette.INK else Palette.PAPER, Palette.INK, 10f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = Ui.dp(ctx, 6f) }
                isClickable = true; isFocusable = true; isSelected = on
                contentDescription = "Chart $r" + if (on) ", chosen" else ""
                setOnClickListener {
                    if (range != r) { range = r; prefs.edit().putString("range", r).apply(); buildRanges(); renderChart() }
                    else if (repo.historyFailure != null && !repo.gettingHistory) repo.fetchFullHistory { renderChart() }.also { renderChart() }
                }
            })
        }
    }

    override fun actions(): List<ActionRow.Action> = listOf(
        ActionRow.Action(if (repo.updating) "Updating" else "Update rates", icon = Icon.REFRESH, enabled = !repo.updating) { update() },
    )

    override fun onShow() {
        // one request when Currency opens, with the setting on, on Wi-Fi, and no rates or none newer than 24 h; new rates
        // arrive after the page shows, so they recompute when they land
        if (repo.maybeUpdateOnOpen { recompute(); host.refreshChrome() }) host.refreshChrome()
        recompute()
    }

    override fun save() {
        prefs.edit().putString("from", from).putString("to", to).putInt("typed", typed)
            .putString("amount", fromField.text.toString()).putString("amountTo", toField.text.toString()).apply()
    }

    private fun update() {
        repo.update { recompute(); host.refreshChrome() }
        host.refreshChrome()
        recompute()
    }

    /** Swap: the currencies trade places and their amounts go with them. */
    private fun swap() {
        val t = from; from = to; to = t
        val a = fromField.text.toString(); val b = toField.text.toString()
        quiet = true; fromField.setText(b); toField.setText(a); quiet = false
        typed = 1 - typed
        recompute()
        // a swap is not typing: no cursor (2026-11-18)
        host.main.removeCallbacks(hideCaret)
        listOf(fromField, toField).forEach { if (it.text.isNotEmpty()) it.isCursorVisible = false }
    }

    // ------------------------------------------------------------------ maths and drawing

    private fun recompute() {
        val sep = host.separators
        rate = null; problem = null
        val source = if (typed == 0) fromField else toField
        val target = if (typed == 0) toField else fromField
        val srcCode = if (typed == 0) from else to
        val dstCode = if (typed == 0) to else from
        var out = ""
        try {
            val s = repo.snapshot()
            if (s != null && s.has(from) && s.has(to)) rate = FxMath.convert(BigDecimal.ONE, from, to, s).rate
            val a = NumberInput.amount(source.text.toString(), sep)
            when {
                s == null -> {}
                !s.has(from) || !s.has(to) -> problem = "No rate for ${if (!s.has(from)) from else to}"
                a != null -> out = Display.plain(FxMath.convert(a, srcCode, dstCode, s).gross, sep.copy(group = null))
            }
        } catch (e: NumberInput.Rejected) { problem = e.message }
        catch (e: CalcError) { problem = e.message }
        if (target.text.toString() != out) { quiet = true; target.setText(out); quiet = false }
        render()
        save()
    }

    private fun render() {
        (fromName.getChildAt(0) as TextView).text = name(from); fromName.contentDescription = "From currency $from, change"
        (toName.getChildAt(0) as TextView).text = name(to); toName.contentDescription = "To currency $to, change"
        val s = repo.snapshot()
        val r = rate
        equalsLine.text = if (r != null) "1 ${name(from)} equals" else ""
        equalsLine.visibility = if (r != null) View.VISIBLE else View.GONE
        bigLine.text = r?.let { bigRate(it) + " " + name(to) } ?: "No rates yet"
        sourceLine.text = if (s != null) "${dateFormat.format(s.date)} · European Central Bank" else "No rates yet. Tap Update rates."
        val older = s != null && FxMath.isOlder(s.date, LocalDate.now())
        stateLine.text = listOfNotNull(
            if (repo.updating) "Updating rates" else null,
            if (older) "These rates are over a week old" else null,
            if (!repo.updating && repo.lastFailure != null) (if (s != null) "Could not update. Showing the saved rates." else "Could not get the rates. Check Wi-Fi and try again.") else null,
            problem,
        ).joinToString("\n")
        stateLine.visibility = if (stateLine.text.isEmpty()) View.GONE else View.VISIBLE
        renderChart()
    }

    /** "0.91", "1.10", "157.25" as a web search shows it: two decimals; two significant figures below 0.1 ("0.0064"). */
    private fun bigRate(v: BigDecimal): String {
        val shown = if (v.abs() >= BigDecimal("0.1")) v.setScale(2, java.math.RoundingMode.HALF_EVEN) else v.round(java.math.MathContext(2)).stripTrailingZeros()
        return Display.plain(shown, host.separators)
    }

    private fun renderChart() {
        if (repo.snapshot() == null) { chart.show(emptyList(), " "); return }
        val h = repo.history
        if (h == null) { repo.loadHistory { renderChart() }; return }
        val days = when (range) { "5D" -> 7L; "1M" -> 31L; "3M" -> 92L; "1Y" -> 366L; "5Y" -> 5 * 366L; else -> 40_000L }
        val long = days > 92
        if (long && !repo.hasFullHistory) {
            if (!repo.gettingHistory && repo.historyFailure == null) repo.fetchFullHistory { renderChart() }
            chart.show(emptyList(), if (repo.gettingHistory) "Getting rates back to 1999" else "Could not get older rates. Tap $range to try again.")
            return
        }
        val since = (h.last ?: LocalDate.now()).minusDays(days)
        val s = h.series(from, to, since)
        chart.show(com.bookedos.calculator.core.RateHistory.thin(s, 400), if (s.size < 2) "Tap Update rates for the chart" else "")
    }

    // ------------------------------------------------------------------ the currency list

    /** The currencies with a rate; before the first download, the European Central Bank's usual list. */
    private fun codes(s: RateSnapshot?): List<String> {
        val have = s?.codes ?: ECB_USUAL
        val first = listOf("USD", "EUR", "GBP", "CAD", "JPY", "AUD", "CHF", "MXN", "CNY").filter { it in have }
        return first + have.filter { it !in first }.sortedBy { name(it) }
    }

    private fun name(code: String) = runCatching { Currency.getInstance(code).getDisplayName(Locale.getDefault()) }.getOrDefault(code)
        .replace('–', '-').replace('—', '-').replaceFirstChar { it.uppercase() }

    private fun pick(isFrom: Boolean) {
        val s = Sheet(ctx, if (isFrom) "From currency" else "To currency", scrolls = false) { host.host.close() }
        val chosen = if (isFrom) from else to
        val list = PagedListView<String>(ctx, 60f) { code, _ ->
            Rows.row(ctx, name(code), code) {
                if (isFrom) from = code else to = code
                host.host.close(); recompute()
            }.apply { if (code == chosen) { setBackgroundColor(Palette.INK); recolor(this, Palette.PAPER); isSelected = true } }
        }
        list.compactBar()
        val all = codes(repo.snapshot())
        // type to search (2026-11-18): a word of the name ("yen", "pound", "dollar") or the code ("JPY")
        val search = EditText(ctx).apply {
            hint = "Search currencies"
            setHintTextColor(Palette.INK); setTextColor(Palette.INK)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Ui.BODY_SP)
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
            background = null
            layoutParams = Ui.weighted()
            contentDescription = "Search currencies"
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    val q = e?.toString()?.trim()?.lowercase() ?: ""
                    list.emptyText = "No currency called \"${e.toString().trim()}\""
                    list.setItems(if (q.isEmpty()) all else all.filter { c ->
                        c.lowercase().startsWith(q) || name(c).lowercase().let { n -> n.startsWith(q) || n.split(' ', '-', '(').any { it.startsWith(q) } }
                    }, PagedListView.Place.FIRST)
                }
            })
        }
        s.body.addView(Ui.horizontal(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.rounded(ctx, Palette.PAPER, Palette.INK, 10f)
            setPadding(Ui.dp(ctx, 12f), 0, Ui.dp(ctx, 8f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, 52f)).apply {
                leftMargin = Ui.dp(ctx, Ui.MARGIN_DP); rightMargin = Ui.dp(ctx, Ui.MARGIN_DP); topMargin = Ui.dp(ctx, 12f); bottomMargin = Ui.dp(ctx, 8f)
            }
            addView(android.widget.ImageView(ctx).apply {
                setImageDrawable(IconDrawable(Icon.SEARCH, Ui.dp(ctx, 22f), Palette.INK))
                layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 22f), Ui.dp(ctx, 22f)).apply { rightMargin = Ui.dp(ctx, 10f) }
            })
            addView(search)
            setOnClickListener { search.requestFocus(); ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(search, 0) }
        })
        s.body.addView(list, Ui.fill())
        list.setItems(all)
        list.showIndex(all.indexOf(chosen).coerceAtLeast(0))
        host.host.open(s)
        // straight to typing: the box has the cursor and the keyboard is up
        search.post { search.requestFocus(); ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(search, 0) }
    }

    private fun recolor(v: View, c: Int) {
        if (v is TextView) v.setTextColor(c)
        if (v is android.widget.ImageView) (v.drawable as? IconDrawable)?.recolor(c)
        if (v is ViewGroup) for (i in 0 until v.childCount) recolor(v.getChildAt(i), c)
    }

    private companion object {
        val RANGES = listOf("5D", "1M", "3M", "1Y", "5Y", "Max")
        val ECB_USUAL = listOf("AUD", "BGN", "BRL", "CAD", "CHF", "CNY", "CZK", "DKK", "EUR", "GBP", "HKD", "HUF", "IDR", "ILS",
            "INR", "ISK", "JPY", "KRW", "MXN", "MYR", "NOK", "NZD", "PHP", "PLN", "RON", "SEK", "SGD", "THB", "TRY", "USD", "ZAR")
    }
}
