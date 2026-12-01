// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.data

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Something the status line can show. [key] names it in the stored layout, [label] in the status line settings. */
enum class StatusItem(val key: String, val label: String) {
    CLOCK("clock", "Clock"),
    BATTERY("battery", "Battery"),
    TITLE("title", "Book title"),
    CHAPTER("chapter", "Chapter"),
    PAGE("page", "Page"),
    PERCENT("percent", "% completed"),
    CHAPTER_TIME("chapterTime", "Time left in chapter"),
    BOOK_TIME("bookTime", "Time left in book");

    companion object { fun of(key: String): StatusItem? = entries.firstOrNull { it.key == key } }
}

/** A place on the page for status items: the left, center or right of the bar at the top or at the foot. */
enum class StatusZone(val key: String, val top: Boolean) {
    TOP_LEFT("topLeft", true), TOP_CENTER("topCenter", true), TOP_RIGHT("topRight", true),
    BOTTOM_LEFT("bottomLeft", false), BOTTOM_CENTER("bottomCenter", false), BOTTOM_RIGHT("bottomRight", false);

    companion object {
        fun of(key: String): StatusZone? = entries.firstOrNull { it.key == key }
        /** a bar's zones, left to right */
        fun bar(top: Boolean): List<StatusZone> = entries.filter { it.top == top }
    }
}

/** INK is the page's own ink (black on paper, white in dark mode); GREY is the quieter status grey. */
enum class StatusTone(val key: String) { INK("ink"), GREY("grey") }

/**
 * What the reader knows about the page on screen, for [StatusLayout.texts]. Empty (or 0, or -1) is "not known yet",
 * and that item then shows nothing.
 */
data class StatusFacts(
    val clock: String = "",
    val battery: String = "",
    /** the book's title as it names itself */
    val title: String = "",
    /** the contents entry the page is in, as the book names it */
    val chapter: String = "",
    /** the page as a reader counts them, 1-based, of [pages] */
    val page: Int = 0,
    val pages: Int = 0,
    val percent: Int = -1,
    /** "12 min left" or "Learning your pace" (ReadingTime), for the chapter and for the book */
    val chapterLeft: String = "",
    val bookLeft: String = "",
)

/**
 * The status line: which items show, in which of six zones (the left, center and right of a bar at the top and one at
 * the foot) and in what order, and each item's tone and size. An item is in at most one zone; items in one zone are
 * drawn on one line, joined by [SEPARATOR]. PageView draws it; both readers and the settings' preview use it.
 *
 * Either line can be switched off whole ([on], [setOn], 2026-10-01): its items keep their places, tones and sizes
 * for when it comes back, nothing of it is drawn, and it takes no room on the page.
 *
 * Stored as one versioned JSON string (Prefs.statusLayout). Sizes are the status text's pixel size on the panel, in the
 * steps of [SIZES]; [DEFAULT_SIZE] is the 28 px the line has used since 2026-09-21. Only styles that differ from the
 * default are stored, so an item nobody touched follows a change of the default; a line that is off is listed under
 * "off", and a layout with both lines on is stored as it always was.
 */
