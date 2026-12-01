// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.bookedos.appsetup.core.Catalog
import com.bookedos.appsetup.core.Choice
import com.bookedos.appsetup.core.Group
import com.bookedos.appsetup.core.GroupState
import com.bookedos.appsetup.core.Status
import com.bookedos.ui.ActionRow
import com.bookedos.ui.DaemonRegion
import com.bookedos.ui.HeaderView
import com.bookedos.ui.Palette
import com.bookedos.ui.Ui

/**
 * Settings > Apps > App stores & microG (the design of 2026-11-16 and its review): choose what
 * you want first, see exactly what will be installed and what it connects to, watch each app download, get checked
 * and install, then finish in each app's own screens. Ink on paper, no motion, no dialogs or toasts; the back arrow
 * and the back gesture take the same path, and never stop the work (it belongs to [Work]).
 */
open class MainActivity : Activity() {
    /** True in [SetupStepActivity]: the same pages as one step of first-time setup, which then carries on. */
    protected open val inSetup: Boolean get() = false

    companion object {
        /** Shown before anything is chosen and again above Install: the person runs these downloads, at their own risk. */
        const val RISK = "This tool accesses third-party services; use at your own risk."
    }

    enum class Page(val title: String) { HOME("App stores & microG"), CONFIRM("Install apps"), PROGRESS("Installing"), FINISH("Finish setting up"), REMOVE("Remove apps"),
        SKIPPED("App stores & microG"), QUEUED("App stores & microG") }

    private lateinit var header: HeaderView
    private lateinit var body: LinearLayout
    private lateinit var actions: ActionRow
    private lateinit var region: DaemonRegion
    var page = Page.HOME; private set
    private var shown = false
    private var shape: String? = null
    /** The group whose Remove was tapped once (the second tap removes it). */
    private var removing: Group? = null
    private val rowLines = HashMap<String, TextView>()
    private val listener: () -> Unit = { if (shown) render() }
    private val back = OnBackInvokedCallback { navigateBack() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.apply(this)
        Work.init(this)
        header = HeaderView(this)
        body = Ui.vertical(this)
        actions = ActionRow(this)
        val root = Ui.vertical(this).apply {
            setBackgroundColor(Palette.PAPER)
            addView(header)
            addView(FrameLayout(this@MainActivity).apply { layoutParams = Ui.fill(); addView(body, FrameLayout.LayoutParams(-1, -1)) })
            addView(actions)
        }
        Ui.insetForSystemBars(root)
        setContentView(root)
        region = DaemonRegion(this) { shown }
        region.attach()
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        page = savedInstanceState?.getString("page")?.let { runCatching { Page.valueOf(it) }.getOrNull() } ?: when (Work.phase) {
            Work.Phase.CHECKING, Work.Phase.READY -> Page.CONFIRM
            Work.Phase.RUNNING -> if (inSetup) Page.QUEUED else Page.PROGRESS
            else -> Page.HOME
        }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("page", page.name) }

    override fun onResume() {
        super.onResume()
        shown = true; shape = null
        Work.listen(listener)
        render()
    }

    override fun onPause() { super.onPause(); shown = false; Work.unlisten(listener) }

