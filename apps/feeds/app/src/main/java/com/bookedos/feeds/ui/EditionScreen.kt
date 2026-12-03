// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.ui

import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import com.bookedos.feeds.MainActivity
import com.bookedos.feeds.data.Edition
import com.bookedos.feeds.data.Editions
import com.bookedos.feeds.data.Scope
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Palette
import com.bookedos.ui.Ui
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The Edition's front page, laid out like a paper's: the date as a masthead, the lead story (the first article of the
 * first section that has a picture, else the first) with its picture and summary, then two columns of headlines under
 * their sections, as many as fit; Contents lists every article. Reading goes through the issue in order: the article
 * screen's next article is the issue's next one, and the place is kept apart from read state.
 */
class EditionScreen(host: MainActivity, private val edition: Edition) : Screen(host) {
    private val editions = Editions(host.store)
    private val order: List<Long> = editions.sections(edition.id).flatMap { it.second }
    private val body = Ui.vertical(host)

    override val view: View = Ui.vertical(host).apply {
        addView(HeaderView(host).apply {
            setTitle("Edition"); setNavigation { host.back() }
            addText("Contents") { host.push(ListScreen(host, "Contents", Scope.InEdition(edition.id))) }
            addText("Read", chosen = true) { open(editions.place(edition.id).coerceIn(0, maxOf(0, order.size - 1))) }
        })
        addView(Ui.hairline(host))
        addView(body, Ui.fill())
    }

    override fun onShow() = build()

    private fun open(i: Int) {
        if (order.isEmpty()) return
        editions.setPlace(edition.id, i)
        host.push(ArticleScreen(host, order, i, onIndex = { editions.setPlace(edition.id, it) }))
    }

