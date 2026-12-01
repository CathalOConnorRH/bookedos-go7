// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.calculator

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.calculator.core.CalcError
import com.bookedos.calculator.core.Category
import com.bookedos.calculator.core.Display
import com.bookedos.calculator.core.NumberInput
import com.bookedos.calculator.core.Unit
import com.bookedos.calculator.core.UnitConversions
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Icon
import com.bookedos.ui.IconDrawable
import com.bookedos.ui.PagedListView
import com.bookedos.ui.Palette
import com.bookedos.ui.Rows
import com.bookedos.ui.Sheet
import com.bookedos.ui.Ui
import java.math.BigDecimal
import java.math.MathContext

/**
 * Units, laid out like Currency (2026-11-17: "This entire process is also confusing. Also add type to search
 * and the pagination setup need to be better"):
 * - a search box: type "cup" or "fahrenheit", tap the unit, and the page switches to its kind;
 * - two rows, a unit each with its own amount: type in either and the other follows; Swap trades them;
 * - under them the same amount in every other unit of the kind (a tap makes that the bottom unit), paged with the slim
 *   bar. Numbers are cut to 7 significant digits ("0.0833333 ft"), the full value is in the row's own field.
 * The unit type (Length, Mass ...) is the header's button; its list, "Unit Type", searches as you type.
 */
/**
 * Units, as in the owner's picture (2026-11-18, "need units section in calc simplified like this"): Swap units at the top
 * right; a From box and a To box, each its label, the amount large, and its unit (a tap opens the list, which searches
 * every kind as you type); Clear; and a number pad that types into From (Swap converts the other way).
 * The unit type (Length, Mass ...) is the header's button; its list, "Unit Type", searches as you type. Temperatures add a sign key beside Clear.
 */
class UnitsPage(host: CalculatorActivity) : CalculatorActivity.Page(host) {
    override val title = "Units"
    private val ctx = host
    private val prefs = host.getSharedPreferences("units", android.content.Context.MODE_PRIVATE)
    private var category = runCatching { Category.valueOf(prefs.getString("category", "LENGTH")!!) }.getOrDefault(Category.LENGTH)
    private var top: Unit = unitFor(category, "input", 0)
    private var bottom: Unit = unitFor(category, "output", 1)
    /** The pad always types into From (2026-11-18: a highlighted box was "confusing"); Swap converts the other way. */
    private var typed = 0
    /** What is typed in the active box, as typed ("12.5", "-40"). */
    private var entry = prefs.getString("value", "1") ?: "1"
    private var problem: String? = null

    private val fromBox = AmountBox("From") { pickUnit(true) }
    private val toBox = AmountBox("To") { pickUnit(false) }
    private val status: TextView = Ui.text(ctx, "", 15f, 700).apply { visibility = View.INVISIBLE }
    private val sign: TextView = textButton("+/-", "Change sign") { if (entry.startsWith("-")) entry = entry.drop(1) else if (entry.isNotEmpty() && entry != "0") entry = "-$entry"; fromKeys = true; recompute() }