class StatusLayout private constructor(
    private val zones: Map<StatusZone, MutableList<StatusItem>>,
    private val styles: MutableMap<StatusItem, Style>,
    /** the lines switched off: true the top, false the foot */
    private val off: MutableSet<Boolean> = mutableSetOf(),
) {
    data class Style(val tone: StatusTone = StatusTone.GREY, val size: Int = DEFAULT_SIZE)

    fun items(zone: StatusZone): List<StatusItem> = zones.getValue(zone).toList()
    /** the place [item] is in, whether or not that place's line is on; null when it has none */
    fun zoneOf(item: StatusItem): StatusZone? = zones.entries.firstOrNull { item in it.value }?.key
    /** Whether the top line (or the bottom one) is switched on. */
    fun on(top: Boolean): Boolean = top !in off
    /** Switches the top line (or the bottom one) on or off; its items stay where they are. */
    fun setOn(top: Boolean, on: Boolean): StatusLayout { if (on) off.remove(top) else off.add(top); return this }
    /** Whether [item] is drawn on the page: it has a place, and that place's line is on. */
    fun shows(item: StatusItem): Boolean = zoneOf(item)?.let { on(it.top) } == true
    /** the items with no place, in the settings' order */
    val hidden: List<StatusItem> get() = StatusItem.entries.filter { zoneOf(it) == null }
    fun isEmpty(top: Boolean): Boolean = StatusZone.bar(top).all { zones.getValue(it).isEmpty() }

    fun style(item: StatusItem): Style = styles[item] ?: Style()
    fun tone(item: StatusItem): StatusTone = style(item).tone
    fun size(item: StatusItem): Int = style(item).size
    /** The largest size on a bar, which sets its height; 0 when the bar is empty or switched off. */
    fun maxSize(top: Boolean): Int = if (!on(top)) 0 else StatusZone.bar(top).flatMap { zones.getValue(it) }.maxOfOrNull { size(it) } ?: 0

    /**
     * Puts [item] in [zone] at [index] of that zone's items, counted without [item] itself; out of range (or -1) puts it
     * at the end. It leaves the zone it was in, so a move within a zone is a reorder.
     */
    fun move(item: StatusItem, zone: StatusZone, index: Int = -1): StatusLayout {
        remove(item)
        val list = zones.getValue(zone)
        if (index in 0..list.size) list.add(index, item) else list.add(item)
        return this
    }

    /** Takes [item] off the page; its tone and size are kept for when it comes back. */
    fun remove(item: StatusItem): StatusLayout { for (l in zones.values) l.remove(item); return this }

    fun setTone(item: StatusItem, tone: StatusTone): StatusLayout = setStyle(item, style(item).copy(tone = tone))

    /** Sets [item]'s size to the step nearest [px]. */
    fun setSize(item: StatusItem, px: Int): StatusLayout = setStyle(item, style(item).copy(size = snap(px)))

    /** One size step larger (+1) or smaller (-1); false when [item] is already at that end. */
    fun step(item: StatusItem, by: Int): Boolean {
        val i = SIZES.indexOf(size(item)) + by
        if (i !in SIZES.indices) return false
        setSize(item, SIZES[i]); return true
    }

    private fun setStyle(item: StatusItem, s: Style): StatusLayout { if (s == Style()) styles.remove(item) else styles[item] = s; return this }

    fun copy(): StatusLayout = StatusLayout(zones.mapValues { it.value.toMutableList() }, styles.toMutableMap(), off.toMutableSet())

    fun toJson(): String {
        val z = JSONObject(); for (zone in StatusZone.entries) z.put(zone.key, JSONArray(zones.getValue(zone).map { it.key }))
        val s = JSONObject(); for (item in StatusItem.entries) styles[item]?.let { s.put(item.key, JSONObject().put("tone", it.tone.key).put("size", it.size)) }
        val o = JSONObject().put("v", VERSION).put("zones", z).put("styles", s)
        if (off.isNotEmpty()) o.put("off", JSONArray(listOf(true, false).filter { it in off }.map { if (it) "top" else "bottom" }))
        return o.toString()
    }

    override fun equals(other: Any?): Boolean = other is StatusLayout && other.toJson() == toJson()
    override fun hashCode(): Int = toJson().hashCode()
    override fun toString(): String = toJson()

    /**
     * What each item says on this page, from [f]. Both readers and the preview come through here, so the rules are the
     * same everywhere: the title in capitals; the chapter by Chapters.displayName ("1" reads "Chapter 1"), and not at
     * all when it is only the book's title and the title is on the page too; the times with where they count to.
     */
    fun texts(f: StatusFacts): Map<StatusItem, String> {
        val title = f.title.trim()
        val chapter = f.chapter.trim().let { c -> if (c.isEmpty() || (shows(StatusItem.TITLE) && title.isNotEmpty() && c.equals(title, ignoreCase = true))) "" else Chapters.displayName(c) }
        fun left(s: String, where: String) = when { s.isBlank() -> ""; s.startsWith("Learning") -> s; else -> "$s $where" }
        return mapOf(
            StatusItem.CLOCK to f.clock,
            StatusItem.BATTERY to f.battery,
            StatusItem.TITLE to title.uppercase(),
            StatusItem.CHAPTER to chapter,
            StatusItem.PAGE to (if (f.pages > 0 && f.page > 0) "Page ${f.page} of ${f.pages}" else ""),
            StatusItem.PERCENT to (if (f.percent >= 0) "${f.percent}% completed" else ""),
            StatusItem.CHAPTER_TIME to left(f.chapterLeft, "in chapter"),
            StatusItem.BOOK_TIME to left(f.bookLeft, "in book"),
        )
    }

    companion object {
        const val VERSION = 1
        /** status text sizes, px on the panel; 28 is the line as it has been, the rest are steps either side of it */
        val SIZES = intArrayOf(22, 25, 28, 32, 36, 40, 46)
        const val DEFAULT_SIZE = 28
        /** between two items in one zone, as on the shelf's line under a book */
        const val SEPARATOR = "  ·  "

        private fun snap(px: Int): Int = SIZES.minByOrNull { abs(it - px) }!!
        private fun blank() = StatusLayout(StatusZone.entries.associateWith { mutableListOf<StatusItem>() }, mutableMapOf())

        /** Nothing on either bar. */
        fun empty(): StatusLayout = blank()

        /** A new install's line, the same as the old settings' defaults: clock and title at the top, page and percent at the foot. */
        fun default(): StatusLayout = migrate(showClock = true, showTitle = true, showChapter = false, bottomSlots = listOf("page", "percent"))

        /**
         * From the old settings (before 2026-09-23), so everything stays where it was: the clock at the top left, the
         * title top center, the chapter top right (top center when the title is off), and the old bottom slots in order
         * to the bottom left, center and right. The old bottom line could repeat the clock or the title that the top already
         * showed; an item is now in one place, so the top keeps it and that bottom slot stays empty.
         */
        fun migrate(showClock: Boolean, showTitle: Boolean, showChapter: Boolean, bottomSlots: List<String>): StatusLayout {
            val l = blank()
            if (showClock) l.move(StatusItem.CLOCK, StatusZone.TOP_LEFT)
            if (showTitle) l.move(StatusItem.TITLE, StatusZone.TOP_CENTER)
            if (showChapter) l.move(StatusItem.CHAPTER, if (showTitle) StatusZone.TOP_RIGHT else StatusZone.TOP_CENTER)
            val old = mapOf("page" to StatusItem.PAGE, "percent" to StatusItem.PERCENT, "chapter" to StatusItem.CHAPTER_TIME,
                "book" to StatusItem.BOOK_TIME, "clock" to StatusItem.CLOCK, "title" to StatusItem.TITLE)
            for ((i, key) in bottomSlots.take(3).withIndex()) {
                val item = old[key] ?: continue
                if (l.zoneOf(item) == null) l.move(item, StatusZone.bar(false)[i])
            }
            return l
        }

        /**
         * A stored layout, or null when [json] is not one (blank, not JSON, no zones). Items and zones this version does
         * not know are skipped, an item listed twice stays where it is first listed, and sizes snap to [SIZES], so a
         * layout from a newer version still reads as much of itself as it can.
         */
        fun parse(json: String?): StatusLayout? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                val z = o.optJSONObject("zones") ?: return null
                val l = blank()
                for (zone in StatusZone.entries) {
                    val a = z.optJSONArray(zone.key) ?: continue
                    for (i in 0 until a.length()) { val item = StatusItem.of(a.optString(i)) ?: continue; if (l.zoneOf(item) == null) l.zones.getValue(zone).add(item) }
                }
                val s = o.optJSONObject("styles")
                if (s != null) for (item in StatusItem.entries) {
                    val st = s.optJSONObject(item.key) ?: continue
                    val tone = StatusTone.entries.firstOrNull { it.key == st.optString("tone") } ?: StatusTone.GREY
                    l.setStyle(item, Style(tone, snap(st.optInt("size", DEFAULT_SIZE))))
                }
                val f = o.optJSONArray("off")
                if (f != null) for (i in 0 until f.length()) when (f.optString(i)) { "top" -> l.off.add(true); "bottom" -> l.off.add(false) }
                l
            } catch (_: Exception) { null }
        }

        /** "84%", or "84% charging" while the charger is filling it; "" when the level is not known. */
        fun batteryText(level: Int, scale: Int, charging: Boolean): String {
            if (level < 0 || scale <= 0) return ""
            val pct = (level * 100 / scale).coerceIn(0, 100)
            return if (charging) "$pct% charging" else "$pct%"
        }

        /** The clock as the status line shows it: "12:54 PM". */
        fun clockText(millis: Long = System.currentTimeMillis()): String =
            java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(millis))
    }
}