    private val serifs = HashMap<Boolean, Typeface>()
    private fun serif(size: Float, bold: Boolean): Typeface = serifs.getOrPut(bold) {
        Typeface.create(fontFile("Literata", bold)?.let { Typeface.createFromFile(it) } ?: Typeface.SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }
    /** landscape or large type: the lead without its picture and with a shorter summary, so headlines keep room */
    private val tight: Boolean get() = host.resources.configuration.screenHeightDp < 700 || host.resources.configuration.fontScale > 1.15f
    private fun fontFile(stem: String, bold: Boolean): File? = File(host.filesDir, "fonts/$stem-${if (bold) "Bold" else "Regular"}.ttf").takeIf { it.exists() }

    private fun build() {
        body.removeAllViews()
        val m = Ui.dp(host, Ui.MARGIN_DP)
        val day = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.US).format(Date(edition.target))
        body.addView(Ui.text(host, day, 30f, 700).apply {
            typeface = serif(30f, true); gravity = Gravity.CENTER; setPadding(m, Ui.dp(host, 14f), m, 0)
        })
        val made = SimpleDateFormat("h:mm a", Locale.US)
        val late = edition.made - edition.target > 15 * 60_000
        body.addView(Ui.text(host, "Edition for ${made.format(Date(edition.target))}" + (if (late) ", made ${made.format(Date(edition.made))}" else "") +
            "  ·  ${edition.count} articles, ${edition.unread} unread", Ui.SMALL_SP).apply { gravity = Gravity.CENTER; setPadding(m, Ui.dp(host, 4f), m, Ui.dp(host, 10f)) })
        body.addView(rule(2f))
        if (order.isEmpty()) return
        val rows = host.store.rows(order).associateBy { it.id }
        val lead = order.firstOrNull { (rows[it]?.imageUrl ?: "").isNotEmpty() && host.pictures.cached(rows[it]!!.imageUrl) != null } ?: order.first()
        rows[lead]?.let { r ->
            val block = Ui.vertical(host).apply {
                setPadding(m, Ui.dp(host, 14f), m, Ui.dp(host, 12f)); isClickable = true
                setOnClickListener { open(order.indexOf(lead)) }
                contentDescription = "Lead story. ${r.title}"
            }
            (if (tight) null else host.pictures.thumb(r.imageUrl, Ui.dp(host, 200f)))?.let { bmp ->
                block.addView(ImageView(host).apply {
                    setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP; adjustViewBounds = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(host, 200f)).apply { bottomMargin = Ui.dp(host, 10f) })
            }
            block.addView(Ui.text(host, r.title, if (tight) 22f else 26f, 700).apply { typeface = serif(26f, true); maxLines = if (tight) 2 else 3; ellipsize = TextUtils.TruncateAt.END })
            block.addView(Ui.text(host, r.feedTitle + (if (r.author.isNotEmpty()) "  ·  " + r.author else ""), Ui.SMALL_SP).apply { setPadding(0, Ui.dp(host, 4f), 0, 0) })
            if (r.summary.isNotEmpty()) block.addView(Ui.text(host, r.summary, Ui.BODY_SP).apply {
                typeface = serif(17f, false); maxLines = if (tight) 2 else 4; ellipsize = TextUtils.TruncateAt.END; setPadding(0, Ui.dp(host, 6f), 0, 0)
            })
            body.addView(block)
        }
        body.addView(rule(1f))
        // two columns of headlines by section, filled down the left column then the right, as many as fit
        val cols = Ui.horizontal(host).apply { gravity = Gravity.TOP; setPadding(m, Ui.dp(host, 10f), m, 0) }
        val left = Ui.vertical(host); val right = Ui.vertical(host)
        cols.addView(left, Ui.weighted()); cols.addView(View(host).apply { setBackgroundColor(Palette.INK) }, LinearLayout.LayoutParams(maxOf(1, Ui.dp(host, 1f)), LinearLayout.LayoutParams.MATCH_PARENT).apply { leftMargin = Ui.dp(host, 12f); rightMargin = Ui.dp(host, 12f) })
        cols.addView(right, Ui.weighted())
        body.addView(cols, Ui.fill())
        val heads = ArrayList<View>()
        for ((section, ids) in editions.sections(edition.id)) {
            heads += Ui.text(host, section.uppercase(), 13f, 700).apply { setPadding(0, Ui.dp(host, 6f), 0, Ui.dp(host, 4f)); letterSpacing = 0.08f; tag = SECTION }
            for (id in ids) if (id != lead) rows[id]?.let { r ->
                heads += Ui.text(host, r.title, Ui.BODY_SP, if (r.read) 400 else 700).apply {
                    typeface = serif(17f, !r.read); maxLines = 3; ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, Ui.dp(host, 4f), 0, Ui.dp(host, 8f)); minHeight = Ui.dp(host, Ui.TAP_DP)
                    isClickable = true; setOnClickListener { open(order.indexOf(id)) }
                }
            }
        }
        // fill after measuring: each column takes headlines while they fit its height
        cols.post {
            val h = cols.height - cols.paddingTop
            var col = left; var used = 0
            var lastWasSection: View? = null
            for (v in heads) {
                v.measure(View.MeasureSpec.makeMeasureSpec(left.width.coerceAtLeast(1), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                if (used + v.measuredHeight > h) {
                    if (col === right) { lastWasSection?.let { right.removeView(it) }; break }
                    col = right; used = 0
                    // a section heading never stays at the foot of a column: it goes over with its first story
                    lastWasSection?.let { left.removeView(it); col.addView(it); used += it.measuredHeight }
                }
                col.addView(v); used += v.measuredHeight
                lastWasSection = if (v.tag == SECTION) v else null
            }
        }
    }

    private fun rule(dp: Float) = View(host).apply {
        setBackgroundColor(Palette.INK)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, Ui.dp(host, dp))).apply { leftMargin = Ui.dp(host, Ui.MARGIN_DP); rightMargin = Ui.dp(host, Ui.MARGIN_DP) }
    }

    private companion object { const val SECTION = "section" }
}
