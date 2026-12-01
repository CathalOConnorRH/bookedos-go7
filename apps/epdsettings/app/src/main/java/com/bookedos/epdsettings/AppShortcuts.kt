// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.epdsettings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.net.Uri
import android.content.res.XmlResourceParser
import org.xmlpull.v1.XmlPullParser

/**
 * An app's quick menu options: the shortcuts it declares in its manifest (what a long press on its icon offers), for the
 * Quick Panel (2026-10-07: "I also don't see options to add apps with quick menu options"). Read from the app's
 * own shortcuts XML, as a launcher reads them. An option whose activity this app may start (exported, no permission) is
 * opened from here; one whose activity only the home app may start (Chrome's "New tab") is opened by the bridge as root,
 * when it is no more than a component and an action. The ones an app publishes while it runs (Chrome's incognito tab)
 * only the home app can read.
 */
object AppShortcuts {
    class Option(val pkg: String, val id: String, val label: String, private val iconRes: Int, private val res: Resources, val intent: Intent, val viaBridge: Boolean) {
        fun icon(ctx: Context): Drawable? = try { if (iconRes != 0) res.getDrawable(iconRes, null) else ctx.packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
        /** The option's glyph alone, for the page's ink: the foreground of a launcher-style (adaptive) icon, zoomed to the
         *  glyph (its white disc is a blank white square on e-paper); null for any other icon. */
        fun glyph(ctx: Context): Drawable? = (icon(ctx) as? android.graphics.drawable.AdaptiveIconDrawable)?.foreground?.mutate()?.let { Zoom(it, 2f) }
    }