    override val view: View = Ui.vertical(ctx).apply {
        setPadding(Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 6f), Ui.dp(ctx, Ui.MARGIN_DP), Ui.dp(ctx, 10f))
        // Swap to the left of the two boxes, centred between them (2026-11-18); the boxes narrower to make room
        addView(Ui.horizontal(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(ctx, 10f) }
            addView(ImageView(ctx).apply {
                setImageDrawable(IconDrawable(Icon.SWAP, Ui.dp(ctx, 26f), Palette.INK))
                scaleType = ImageView.ScaleType.CENTER
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Palette.PAPER); setStroke(Ui.dp(ctx, 1.5f), Palette.INK)
                }
                layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 56f), Ui.dp(ctx, 56f)).apply { rightMargin = Ui.dp(ctx, 12f) }
                isClickable = true; isFocusable = true; contentDescription = "Swap units"
                setOnClickListener { swap() }
            })
            addView(Ui.vertical(ctx).apply {
                layoutParams = Ui.weighted()
                addView(fromBox.view)
                addView(toBox.view.also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.dp(ctx, 12f) })
            })
        })
        addView(Ui.horizontal(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, 52f))
            addView(sign)
            addView(status.apply { layoutParams = Ui.weighted(); setPadding(Ui.dp(ctx, 8f), 0, Ui.dp(ctx, 8f), 0) })
            addView(textButton("Clear", "Clear") { entry = ""; fromKeys = true; recompute() })
        })
        addView(Widgets.grid(ctx, listOf(
            listOf(digit("7"), digit("8"), digit("9")),
            listOf(digit("4"), digit("5"), digit("6")),
            listOf(digit("1"), digit("2"), digit("3")),
            listOf(digit(host.separators.decimal.toString(), "."), digit("0"), backspace()),
        ), gapDp = 10f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = Ui.dp(ctx, 4f) })
    }

    init { renderChrome(); recompute() }

    /** One of the two boxes: its label and amount on the left, its unit with the open mark on the right. */
    private inner class AmountBox(label: String, onUnit: () -> kotlin.Unit) {
        val amount: TextView = Ui.digits(ctx, "", 34f, 700).apply { maxLines = 1 }
        /** The cursor after the typed digits, From only: a steady ink bar (no blink, which would redraw the glass for ever). */
        val caret: View = View(ctx).apply {
            setBackgroundColor(Palette.INK)
            layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 3f), Ui.dpText(ctx, 38f)).apply { leftMargin = Ui.dp(ctx, 3f) }
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val unit: TextView = Ui.text(ctx, "", 19f).apply { layoutParams = Ui.weighted(); maxLines = 2 }
        val left = Ui.vertical(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.55f)
            setPadding(Ui.dp(ctx, 16f), 0, Ui.dp(ctx, 8f), 0)
            addView(Ui.text(ctx, label, 15f))
            addView(Ui.horizontal(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(amount)
                addView(caret)
            })
            isClickable = true; isFocusable = true
        }
        val right = Ui.horizontal(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.45f)
            setPadding(Ui.dp(ctx, 16f), 0, Ui.dp(ctx, 12f), 0)
            isClickable = true; isFocusable = true
            setOnClickListener { onUnit() }
            addView(unit)
            addView(ImageView(ctx).apply {
                setImageDrawable(IconDrawable(Icon.CHEVRON_DOWN, Ui.dp(ctx, 22f), Palette.INK))
                layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 22f), Ui.dp(ctx, 22f)).apply { leftMargin = Ui.dp(ctx, 8f) }
            })
        }
        val view: LinearLayout = Ui.horizontal(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, 92f))
            addView(this@AmountBox.left)
            addView(View(ctx).apply { setBackgroundColor(Palette.INK) }, LinearLayout.LayoutParams(Ui.dp(ctx, 1.5f), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                topMargin = Ui.dp(ctx, 22f); bottomMargin = Ui.dp(ctx, 22f)
            })
            addView(this@AmountBox.right)
        }
        fun active(@Suppress("UNUSED_PARAMETER") on: Boolean) { view.background = Ui.rounded(ctx, Palette.PAPER, Palette.INK, 12f, 1.5f) }
    }

    private fun textButton(label: String, desc: String, onClick: () -> kotlin.Unit) = Ui.text(ctx, label, 17f, 700).apply {
        gravity = Gravity.CENTER
        minWidth = Ui.dp(ctx, 64f)
        setPadding(Ui.dp(ctx, 10f), 0, Ui.dp(ctx, 4f), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        isClickable = true; isFocusable = true; contentDescription = desc
        setOnClickListener { onClick() }
    }

    private fun digit(label: String, insert: String = label) = Widgets.key(ctx, label, if (insert == ".") "Decimal point" else label, sizeSp = 30f) { type(insert) }

    private fun backspace(): View = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER
        background = Ui.rounded(ctx, Palette.PAPER, Palette.OUTLINE, 12f, 1.5f)
        isClickable = true; isFocusable = true; contentDescription = "Backspace"
        setOnClickListener { entry = entry.dropLast(1); if (entry == "-") entry = ""; fromKeys = true; recompute() }
        // held: clears all (2026-11-18)
        setOnLongClickListener { entry = ""; fromKeys = true; recompute(); true }
        addView(ImageView(ctx).apply { setImageDrawable(IconDrawable(Icon.BACKSPACE, Ui.dp(ctx, 30f), Palette.INK)) })
    }

    /** The pad: a digit or the decimal point into the active box; 15 characters at most, one point. */
    private fun type(c: String) {
        if (entry.length >= 15) return
        entry = when {
            c == "." && entry.contains('.') -> entry
            c == "." && (entry.isEmpty() || entry == "-") -> entry + "0."
            entry == "0" && c != "." -> c
            entry == "-0" && c != "." -> "-$c"
            else -> entry + c
        }
        fromKeys = true; recompute()
    }

    private fun unitFor(c: Category, key: String, fallback: Int): Unit {
        val id = prefs.getString("$key:${c.name}", null)
        val all = UnitConversions.units(c)
        return id?.let { runCatching { UnitConversions.unit(it) }.getOrNull() }?.takeIf { it.category == c }
            ?: defaultPair(c).getOrNull(fallback)?.let { d -> all.firstOrNull { it.id == d } } ?: all[minOf(fallback, all.size - 1)]
    }

    /** A first pair worth seeing for each kind: imperial on top, its metric partner under it. */
    private fun defaultPair(c: Category): List<String> {
        val all = UnitConversions.units(c)
        val metric = all.firstOrNull { it.region == com.bookedos.calculator.core.Region.METRIC && it != all.first() }
        return listOfNotNull(all.first().id, (metric ?: all.getOrNull(1))?.id)
    }

    override fun headerActions(h: HeaderView) { h.addText(category.title) { pickCategory() } }

    override fun save() {
        prefs.edit().putString("category", category.name).putString("input:${category.name}", top.id)
            .putString("output:${category.name}", bottom.id).putInt("typed", typed).putString("value", entry).apply()
    }

    // ------------------------------------------------------------------ maths

    /** Swap: the units trade boxes, and the amounts with them, so the same quantity reads the other way round. */
    private fun swap() {
        val t = top; top = bottom; bottom = t
        // the same quantity the other way round: what To showed is now typed into From
        entry = toBox.amount.text.toString().replace(host.separators.group?.toString() ?: "\u0000", "").replace(host.separators.decimal, '.')
        renderChrome(); recompute()
    }


    private fun recompute() {
        problem = null
        val (su, du) = if (typed == 0) top to bottom else bottom to top
        val src = if (typed == 0) fromBox else toBox
        val dst = if (typed == 0) toBox else fromBox
        src.amount.text = shownEntry()
        dst.amount.text = try {
            // nothing typed: both boxes empty, the cursor waiting in From (2026-11-18: Clear showing 0 was confusing)
            val a = entry.takeIf { it.isNotEmpty() && it != "-" && it != "-0." }?.let { BigDecimal(it.trimEnd('.')) }
            a?.let { plain(UnitConversions.convert(it, su, du).v, 8) } ?: ""
        } catch (e: CalcError) { problem = e.message; "" } catch (_: NumberFormatException) { "" }
        fromBox.active(true); toBox.active(false)
        // the cursor while typing; gone once the keys have rested CARET_REST_MS (2026-11-18: "detect if end user is
        // done typing to then hide the cursor"); an empty box keeps it, to show where typing starts
        if (fromKeys) showCaret()
        else { host.main.removeCallbacks(hideCaret); fromBox.caret.visibility = if (entry.isEmpty()) View.VISIBLE else View.INVISIBLE }
        fromKeys = false
        fromBox.amount.contentDescription = if (entry.isEmpty()) "From, empty" else "From ${fromBox.amount.text}"
        status.text = problem ?: ""
        status.visibility = if (problem == null) View.INVISIBLE else View.VISIBLE
        save()
    }

    /** Set by the pad and Clear just before a recompute: only typing brings the cursor up; a swap or a unit change does not. */
    private var fromKeys = false

    private val hideCaret = Runnable { if (entry.isNotEmpty()) fromBox.caret.visibility = View.INVISIBLE }

    private fun showCaret() {
        fromBox.caret.visibility = View.VISIBLE
        host.main.removeCallbacks(hideCaret)
        if (entry.isNotEmpty()) host.main.postDelayed(hideCaret, CARET_REST_MS)
    }

    override fun onHide() { host.main.removeCallbacks(hideCaret); if (entry.isNotEmpty()) fromBox.caret.visibility = View.INVISIBLE }

    /** The typed amount in the locale's form, the point kept while it is being typed ("12."). */
    private fun shownEntry(): String = entry.replace('.', host.separators.decimal)

    /** [v] with at most [digits] significant digits, no exponent. */
    private fun plain(v: BigDecimal, digits: Int): String =
        Display.plain(v.round(MathContext(digits)).stripTrailingZeros(), host.separators)

    // ------------------------------------------------------------------ drawing

    private fun renderChrome() {
        fromBox.unit.text = top.name; toBox.unit.text = bottom.name
        fromBox.right.contentDescription = "Top unit ${top.name}, change"
        toBox.right.contentDescription = "Bottom unit ${bottom.name}, change"
        fromBox.left.contentDescription = "From amount"; toBox.left.contentDescription = "To amount"
        // a tap on either amount brings the cursor back (in From, where the pad types)
        fromBox.left.setOnClickListener { showCaret() }; toBox.left.setOnClickListener { showCaret() }
        sign.visibility = if (category == Category.TEMPERATURE) View.VISIBLE else View.GONE
    }

    fun plural(name: String, v: BigDecimal): String {
        if (v.compareTo(BigDecimal.ONE) == 0 || name.endsWith("s") || name == "kelvin" || name.contains("per US") ||
            name.contains("per imperial") || name.contains("per liter") || name.contains("per 100")) return name
        if (name.startsWith("degree ")) return "degrees" + name.removePrefix("degree")
        val head = Regex("^(.*?)( per | of |\\s\\(|$)(.*)$").find(name) ?: return name
        val (word, sep, rest) = head.destructured
        val words = word.split(' ')
        val last = words.last()
        val many = when {
            last == "foot" -> "feet"
            last.endsWith("inch") -> last + "es"
            last.endsWith("century") -> last.dropLast(1) + "ies"
            last.endsWith("s") || last.endsWith("x") -> last
            else -> last + "s"
        }
        return (words.dropLast(1) + many).joinToString(" ") + sep + rest
    }



    /** A unit picked from the list: from another kind, the page switches to it with that unit in the box tapped. */
    private fun use(u: Unit, isTop: Boolean) {
        if (u.category != category) {
            save()
            category = u.category
            val other = unitFor(category, if (isTop) "output" else "input", if (isTop) 1 else 0).takeIf { it != u } ?: UnitConversions.units(category).first { it != u }
            if (isTop) { top = u; bottom = other } else { bottom = u; top = other }
            host.refreshChrome()
        } else if (isTop) { if (u == bottom) bottom = top; top = u } else { if (u == top) top = bottom; bottom = u }
        renderChrome(); recompute()
    }


    /** The unit list: this kind's units, and as you type, every kind's ("cup", "fahrenheit", "acre"). */
    private fun pickUnit(isTop: Boolean) {
        val s = Sheet(ctx, if (isTop) "Top unit" else "Bottom unit", scrolls = false) { host.host.close() }
        val chosen = if (isTop) top else bottom
        val here = UnitConversions.units(category)
        val everything = Category.values().flatMap { UnitConversions.units(it) }
        val l = PagedListView<Unit>(ctx, 60f) { u, _ ->
            Rows.row(ctx, u.name, if (u.category == category) u.symbol else "${u.symbol} · ${u.category.title}") {
                host.host.close(); hide(); use(u, isTop)
            }.apply { if (u == chosen) { setBackgroundColor(Palette.INK); recolor(this, Palette.PAPER); isSelected = true } }
        }
        l.compactBar()
        val search = EditText(ctx).apply {
            hint = "Search units"
            setHintTextColor(Palette.INK); setTextColor(Palette.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_SP)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            background = null
            layoutParams = Ui.weighted()
            contentDescription = "Search units"
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable?) {
                    val q = e?.toString()?.trim()?.lowercase() ?: ""
                    l.emptyText = "No unit called \"${e.toString().trim()}\""
                    l.setItems(if (q.isEmpty()) here else everything.filter { u ->
                        u.name.lowercase().let { n -> n.startsWith(q) || n.split(' ', '-').any { it.startsWith(q) } } ||
                            u.symbol.lowercase() == q || u.category.title.lowercase().startsWith(q)
                    }.sortedBy { if (it.name.lowercase().startsWith(q)) 0 else 1 }, PagedListView.Place.FIRST)
                }
            })
        }
        searchBox = search
        s.body.addView(Ui.horizontal(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.rounded(ctx, Palette.PAPER, Palette.INK, 10f)
            setPadding(Ui.dp(ctx, 12f), 0, Ui.dp(ctx, 8f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, 52f)).apply {
                leftMargin = Ui.dp(ctx, Ui.MARGIN_DP); rightMargin = Ui.dp(ctx, Ui.MARGIN_DP); topMargin = Ui.dp(ctx, 12f); bottomMargin = Ui.dp(ctx, 8f)
            }
            addView(ImageView(ctx).apply {
                setImageDrawable(IconDrawable(Icon.SEARCH, Ui.dp(ctx, 22f), Palette.INK))
                layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 22f), Ui.dp(ctx, 22f)).apply { rightMargin = Ui.dp(ctx, 10f) }
            })
            addView(search)
            setOnClickListener { search.requestFocus(); ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(search, 0) }
        })
        s.body.addView(l, Ui.fill())
        l.setItems(here)
        l.showIndex(here.indexOf(chosen).coerceAtLeast(0))
        host.host.open(s)
        search.post { search.requestFocus(); ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(search, 0) }
    }

    private var searchBox: EditText? = null
    private fun hide() { searchBox?.let { ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0) } }

    /** The unit type (Length, Mass ...): a list that searches as you type, by the type's name or any unit in it ("cup"). */
    private fun pickCategory() {
        val s = Sheet(ctx, "Unit Type", scrolls = false) { host.host.close() }
        val all = Category.values().toList()
        val cats = PagedListView<Category>(ctx, 56f) { c, _ ->
            Rows.row(ctx, c.title) {
                hide()
                if (c != category) {
                    save()
                    category = c; top = unitFor(c, "input", 0); bottom = unitFor(c, "output", 1)
                    if (bottom == top) bottom = UnitConversions.units(c).first { it != top }
                }
                host.host.close()
                host.refreshChrome()
                renderChrome(); recompute()
            }.apply { if (c == category) { setBackgroundColor(Palette.INK); isSelected = true; recolor(this, Palette.PAPER) } }
        }
        cats.compactBar()
        val search = searchField("Search unit types") { q ->
            cats.emptyText = "No unit type called \"$q\""
            val w = q.lowercase()
            cats.setItems(if (w.isEmpty()) all else all.filter { c ->
                c.title.lowercase().split(' ').any { it.startsWith(w) } ||
                    UnitConversions.units(c).any { u -> u.name.lowercase().split(' ', '-').any { it.startsWith(w) } || u.symbol.lowercase() == w }
            }.sortedBy { if (it.title.lowercase().startsWith(w)) 0 else 1 }, PagedListView.Place.FIRST)
        }
        s.body.addView(searchBoxRow(search))
        s.body.addView(cats, Ui.fill())
        cats.setItems(all)
        cats.showIndex(category.ordinal)
        host.host.open(s)
        search.post { search.requestFocus(); ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(search, 0) }
    }

    private fun searchField(hint: String, onText: (String) -> kotlin.Unit): EditText = EditText(ctx).apply {
        this.hint = hint
        setHintTextColor(Palette.INK); setTextColor(Palette.INK)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_SP)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        background = null
        layoutParams = Ui.weighted()
        contentDescription = hint
        Widgets.inkCursor(this)
        searchBox = this
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) { onText(e?.toString()?.trim() ?: "") }
        })
    }

    private fun searchBoxRow(search: EditText) = Ui.horizontal(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = Ui.rounded(ctx, Palette.PAPER, Palette.INK, 10f)
        setPadding(Ui.dp(ctx, 12f), 0, Ui.dp(ctx, 8f), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpText(ctx, 52f)).apply {
            leftMargin = Ui.dp(ctx, Ui.MARGIN_DP); rightMargin = Ui.dp(ctx, Ui.MARGIN_DP); topMargin = Ui.dp(ctx, 12f); bottomMargin = Ui.dp(ctx, 8f)
        }
        addView(ImageView(ctx).apply {
            setImageDrawable(IconDrawable(Icon.SEARCH, Ui.dp(ctx, 22f), Palette.INK))
            layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 22f), Ui.dp(ctx, 22f)).apply { rightMargin = Ui.dp(ctx, 10f) }
        })
        addView(search)
        setOnClickListener { search.requestFocus(); ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(search, 0) }
    }



    private fun recolor(v: View, c: Int) {
        if (v is TextView) v.setTextColor(c)
        if (v is ImageView) (v.drawable as? IconDrawable)?.recolor(c)
        if (v is ViewGroup) for (i in 0 until v.childCount) recolor(v.getChildAt(i), c)
    }

    private companion object { const val CARET_REST_MS = 3000L }
}