    override fun onDestroy() { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back); super.onDestroy() }

    // ------------------------------------------------------------------ pages

    fun open(p: Page) { page = p; removing = null; shape = null; render() }

    /** Setup goes on to its next page. */
    private fun done() { setResult(RESULT_OK); finish() }

    fun navigateBack() {
        if (inSetup && (page == Page.HOME || page == Page.QUEUED)) { setResult(RESULT_CANCELED); finish(); return }
        when (page) {
            Page.HOME -> finish()
            Page.PROGRESS -> { if (Work.phase == Work.Phase.DONE || Work.phase == Work.Phase.FAILED) Work.reset(); open(Page.HOME) }
            Page.CONFIRM -> { Work.reset(); open(Page.HOME) }
            Page.FINISH -> { Work.reset(); open(Page.HOME) }
            Page.REMOVE, Page.SKIPPED, Page.QUEUED -> open(Page.HOME)
        }
    }

    /** Rebuilds the page when what it shows changed shape; otherwise only the Installing rows' lines change. */
    fun render() {
        if (page == Page.CONFIRM && Work.phase == Work.Phase.RUNNING) page = if (inSetup) Page.QUEUED else Page.PROGRESS
        val device = Work.device()
        val journal = Work.journal()
        val key = listOf(page, Work.phase, Work.plan.map { it.pkg.id }, Work.message, removing, device.mapValues { it.value.versionCode to it.value.rightKey },
            journal.owned.keys, journal.run).toString()
        if (key == shape) { updateRows(); return }
        shape = key
        header.setTitle(if (page == Page.CONFIRM && Work.updates) "Check for updates" else page.title)
        header.setNavigation(if (page == Page.HOME || inSetup) "Back" else "Back to App stores & microG") { navigateBack() }
        body.removeAllViews(); rowLines.clear()
        when (page) {
            Page.HOME -> if (inSetup) setupHome(device) else home(device, journal)
            Page.CONFIRM -> confirm()
            Page.PROGRESS -> progress()
            Page.FINISH -> finishPage()
            Page.REMOVE -> removePage(journal, device)
            Page.SKIPPED -> skipped()
            Page.QUEUED -> queued()
        }
    }

    private fun updateRows() {
        for ((id, tv) in rowLines) {
            val s = Work.rows[id]?.let { Work.line(it) } ?: continue
            if (tv.text.toString() != s) { tv.text = s; tv.post { region.region(tv) } }
        }
    }

    // ------------------------------------------------------------------ building blocks

    private val m get() = Ui.dp(this, Ui.MARGIN_DP)

    private fun section(top: Float = 0f): LinearLayout = Ui.vertical(this).apply {
        setPadding(m, Ui.dp(context, top), m, 0); body.addView(this)
    }

    private fun heading(s: String, lines: List<String> = emptyList()) = section(12f).apply {
        addView(Ui.text(context, s, 26f, 700).apply { isAccessibilityHeading = true; maxLines = 3 })
        for (l in lines) addView(Ui.text(context, l, Ui.BODY_SP).apply { setLineSpacing(0f, 1.2f) }, Ui.matchWrap().apply { topMargin = Ui.dp(context, 8f) })
    }

    private fun error(s: String?) {
        if (s == null) return
        section(14f).addView(Ui.text(this, s, Ui.BODY_SP, 500).apply {
            setPadding(Ui.dp(context, 14f), Ui.dp(context, 12f), Ui.dp(context, 14f), Ui.dp(context, 12f))
            background = Ui.rounded(context, Palette.PAPER, Palette.INK, 10f, 2f)
            setLineSpacing(0f, 1.2f)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
    }

    /** A titled item: a bold name, its line, and optionally a button under it. */
    private fun item(title: String, line: String?, button: String? = null, filled: Boolean = false, top: Float = 18f, onClick: (() -> Unit)? = null): TextView? {
        val box = section(top)
        box.addView(Ui.text(this, title, 19f, 700).apply { maxLines = 2 })
        val tv = line?.let { Ui.text(this, it, 16f).apply { setLineSpacing(0f, 1.2f) } }
        tv?.let { box.addView(it, Ui.matchWrap().apply { topMargin = Ui.dp(this@MainActivity, 4f) }) }
        if (button != null && onClick != null) box.addView(Ui.button(this, button, filled, heightDp = Ui.TAP_DP, labelSp = 15f) { onClick() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpText(context, Ui.TAP_DP)).apply { topMargin = Ui.dp(context, 10f) }
        })
        return tv
    }

    /** A choice: the whole card is the tap target. */
    private fun card(title: String, line: String, onClick: () -> Unit) {
        val box = section(14f)
        box.addView(Ui.vertical(this).apply {
            setPadding(Ui.dp(context, 16f), Ui.dp(context, 14f), Ui.dp(context, 16f), Ui.dp(context, 14f))
            background = Ui.rounded(context, Palette.PAPER, Palette.INK, 12f, 1.5f)
            minimumHeight = Ui.dp(context, Ui.TAP_DP)
            isClickable = true; isFocusable = true; contentDescription = title
            setOnClickListener { onClick() }
            addView(Ui.text(context, title, 19f, 700))
            addView(Ui.text(context, line, 16f).apply { setLineSpacing(0f, 1.2f) }, Ui.matchWrap().apply { topMargin = Ui.dp(context, 4f) })
        })
    }

    private fun launch(g: Group) {
        val i = when (g) {
            Group.MICROG -> Intent().setClassName(Catalog.GMS.id, "org.microg.gms.ui.SettingsActivity")
            else -> packageManager.getLaunchIntentForPackage(Catalog.of(g).first().id)
        } ?: return
        runCatching { startActivity(i) }
    }

    /** "microG, Aurora Store and F-Droid". */
    private fun names(gs: List<Group>): String = gs.map { it.title }.let { if (it.size < 2) it.joinToString() else it.dropLast(1).joinToString(", ") + " and " + it.last() }

    private fun openLabel(g: Group) = when (g) { Group.MICROG -> "Open microG settings"; Group.AURORA -> "Open Aurora Store"; Group.FDROID -> "Open F-Droid" }

    // ------------------------------------------------------------------ the pages

    private fun home(device: Map<String, com.bookedos.appsetup.core.OnDevice>, journal: com.bookedos.appsetup.core.Journal) {
        val states = Group.entries.associateWith { Status.of(it, device) }
        val any = states.values.any { it != GroupState.NONE }
        val run = journal.run
        if (run != null && Work.phase != Work.Phase.RUNNING && Work.phase != Work.Phase.CHECKING) {
            // a setup cut short (the app or the device restarted): finishing it is the one thing this page offers
            val groups = run.mapNotNull { Catalog.byId(it)?.group }.distinct()
            heading("Setup did not finish", listOf("${names(groups)}: Continue picks up where it stopped. What is already installed is kept."))
            error(Work.message.takeIf { Work.phase == Work.Phase.IDLE })
            actions.set(ActionRow.Action("Continue setup", filled = true) { Work.check(groups, thenRun = true); open(Page.PROGRESS) })
            return
        }
        if (!any) heading("Get apps on BookedOS", listOf("BookedOS has no app store built in. Choose what you want; each app comes straight from its publisher.", RISK))
        else heading(if (states.values.all { it == GroupState.READY }) "Everything is set up" else "Set up", emptyList())
        if (Work.phase == Work.Phase.REMOVING) error("Removing…")
        error(Work.message.takeIf { Work.phase == Work.Phase.IDLE })
        for (g in Group.entries) {
            val st = states.getValue(g)
            if (st == GroupState.NONE) continue
            val main = device[Catalog.of(g).first().id]
            when (st) {
                GroupState.READY -> item(g.title, "Installed, version ${main?.versionName}", openLabel(g)) { launch(g) }
                GroupState.PARTLY -> item(g.title, "Not complete. Install it again to finish.", "Install again") { start(listOf(g)) }
                GroupState.OTHER_KEY -> item(g.title, "A copy signed by someone else is installed. This page leaves it alone.")
                GroupState.NONE -> {}
            }
        }
        val choices = Choice.entries.filter { c -> c.groups.any { states.getValue(it) == GroupState.NONE } }
            .filter { c -> !(c == Choice.BOTH && choices1(states)) }
        if (choices.isNotEmpty() && any) section(22f).addView(Ui.text(this, "Add", 18f, 700).apply { isAccessibilityHeading = true })
        for (c in choices) card(c.title, c.line) { start(c.groups.filter { states.getValue(it) == GroupState.NONE }) }
        // updates for every group on the device with the publisher's key; Remove only for what this page introduced
        val present = Group.entries.filter { states.getValue(it) == GroupState.READY || states.getValue(it) == GroupState.PARTLY }
        val owned = present.any { journal.owns(it) }
        val list = listOfNotNull(
            ActionRow.Action("Check for updates") { Work.check(present, forUpdates = true); open(Page.CONFIRM) }.takeIf { present.isNotEmpty() },
            ActionRow.Action("Remove") { open(Page.REMOVE) }.takeIf { owned })
        actions.set(*list.toTypedArray())
    }

    /** "Both" is offered only while more than one group is missing; otherwise the single missing one is its own card. */
    private fun choices1(states: Map<Group, GroupState>) = states.count { it.value == GroupState.NONE } < 3

    private fun start(groups: List<Group>) { Work.check(groups); open(Page.CONFIRM) }

    private fun confirm() {
        when (Work.phase) {
            Work.Phase.CHECKING -> { heading("Checking the latest versions", listOf("Asking ${sources()} for what is current.")); actions.set(*skip()) }
            Work.Phase.FAILED -> {
                heading("Could not check", emptyList()); error(Work.message)
                actions.set(*skip(), ActionRow.Action("Try again", filled = true) { Work.check(Work.groups, Work.updates) })
            }
            else -> {
                val plan = Work.plan
                if (plan.isEmpty()) {
                    // only what the publishers list was checked: "no newer version", not a promise that nothing exists
                    if (Work.updates) heading("No newer versions", listOfNotNull("${sources()} list nothing newer than what is installed.",
                        Work.microgListDate.takeIf { it > 0 && Group.MICROG in Work.groups }?.let {
                            "microG's list is dated ${java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it))}."
                        }))
                    else heading("Already installed", emptyList())
                    actions.set(ActionRow.Action("Done", filled = true) { Work.reset(); open(Page.HOME) })
                    return
                }
                heading(if (Work.updates) "Updates available" else "These apps will be installed", emptyList())
                // one line per group: microG's three apps come and go together
                for ((g, rs) in plan.groupBy { it.pkg.group }) {
                    val size = Status.size(rs.sumOf { it.size })
                    val line = if (g == Group.MICROG)
                        listOf(if (rs.size > 1) "${rs.size} apps, version ${rs.first().versionName}" else "${rs[0].pkg.name} ${rs[0].versionName}", size, "from microG")
                    else listOf("Version ${rs[0].versionName}", size, "from F-Droid")
                    item(g.title, line.filter { it.isNotEmpty() }.joinToString(", "), top = 14f)
                }
                val notes = mutableListOf<String>()
                if (!Work.updates && plan.any { it.pkg.group == Group.MICROG })
                    notes += "microG connects only for what you turn on in it: sign-in, device registration, push messages. All start off."
                if (!Work.updates && plan.any { it.pkg.group == Group.AURORA })
                    notes += "Aurora Store's shared anonymous sign-in can be blocked at any time; your own account works too."
                if (!Work.updates && plan.any { it.pkg.group != Group.FDROID })
                    notes += "Banking apps and some streaming apps that check device integrity do not work on this device."
                notes += RISK
                if (notes.isNotEmpty()) section(20f).apply {
                    addView(Ui.hairline(context))
                    for (n in notes) addView(Ui.text(context, n, 15f).apply { setLineSpacing(0f, 1.2f) }, Ui.matchWrap().apply { topMargin = Ui.dp(context, 10f) })
                }
                actions.set(ActionRow.Action(if (Work.updates) "Install updates" else "Install", filled = true) { Work.run(); open(if (inSetup) Page.QUEUED else Page.PROGRESS) })
            }
        }
    }

    private fun sources(): String = listOfNotNull(
        "microG".takeIf { Group.MICROG in Work.groups },
        "F-Droid".takeIf { Work.groups.any { it != Group.MICROG } },
    ).joinToString(" and ")

    private fun progress() {
        val p = Work.phase
        heading(when (p) {
            Work.Phase.DONE -> "Installed"
            Work.Phase.FAILED -> "Setup stopped"
            Work.Phase.CHECKING, Work.Phase.READY -> "Getting ready"
            else -> "Installing"
        }, if (p == Work.Phase.RUNNING || p == Work.Phase.CHECKING) listOf(if (Work.shielded) "Keep Wi-Fi on. You can leave this page; setup carries on." else "Keep Wi-Fi on and keep this page open until setup finishes.") else emptyList())
        if (p == Work.Phase.FAILED) error(Work.message)
        for (r in Work.plan) item(r.pkg.name, Work.rows[r.pkg.id]?.let { Work.line(it) } ?: "Waiting", top = 14f)?.let { rowLines[r.pkg.id] = it }
        when (p) {
            Work.Phase.RUNNING -> actions.set(ActionRow.Action("Stop") { Work.stop() })
            Work.Phase.DONE -> actions.set(ActionRow.Action("Next", filled = true) { open(Page.FINISH) })
            Work.Phase.FAILED -> actions.set(ActionRow.Action("Try again", filled = true) { Work.check(Work.groups, Work.updates, thenRun = true) })
            else -> actions.set()
        }
    }

    private fun finishPage() {
        val groups = Work.groups.ifEmpty { Group.entries }
        heading("Finish setting up", listOf("Each app has a step of its own. Open each one below."))
        for (g in groups) item(g.title, when (g) {
            Group.MICROG -> "Open Self-Check and tap each line it marks (pass over Services Framework: Android 17 does not allow it, and apps no longer need it). Then turn on only what you want: sign-in, device registration, push messages."
            Group.AURORA -> "Choose how to sign in: anonymous (a shared account) or your own account. This page never signs in for you."
            Group.FDROID -> "It loads its list of apps the first time it opens."
        }, openLabel(g)) { launch(g) }
        actions.set(ActionRow.Action("Done", filled = true) { Work.reset(); open(Page.HOME) })
    }

    private fun removePage(journal: com.bookedos.appsetup.core.Journal, device: Map<String, com.bookedos.appsetup.core.OnDevice>) {
        val owned = Group.entries.filter { g -> Catalog.of(g).any { it.id in journal.owned && device.containsKey(it.id) } }
        heading("Remove apps", listOf(if (owned.isEmpty()) "Nothing this page installed is left." else "Only apps this page installed are listed."))
        if (Work.phase == Work.Phase.REMOVING) error("Removing…")
        for (g in owned) {
            val warn = when (g) {
                Group.MICROG -> "Apps that use it for sign-in, push messages or maps stop working. Its sign-ins and settings are erased."
                else -> "Apps you installed with it stay, but they no longer update."
            }
            if (removing == g) item("Remove ${g.title}?", warn, "Remove ${g.title}", filled = true) { removing = null; Work.remove(g) }
            else item(g.title, warn, "Remove") { removing = g; shape = null; render() }
        }
        actions.set(ActionRow.Action("Done") { open(Page.HOME) })
    }

    // ------------------------------------------------------------------ first-time setup (SetupStepActivity)

    /** Skip, offered on every setup page before Install. */
    private fun skip(): Array<ActionRow.Action> = if (inSetup) arrayOf(ActionRow.Action("Skip") { Work.reset(); open(Page.SKIPPED) }) else emptyArray()

    private fun setupHome(device: Map<String, com.bookedos.appsetup.core.OnDevice>) {
        val states = Group.entries.associateWith { Status.of(it, device) }
        val choices = Choice.entries.filter { c -> c.groups.any { states.getValue(it) == GroupState.NONE } }
            .filter { c -> !(c == Choice.BOTH && choices1(states)) }
        if (choices.isEmpty() || Work.journal().run != null) { done(); return }   // already there, or a setup of its own to finish later
        heading("Get apps on BookedOS", listOf("BookedOS has no app store built in. Choose what you want; each app comes straight from its publisher.", RISK))
        for (c in choices) card(c.title, c.line) { start(c.groups.filter { states.getValue(it) == GroupState.NONE }) }
        actions.set(*skip())
    }

    private fun skipped() {
        heading("Nothing installed", listOf("You can add them at any time:", "1. Open Settings.", "2. Tap Apps.", "3. Tap App stores & microG, then choose what you want."))
        actions.set(ActionRow.Action("Next", filled = true) { done() })
    }

    private fun queued() {
        heading("Installing in the background", listOf("Keep Wi-Fi on. The apps install while you finish setup.",
            "Then finish setting up each one: open Settings, tap Apps, then App stores & microG."))
        actions.set(ActionRow.Action("Next", filled = true) { done() })
    }
}