    /** [pkg]'s options, in the order it declares them. */
    fun of(ctx: Context, pkg: String): List<Option> {
        val pm = ctx.packageManager
        val out = mutableListOf<Option>()
        val launchers = try { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), PackageManager.GET_META_DATA) } catch (_: Exception) { emptyList() }
        for (ri in launchers) {
            val ai = ri.activityInfo ?: continue
            val xmlRes = ai.metaData?.getInt("android.app.shortcuts", 0) ?: 0
            if (xmlRes == 0) continue
            /* Chromium browsers (Chrome, Brave) declare the activity, and its shortcuts XML, in an isolated split: its
               resources are the split's, not the package's */
            val res = try {
                val pc = ctx.createPackageContext(pkg, 0)
                (ai.splitName?.let { pc.createContextForSplit(it) } ?: pc).resources
            } catch (_: Exception) { try { pm.getResourcesForApplication(ai.applicationInfo) } catch (_: Exception) { continue } }
            try { parse(ctx, pkg, res, xmlRes, out) } catch (_: Exception) {}
        }
        return out.distinctBy { it.id }
    }

    fun find(ctx: Context, pkg: String, id: String): Option? = of(ctx, pkg).firstOrNull { it.id == id }

    /** Opens it in a task of its own; false when the app refuses (it changed since it was added). */
    fun launch(ctx: Context, o: Option): Boolean {
        if (o.viaBridge) { val c = o.intent.component ?: return false; EinkEventService.emit(ctx, "LAUNCH ${c.flattenToString()} ${o.intent.action}"); return true }
        return try { ctx.startActivity(Intent(o.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); true } catch (_: Exception) { false }
    }

    /* Attributes by their android attribute id, as Android itself reads them: a shrunk app (Chrome) ships the XML with
       the namespace stripped, "shortcutId" and not "android:shortcutId", and a lookup by namespace finds nothing */
    private fun at(p: XmlResourceParser, attr: Int, name: String): Int {
        for (k in 0 until p.attributeCount) if (p.getAttributeNameResource(k) == attr || p.getAttributeName(k) == name) return k
        return -1
    }
    private fun str(res: Resources, p: XmlResourceParser, attr: Int, name: String): String? {
        val k = at(p, attr, name); if (k < 0) return null
        val rid = p.getAttributeResourceValue(k, 0)
        return if (rid != 0) try { res.getString(rid) } catch (_: Exception) { null } else p.getAttributeValue(k)
    }
    private fun ref(p: XmlResourceParser, attr: Int, name: String): Int { val k = at(p, attr, name); return if (k < 0) 0 else p.getAttributeResourceValue(k, 0) }
    private fun flag(p: XmlResourceParser, attr: Int, name: String, def: Boolean): Boolean { val k = at(p, attr, name); return if (k < 0) def else p.getAttributeBooleanValue(k, def) }

    /* closed when read (2026-10-09 audit): the parser holds a native block until then, and one was left open for every
       app read, each time the panel opened with an option on it and each time the editor listed the apps */
    private fun parse(ctx: Context, pkg: String, res: Resources, xmlRes: Int, out: MutableList<Option>) = res.getXml(xmlRes).use { p -> read(ctx, pkg, res, p, out) }

    private fun read(ctx: Context, pkg: String, res: Resources, p: XmlResourceParser, out: MutableList<Option>) {
        var id: String? = null; var label: String? = null; var icon = 0; var enabled = true; var intent: Intent? = null
        val aId = android.R.attr.shortcutId; val aShort = android.R.attr.shortcutShortLabel; val aLong = android.R.attr.shortcutLongLabel
        val aIcon = android.R.attr.icon; val aEnabled = android.R.attr.enabled; val aAction = android.R.attr.action
        val aPkg = android.R.attr.targetPackage; val aCls = android.R.attr.targetClass; val aData = android.R.attr.data
        val aName = android.R.attr.name; val aValue = android.R.attr.value
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.START_TAG -> when (p.name) {
                    "shortcut" -> {
                        id = str(res, p, aId, "shortcutId"); label = str(res, p, aShort, "shortcutShortLabel") ?: str(res, p, aLong, "shortcutLongLabel")
                        icon = ref(p, aIcon, "icon"); enabled = flag(p, aEnabled, "enabled", true); intent = null
                    }
                    /* several intents make a back stack; the last one is the screen it opens */
                    "intent" -> if (id != null) {
                        val i = Intent(str(res, p, aAction, "action") ?: Intent.ACTION_VIEW)
                        val tp = str(res, p, aPkg, "targetPackage"); val tc = str(res, p, aCls, "targetClass")
                        if (tp != null && tc != null) i.component = ComponentName(tp, tc)
                        str(res, p, aData, "data")?.let { i.data = Uri.parse(it) }
                        intent = i
                    }
                    "extra" -> intent?.let { i -> val n = str(res, p, aName, "name"); val v = str(res, p, aValue, "value"); if (n != null && v != null) i.putExtra(n, v) }
                    /* <categories> is the shortcut's own (a conversation, say), not its intent's: not added */
                }
                XmlPullParser.END_TAG -> if (p.name == "shortcut") {
                    val i = intent; val sid = id; val l = label
                    if (enabled && i != null && sid != null && !l.isNullOrBlank()) {
                        if (startable(ctx, i)) out += Option(pkg, sid, l, icon, res, i, viaBridge = false)
                        else if (bridgeable(i)) out += Option(pkg, sid, l, icon, res, i, viaBridge = true)
                    }
                    id = null; intent = null
                }
            }
        }
    }

    /** [d] drawn [k] times larger about its centre (an adaptive icon's layer is 108 units, of which 72 show). */
    private class Zoom(private val d: Drawable, private val k: Float) : Drawable() {
        override fun draw(c: android.graphics.Canvas) { val b = bounds; c.save(); c.scale(k, k, b.exactCenterX(), b.exactCenterY()); d.bounds = b; d.draw(c); c.restore() }
        override fun setAlpha(alpha: Int) { d.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { d.colorFilter = cf }
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** The bridge may start it for us: a component in the app itself and an action, nothing else (it checks the same). */
    private val NAME = Regex("[A-Za-z0-9._$]+")
    private fun bridgeable(i: Intent): Boolean {
        val c = i.component ?: return false
        return i.data == null && (i.extras?.isEmpty ?: true) && i.categories.isNullOrEmpty() && i.action?.matches(Regex("[A-Za-z0-9._]+")) == true &&
            c.packageName.matches(NAME) && c.className.matches(NAME)
    }

    /** This app may start it: an exported activity that asks for no permission. */
    private fun startable(ctx: Context, i: Intent): Boolean = try {
        val ri = ctx.packageManager.resolveActivity(i, 0); val a = ri?.activityInfo
        a != null && a.exported && a.permission == null
    } catch (_: Exception) { false }
}
