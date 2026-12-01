// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.ComponentName
import android.content.Context

/**
 * What the Quick Panel shows, and in what order (2026-10-07: "end user needs to be able to edit what shows in
 * there"). Rows span the panel; tiles that follow one another form a grid of [PanelLayout.COLUMNS].
 */
enum class PanelItem(val key: String, val title: String, val row: Boolean) {
    STATUS("status", "Status", true),
    BRIGHTNESS("bright", "Brightness", true),
    WARMTH("warm", "Warmth", true),
    REFRESH("refresh", "Refresh", true),
    ROTATE("rotate", "Rotate", true),
    WIFI("wifi", "Wi-Fi", false),
    BLUETOOTH("bt", "Bluetooth", false),
    AIRPLANE("airplane", "Airplane", false),
    CLEAN("clean", "Clean", false),
    EINK("eink", "E-Ink", false),
    SLEEP("sleep", "Sleep", false),
    POWER("power", "Power", false),
    SETTINGS("settings", "Settings", false),
    NIGHT("night", "Night", false),
    INK("ink", "Ink boost", false),
    ADJUST("adjust", "Adjust", false),
    ALERTS("alerts", "Alerts", false),
    // Android's own quick settings, as tiles (2026-10-07: "add the quick functionalities apps are able to utilize in android")
    DARK("dark", "Dark theme", false),
    DND("dnd", "Do Not Disturb", false),
    SAVER("saver", "Battery Saver", false),
    LOCATION("location", "Location", false);

    companion object { fun of(key: String) = values().firstOrNull { it.key == key } }
}

/**
 * The panel's entries are keys: a [PanelItem]'s key; "tile:" and the component of another app's Quick Settings tile (a
 * TileService: what an app puts in Android's quick settings, run through SystemUI by the bridge); "app:" and a package
 * (the app itself, opened); "sc:", a package, "/" and a shortcut id (one of the app's quick menu options, AppShortcuts).
 */
object PanelLayout {
    const val COLUMNS = 4
    const val APP_TILE = "tile:"
    const val APP = "app:"
    const val SHORTCUT = "sc:"
    /** The panel as it was before it could be edited, with the status of the icons beside the battery on top, and Dark
     *  theme (2026-10-07: "also add dark mode as an option for the quick menu"). Since 2026-11-19 the default is
     *  The owner's own panel on the Go 7 (Clean left out; it stays in the editor's hidden list). */
    val DEFAULT: List<String> = listOf(PanelItem.STATUS, PanelItem.BRIGHTNESS, PanelItem.WARMTH, PanelItem.REFRESH, PanelItem.ROTATE,
        PanelItem.WIFI, PanelItem.BLUETOOTH, PanelItem.AIRPLANE, PanelItem.EINK, PanelItem.SLEEP, PanelItem.POWER,
        PanelItem.SETTINGS, PanelItem.DARK).map { it.key }

    fun appTile(component: ComponentName) = APP_TILE + component.flattenToString()
    fun componentOf(key: String): ComponentName? = if (key.startsWith(APP_TILE)) ComponentName.unflattenFromString(key.removePrefix(APP_TILE)) else null
    fun app(pkg: String) = APP + pkg
    fun shortcut(pkg: String, id: String) = "$SHORTCUT$pkg/$id"
    /** The app an "app:" or "sc:" key opens, and the shortcut id of an "sc:" key. */
    fun appOf(key: String): String? = when {
        key.startsWith(APP) -> key.removePrefix(APP)
        key.startsWith(SHORTCUT) -> key.removePrefix(SHORTCUT).substringBefore('/')
        else -> null
    }
    fun shortcutIdOf(key: String): String? = if (key.startsWith(SHORTCUT)) key.removePrefix(SHORTCUT).substringAfter('/', "") else null
    private fun pkgName(p: String) = p.isNotEmpty() && p.all { it.isLetterOrDigit() || it == '.' || it == '_' } && !p.startsWith('.') && !p.endsWith('.')
    /** A key the panel can show: a built-in, an app tile's well-formed component, an app, or an app's option. */
    fun known(key: String) = PanelItem.of(key) != null ||
        (key.startsWith(APP_TILE) && key.removePrefix(APP_TILE).let { c -> c.count { it == '/' } == 1 && !c.startsWith('/') && !c.endsWith('/') }) ||
        (key.startsWith(APP) && pkgName(key.removePrefix(APP))) ||
        (key.startsWith(SHORTCUT) && key.removePrefix(SHORTCUT).let { c -> c.count { it == '/' } == 1 && pkgName(c.substringBefore('/')) && c.substringAfter('/').isNotEmpty() && ',' !in c })
    fun isRow(key: String) = PanelItem.of(key)?.row == true

    /** A saved list: unknown and repeated keys dropped; nothing saved is the default. An empty panel is allowed (",": nothing). */
    fun parse(s: String?): List<String> {
        if (s == null) return DEFAULT
        return s.split(',').map { it.trim() }.filter { it.isNotEmpty() && known(it) }.distinct()
    }

    fun serialize(keys: List<String>): String = if (keys.isEmpty()) "," else keys.joinToString(",")

    /** The built-ins that can be added: every one not shown, in the order the enum lists them. */
    fun hidden(shown: List<String>): List<PanelItem> = PanelItem.values().filter { it.key !in shown }

    /** [key] taken out and put back at [index] of the list without it (clamped to its ends). */
    fun moveTo(keys: List<String>, key: String, index: Int): List<String> {
        if (key !in keys) return keys
        val rest = keys.filter { it != key }
        return rest.toMutableList().apply { add(index.coerceIn(0, rest.size), key) }
    }

    /** One item where the editor draws it: its box, and whether it is a row (full width) or a tile. */
    data class Slot(val key: String, val l: Float, val t: Float, val r: Float, val b: Float, val row: Boolean)

    /**
     * Where a dragged item lands, as an index in the list without it, for a finger at ([x], [y]) over [slots] (the panel
     * as drawn, in order, the dragged one still in its place). Over a tile, its left half is before it and its right half
     * after; over a row, its top half and bottom half. Over the dragged item itself, or over nothing nearer another, it
     * stays where it is; past everything, the nearest item decides.
     */
    fun dropIndex(slots: List<Slot>, dragged: String, x: Float, y: Float): Int {
        val own = slots.indexOfFirst { it.key == dragged }
        val others = slots.filter { it.key != dragged }
        if (others.isEmpty()) return 0
        fun inside(s: Slot) = x >= s.l && x < s.r && y >= s.t && y < s.b
        if (own >= 0 && inside(slots[own])) return own
        fun gap(s: Slot): Float { val dx = maxOf(s.l - x, 0f, x - s.r); val dy = maxOf(s.t - y, 0f, y - s.b); return dx * dx + dy * dy }
        val hit = others.firstOrNull(::inside) ?: others.minByOrNull(::gap)!!
        val i = others.indexOf(hit)
        val after = if (hit.row) y >= (hit.t + hit.b) / 2 else x >= (hit.l + hit.r) / 2
        return if (after) i + 1 else i
    }

    /** [key] one place up (-1) or down (+1); at an end it stays. */
    fun move(keys: List<String>, key: String, delta: Int): List<String> {
        val i = keys.indexOf(key); val j = i + delta
        if (i < 0 || j < 0 || j >= keys.size) return keys
        return keys.toMutableList().apply { this[i] = this[j]; this[j] = key }
    }

    /** The panel's blocks in order: a row on its own, consecutive tiles in grid lines of [COLUMNS]. */
    fun blocks(keys: List<String>): List<List<String>> {
        val out = mutableListOf<List<String>>(); var line = mutableListOf<String>()
        for (k in keys) {
            if (isRow(k)) { if (line.isNotEmpty()) { out += line; line = mutableListOf() }; out += listOf(k) }
            else { line += k; if (line.size == COLUMNS) { out += line; line = mutableListOf() } }
        }
        if (line.isNotEmpty()) out += line
        return out
    }

    private const val PREFS = "quick_panel"
    private const val KEY = "items"
    /** Device-protected, as the app's other files: the panel opens before the first unlock too. */
    private fun prefs(ctx: Context) = ctx.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun load(ctx: Context): List<String> = parse(prefs(ctx).getString(KEY, null))
    fun save(ctx: Context, keys: List<String>) { prefs(ctx).edit().putString(KEY, serialize(keys)).apply() }
    fun reset(ctx: Context) { prefs(ctx).edit().remove(KEY).apply() }
}
