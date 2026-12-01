// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.TextView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.bookedos.reader.data.Db
import com.bookedos.reader.data.Importer
import com.bookedos.reader.plugin.ReaderPlugin
import com.bookedos.reader.ui.BookShape
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.PanelClean
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import com.bookedos.reader.ui.InkScroll

/**
 * Libby: your library cards' catalogs, your loans and your holds, on a tab of the shelf (2026-09-23). Inspired
 * by libby-dashboard.koplugin, which shows loans and holds; none of its code is used, and searching and placing holds
 * are this plugin's own. What was learned from where: docs/provenance.md.
 */
object LibbyPlugin : ReaderPlugin {
    override val id = "libby"
    override val name = "Libby"

    /** The network. The tests put a fake here, so nothing in them reaches Libby. */
    @JvmStatic var http: (Context) -> Http = { UrlHttp(USER_AGENT) }
    const val USER_AGENT = "Mozilla/5.0 (Linux; Android) BookedReader/0.2"
    /** The Libby app or site, for everything this reader cannot open. */
    const val LIBBY_SHELF = "https://libbyapp.com/shelf/loans"

    /** The wall clock the plugin reads: the code's countdown and Libby's answers go by the same one. A fake in the tests. */
    @JvmStatic var now: () -> Long = System::currentTimeMillis

    fun api(ctx: Context) = LibbyApi(http(ctx), LibbyStore(ctx), now = { now() })

    /**
     * Adds a downloaded file to the library, as the Books tab's import does ([displayName], [source]). A fake in the
     * tests: the engine that opens the book to check it is native, and does not load off the device.
     */
    @JvmStatic var addBook: (Context, Db, File, String, String) -> Importer.Result =
        { ctx, db, f, displayName, source -> Importer(ctx, db).importFile(f, displayName, source) }

    /**
     * The last search's results, kept while the app runs: the tab is made afresh each time it is chosen, and going to
     * Books and back should neither lose them nor ask Libby again. Forgotten with the account ([LibbyStore.unlink]).
     */
    @Volatile var found: Found? = null
    /** Catalog records fetched for a loan's or a hold's details, per title id: each is asked for once. */
    val records: MutableMap<String, TitleInfo> = java.util.concurrent.ConcurrentHashMap()
    /**
     * Loans Libby would not renew because others were waiting for them ([refusal]: the card, the title and the loan's
     * end, so a later loan of the same title, or one at another library, is not taken for it), to when it said so. For
     * [REFUSAL_MS] after that their details offer a hold instead of Renew; then Renew comes back, as the line may have
     * cleared. Forgotten with the account.
     */
    val renewRefused: MutableMap<String, Long> = java.util.concurrent.ConcurrentHashMap()
    /** How long a refused renewal hides Renew: a few hours, not the whole run (the Boox keeps the app alive for days). */
    const val REFUSAL_MS = 6 * 3_600_000L
    /** [renewRefused]'s key for [l]: its card, its title and its end. */
    fun refusal(l: Loan) = "${l.cardId}/${l.info.id}/${l.expires}"
    /** Libby turned down renewing this very loan in the last [REFUSAL_MS]. */
    fun renewWasRefused(l: Loan, now: Long = now()): Boolean = renewRefused[refusal(l)]?.let { now - it < REFUSAL_MS } == true
    /** [l]'s renewal turned down [now]; refusals older than [REFUSAL_MS] are dropped on the way. */
    fun refuseRenewal(l: Loan, now: Long = now()) { renewRefused.values.removeAll { now - it >= REFUSAL_MS }; renewRefused[refusal(l)] = now }
    /** Each library's subjects, by its key, asked once a run (a large answer) when Subjects is first tapped. */
    val subjects: MutableMap<String, List<Subject>> = java.util.concurrent.ConcurrentHashMap()
    /** How long a shelf or a page of results shows before the tab asks again by itself. */
    const val STALE_MS = 5 * 60_000L

    /**
     * Forget what was fetched for the account: its search results, the records looked up for it, its refused renewals,
     * its libraries' subjects and the covers kept decoded.
     */
    fun forget() { found = null; records.clear(); renewRefused.clear(); subjects.clear(); Covers.forget() }

    override fun isEnabled(ctx: Context) = LibbyStore(ctx).enabled
    override fun setEnabled(ctx: Context, on: Boolean) { LibbyStore(ctx).enabled = on }

    override fun settings(a: Activity, body: LinearLayout, rebuild: () -> Unit) {
        val s = LibbyStore(a)
        body.addView(Design.switchRow(a, "Show Libby on the shelf", s.enabled, true) { s.enabled = !s.enabled; rebuild() })
        body.addView(Design.rowRule(a))
        // also on Add books, under Libby (2026-09-24: "have option to auto refresh on opening")
        body.addView(Design.switchRow(a, REFRESH_LABEL, s.refreshOnOpen, s.enabled, if (s.enabled) REFRESH_HINT else "Needs Show Libby on the shelf") { s.refreshOnOpen = !s.refreshOnOpen; rebuild() })
        body.addView(Design.rowRule(a))
        val cards = s.shelf().cards
        // the libraries, and the two ways to add them, each a row of its own (2026-09-24: "I also don't see the
        // option for library search to add a card, move from other device and such in the tab or the app settings")
        body.addView(Design.choiceRow(a, "Your libraries", "", when {
            !s.linked -> "None yet"
            s.expired -> "Sign in again"
            // linked, the shelf not come yet (the sync after an import failed): not "Add a library" (review 2, S5)
            s.shelfAt == 0L -> "Not fetched yet"
            else -> LibbyText.librariesLine(cards, s.refused.count { id -> cards.any { it.id == id } })
        }, false) { a.startActivity(Intent(a, LibbyAccountActivity::class.java)) })
        body.addView(Design.rowRule(a))
        body.addView(Design.choiceRow(a, "Find your library", FIND_HINT, "", false) { a.startActivity(Intent(a, LibbySignInActivity::class.java)) })
        body.addView(Design.rowRule(a))
        body.addView(Design.choiceRow(a, "Import from another device", IMPORT_HINT, "", false) {
            a.startActivity(Intent(a, LibbyAccountActivity::class.java).putExtra(LibbyAccountActivity.EXTRA_CODE, true))
        })
    }

    override fun tab(host: ReaderPlugin.Host): ReaderPlugin.Tab = LibbyTab(host)

    /** The switch for [LibbyStore.refreshOnOpen], in Settings and on Add books, and the line under it. */
    const val REFRESH_LABEL = "Refresh when the app opens"
    const val REFRESH_HINT = "Your loans and holds, brought up to date quietly"

    /** Under "Find your library", wherever it is offered: what it does, in a line. */
    const val FIND_HINT = "Search by name, city or ZIP code, then sign in with the card"
    /** Under "Import from another device": the same. */
    const val IMPORT_HINT = "Use the cards from Libby on a phone or tablet, with a setup code"

    /** Open Libby for a loan this reader cannot: the Libby app when it is installed (it takes libbyapp.com links), else the site. */
    fun openLibby(a: Activity) = view(a, LIBBY_SHELF)

    /**
     * A library's own page in Libby, libbyapp.com/library/{key} (the key a card searches by): for a title to see there,
     * a result or a hold. The address carries the library's key and nothing of the account.
     */
    fun openLibrary(a: Activity, libraryKey: String) = view(a, libraryUrl(libraryKey))

    fun libraryUrl(libraryKey: String): String = "https://libbyapp.com/library/" + Uri.encode(libraryKey)

    private fun view(a: Activity, url: String) {
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) { PanelClean.toast(a, "No browser or Libby app to open it in") }
    }
}

/**
 * Libby's page, on its own screen ([LibbyActivity]; it was a tab of the shelf until 2026-09-24). Draws the shelf Libby
 * last sent at once (and offline), then asks for a fresh one once it is five minutes old; searches every card's library
 * (or the one chosen) from the screen's search field, narrowed by the filter button's panel beside Refresh, and with the
 * field empty offers lists to browse. On the shelf itself ([onShelf]) it is not drawn: the shelf shows its loans and holds
 * among the other books and asks it what they do (see "on the shelf"), and it asks Libby by itself only while "Refresh
 * when the app opens" is on ([autoRefresh]). Everything that goes to Libby runs on a worker
 * thread, one at a time (several libraries are asked in turn), and draws once when it is back, covers included, so the
 * panel repaints once per answer. A dialog opens only once what it says has come: none fills in later.
 */
class LibbyTab(private val host: ReaderPlugin.Host, private val onShelf: Boolean = false) : ReaderPlugin.Tab {

    private val a = host.activity
    private val store = LibbyStore(a)
    private val api = LibbyPlugin.api(a)
    private val db = Db.of(a)
    private val covers = Covers(a)
    private var shelf = store.shelf()
    /** When the shelf shown was fetched: another screen (linking, the account's Refresh) may have fetched a newer one. */
    private var seenAt = store.shelfAt
    /**
     * The results showing, kept by the plugin so they outlive this tab ([LibbyPlugin.found]). Their Borrow and Hold go to
     * their own libraries' cards, whatever is chosen since.
     */
    private var found: Found?
        get() = LibbyPlugin.found
        set(v) { LibbyPlugin.found = v }
    private var message: String? = null
    /** The heading row (the message, the filter button, Refresh), under which the filter panel opens. */
    private var headRow: View? = null
    /** The filter panel while it is open. */
    private var filterPop: android.widget.PopupWindow? = null
    @Volatile private var busy = false
    /** The job running is a quiet refresh, which a tapped action waits behind rather than being turned away. */
    private var quietJob = false
    private var queued: Job? = null
    /** A tapped job waiting behind a quiet refresh: its words, whether it asks for the results ([Job.results]), its work. */
    private class Job(val doing: String?, val results: Boolean, val work: () -> (() -> Unit))
    /** The job running asks for what the results show (a search, a list, More, a title's live numbers): Back lets it go. */
    private var asking = false
    /**
     * The job running was let go ([toBrowse]): its answer is not shown, and it stops before its next library. It runs on
     * as a quiet one meanwhile, so a tap waits behind it rather than being turned away.
     */
    @Volatile private var letGo = false
    private var gen = 0
    private val worker = Executors.newSingleThreadExecutor()
    /**
     * The tab has gone ([close]): a job still on the worker asks nothing more. The interrupt alone does not stop it: on
     * Android it reaches a request under way as an InterruptedIOException, which reads as that one library failing, and
     * the connection clears it, so the next library would still be asked.
     */
    @Volatile private var closed = false

    override val searchHint: String get() = "Search " + if (allLibraries()) "all libraries" else scope().firstOrNull()?.name ?: "your library"

    // as it is made and each time its screen is in front again, once five minutes old; on the shelf, only with "Refresh
    // when the app opens" on (autoRefresh)
    init { if (autoRefresh()) catchUp() }

    override fun resumed() { if (autoRefresh() && !busy) catchUp() }

    /**
     * Whether Libby is asked by itself. The Libby screen always asks (it is opened to see Libby). The shelf asks as the app
     * opens and each time it is in front again, as it always did, unless "Refresh when the app opens" is off (the owner,
     * 2026-09-24: "Same with Libby, have option to auto refresh on opening"); off, the shelf keeps what Libby last sent
     * until Libby is asked from its screen, or from the shelf's line when it offers it. Asking only as the app opened did
     * less than before with the switch on (review, F2).
     */
    private fun autoRefresh() = usable() && (!onShelf || store.refreshOnOpen)
    /**
     * The screen has gone: nothing more is drawn or asked. A download under way is let finish, not interrupted: Libby has
     * already taken the loan in that format, and Back on the Libby screen used to drop the file without a word (review,
     * S2). Its book lands on the shelf, which says so ([ShelfImports.landed]).
     */
    override fun close() {
        closed = true; gen++; queued = null; filterPop?.let { filterPop = null; it.setOnDismissListener(null); it.dismiss() }
        if (downloading) worker.shutdown() else worker.shutdownNow()
    }
    /** A download is under way ([download]). */
    @Volatile private var downloading = false

    /**
     * A tapped job is running, or waiting behind a quiet refresh ([queued]): a Browse button then does nothing, and the
     * heading says what is awaited. A quiet refresh alone does not count, nor a search let go ([letGo]): a tap during it
     * goes on to [run], which holds it until that job is back (nothing on screen shows it).
     */
    private fun answerAwaited() = busy && (!quietJob || queued != null)

    /** Linked, and the link has not run out. */
    private fun usable() = store.linked && !store.expired
    /** Not inside the wait Libby asked for after a "whoa". */
    private fun calm() = LibbyPlugin.now() >= store.slowUntil
    private fun pauseText() = "Libby asked for a pause. Try after " + android.text.format.DateFormat.getTimeFormat(a).format(java.util.Date(store.slowUntil))
    /** Inside that wait: says until when, and the tap goes no further (not even to its question). */
    private fun paused(): Boolean { if (calm()) return false; PanelClean.toast(a, pauseText()); return true }

    /**
     * [s] shown, a shelf fetched by a job ([fresh]), unless another was stored after it (an import meanwhile, on the
     * account screen): that one then. Stamped with when the stored one was, so the tab knows when it is behind again; a
     * stamp taken as the job lands kept the old account's shelf showing under the new link (review 2, S11).
     */
    private fun setShelf(s: Shelf) {
        shelf = if (store.shelfAt == fetchedAt) s else store.shelf(); seenAt = store.shelfAt
        // a loan returned or run out takes its copy for offline reading with it, as in Libby (the record here; the
        // reader's own storage for that loan is the web engine's, on its own host, and goes unused). A partial sync
        // leaves loans out that are still there: their records stay (endsFrom keeps their due dates for the same reason)
        if (shelf.cards.isNotEmpty()) store.dropOfflineExcept(shelf.loans.mapTo(HashSet()) { it.info.id }) { card -> shelf.card(card) == null || shelf.loansComplete(card) }
    }
    /** When the shelf [fresh] fetched last was stored. On the worker; read by [setShelf] once that job has landed. */
    @Volatile private var fetchedAt = 0L

    /** The one card chosen to search with, or null for all of them (the default, and when the chosen card has gone). */
    private fun chosenCard(): Card? = shelf.cards.firstOrNull { it.id == store.searchIn }
    /** A search looks in every card's library: nothing else is chosen, and there is more than one card. */
    private fun allLibraries() = chosenCard() == null && shelf.cards.size > 1
    /**
     * The cards a search asks with, where [id] is chosen ([LibbyStore.searchIn]): that card, else, with more than one,
     * one card per library (two cards at the same library ask it once, with the first), in the shelf's order.
     */
    private fun scope(id: String = store.searchIn): List<Card> {
        val chosen = shelf.cards.firstOrNull { it.id == id }
        return if (chosen == null && shelf.cards.size > 1) shelf.cards.distinctBy { it.libraryKey.ifBlank { it.id } }
            else listOfNotNull(chosen ?: shelf.cards.firstOrNull())
    }
    /** The results' own libraries' cards, those still on the shelf, in the results' order. */
    private fun cardsOf(f: Found): List<Card> = f.cardIds.mapNotNull { shelf.card(it) }
    /** Where a title in the results is had soonest, among the results' own libraries. */
    private fun pick(e: Entry, f: Found): Pick? = Soonest.pick(e, cardsOf(f)) { c, loans -> fullText(c, loans) == null }

    // ------------------------------------------------------------------ on the shelf

    /*
     * The shelf shows Libby's loans and holds among the other books (2026-09-24: no more tabs), and asks this for
     * what they do; it never draws this ([render] is the Libby screen's). The jobs these start redraw the shelf, and [line]
     * is what this screen's heading would say.
     */

    /** Libby's shelf as it is now, a newer one stored by another screen (the Libby screen, the account's Refresh) included. */
    fun current(): Shelf { if (store.shelfAt != seenAt) setShelf(store.shelf()); fillCovers(); return shelf }

    /**
     * Covers for a shelf that came another way than [fresh] (linking an account syncs on the sign-in screen, which fetches
     * none: the books showed without their covers until a later refresh, 2026-11-16). Once per stored shelf, the
     * missing ones are fetched in the background, then the screen is drawn again with them.
     */
    private var coversFor = -1L
    private fun fillCovers() {
        if (seenAt == coversFor) return
        coversFor = seenAt
        val titles = shelf.loans.map { it.info } + shelf.holds.map { it.info }
        if (titles.none { it.coverUrl.startsWith("https://") && !covers.file(it.id).exists() }) return
        Thread({
            try { covers.fetch(titles) } catch (_: Exception) {}
            a.runOnUiThread { if (!a.isDestroyed) host.redraw() }
        }, "libby-covers").apply { isDaemon = true }.start()
    }

    /**
     * What a job under way says ("Returning..."), or the last one's failure; null when there is nothing to say. On the
     * shelf, not what a quiet refresh met (offline, it said "No connection to Libby" at the foot of the shelf on every
     * return; review, S4), and in the shelf's own words ([shelfWords]).
     */
    val line: String? get() = if (onShelf && messageQuiet) null else message?.let { if (onShelf) shelfWords(it) else it }

    /** The words on [line] came from a quiet job, the refresh nobody asked for. */
    private var messageQuiet = false

    /**
     * Libby's sentences as the shelf can take them: it has no Refresh (its line, tapped, asks Libby again: [refreshNow]),
     * no rows "below", and a loan's tap there reads it (its details come on a long press).
     */
    private fun shelfWords(s: String) = s
        .replace("Tap Refresh", "Tap this line").replace("tap Refresh", "tap this line").replace("Try Refresh.", "Tap this line to try again.")
        .replace("Refresh to see your shelf", "Tap this line to see your shelf").replace("Refresh, then", "Tap this line, then")
        .replace("The shelf below is as Libby has it now.", "Your books are as Libby has them now.")
        .replace("Tap its title below to place a hold", "Press and hold its title to place a hold")

    /** The shelf's line tapped while it shows Libby's words: Libby asked again, as the Libby screen's Refresh does. */
    fun refreshNow() { refresh(quiet = false) }

    /** A loan's one button: its words ("Read", "Listen in Libby"), null when it has none. */
    fun readLabel(l: Loan): String? = loanAction(l)?.first
    /** A loan's Read. */
    fun read(l: Loan) { loanAction(l)?.second?.invoke() }
    /** A loan's details, with Renew in its window, and Return. */
    fun loanDetails(l: Loan) = loanDialog(l)
    /** A hold's details, with Borrow once it has come, and Cancel hold. */
    fun holdDetails(h: Hold) = holdDialog(h)

    // ------------------------------------------------------------------ drawing

    override fun render(body: LinearLayout) {
        if (!usable()) { notLinked(body); return }
        // a shelf fetched elsewhere, or by a job not yet drawn: shown, and the results stay, less a library whose card has gone
        if (store.shelfAt != seenAt) { setShelf(store.shelf()); found = found?.keeping(shelf.cards.mapTo(HashSet()) { it.id }) }
        fillCovers()
        // the heading: when the shelf was last fetched, and Refresh
        body.addView(LinearLayout(a).apply {
            headRow = this
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(Design.dp(a, 20f), Design.dp(a, 12f), Design.dp(a, 20f), 0)
            addView(Design.text(a, message ?: updated(), 13f, 400, Design.INK).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); setLineSpacing(0f, 1.3f)
            })
            addView(filterIcon())
            addView(smallPill("Refresh", !busy) { refresh(quiet = false) })
        })
        // "Show Libby on the shelf" off (it is, until switched on): what is borrowed here would not show on the shelf, and
        // nothing said why (review, S5). Said, with the switch at hand; the setting stays the reader's to choose.
        if (!store.enabled) body.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(Design.dp(a, 20f), Design.dp(a, 12f), Design.dp(a, 20f), 0)
            addView(Design.text(a, "Your Libby loans and holds are not on your shelf.", 13.5f, 400, Design.INK).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); setLineSpacing(0f, 1.3f)
            })
            addView(smallPill("Show them", true) { store.enabled = true; host.redraw() })
        })
        val f = found
        if (f != null) results(body, f) else if (shelf.cards.isNotEmpty()) browse(body)
        body.addView(Design.sectionLabel(a, "Loans  ·  ${shelf.loans.size}"))
        if (shelf.loans.isEmpty()) body.addView(note("No loans. Search above to borrow a book."))
        for (l in shelf.loans) body.addView(row(l.info, loanStatus(l), loanAction(l)) { loanDialog(l) })
        body.addView(Design.sectionLabel(a, "Holds  ·  ${shelf.holds.size}"))
        if (shelf.holds.isEmpty()) body.addView(note("No holds."))
        for (h in shelf.holds) body.addView(row(h.info, holdStatus(h), holdAction(h)) { holdDialog(h) })
        libraries(body)
        body.addView(View(a).apply { layoutParams = LinearLayout.LayoutParams(1, Design.dp(a, 24f)) })
    }

    /**
     * Not linked (or the link has run out): Import from another device (a setup code from Libby on a phone, every card at
     * once) or Find your library (here, with its card number and PIN), in the order the owner gave them.
     */
    private fun notLinked(body: LinearLayout) {
        body.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Design.dp(a, 32f), Design.dp(a, 56f), Design.dp(a, 32f), 0)
            val ranOut = store.expired
            addView(ImageView(a).apply {
                setImageDrawable(Design.IconDrawable(Design.Icon.CARD, Design.dp(a, 44f), Design.INK, 0.6f))
                layoutParams = LinearLayout.LayoutParams(Design.dp(a, 44f), Design.dp(a, 44f)).apply { bottomMargin = Design.dp(a, 14f) }
            })
            addView(Design.text(a, if (ranOut) "The link to Libby has run out" else "Add your libraries", 17f, 500).apply { gravity = Gravity.CENTER })
            addView(Design.text(a, (if (ranOut) "A link lasts about a week while the reader is used. " else "") +
                "Import them from Libby on your phone or tablet with a setup code, or find your library here and sign in with its card number and PIN.",
                13.5f, 400, Design.INK).apply {
                gravity = Gravity.CENTER; setLineSpacing(0f, 1.35f); setPadding(0, Design.dp(a, 10f), 0, Design.dp(a, 20f))
            })
            addView(Design.pillButton(a, "Import from another device", null, true) { a.startActivity(Intent(a, LibbyAccountActivity::class.java).putExtra(LibbyAccountActivity.EXTRA_CODE, true)) }.apply {
                layoutParams = LinearLayout.LayoutParams(Design.dp(a, 280f), Design.dp(a, 50f))
            })
            addView(Design.pillButton(a, "Find your library", null, false) { a.startActivity(Intent(a, LibbySignInActivity::class.java)) }.apply {
                layoutParams = LinearLayout.LayoutParams(Design.dp(a, 280f), Design.dp(a, 50f)).apply { topMargin = Design.dp(a, 12f) }
            })
        })
    }

    /**
     * The libraries, at the foot of the tab, under the loans and holds (2026-09-24: the way to add one belongs on
     * the tab itself, not only behind the filter): each card on a line of its own (a tap opens Libraries, where it can be
     * signed in again, renamed or removed), then the two ways to add libraries, named as on the linking screen.
     */
    private fun libraries(body: LinearLayout) {
        // a row a card; two cards at one library are named as cards, so the count agrees with Settings' "1 library, 2 cards"
        val libraries = shelf.cards.distinctBy { it.libraryKey.ifBlank { it.id } }.size
        body.addView(Design.sectionLabel(a, if (libraries < shelf.cards.size) "Library cards  ·  ${shelf.cards.size}" else "Libraries  ·  $libraries"))
        val refused = store.refused
        for (c in shelf.cards) body.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(Design.dp(a, 20f), Design.dp(a, 10f), Design.dp(a, 20f), Design.dp(a, 10f))
                minimumHeight = Design.dp(a, 56f)
                isClickable = true
                contentDescription = listOfNotNull(c.name, LibbyText.cardLine(c), if (c.id in refused) "needs signing in again" else null).joinToString(", ")
                setOnClickListener { a.startActivity(Intent(a, LibbyAccountActivity::class.java)) }
                addView(ImageView(a).apply {
                    setImageDrawable(Design.IconDrawable(Design.Icon.CARD, Design.dp(a, 24f), Design.INK, 0.8f))
                    layoutParams = LinearLayout.LayoutParams(Design.dp(a, 24f), Design.dp(a, 24f)).apply { rightMargin = Design.dp(a, 14f) }
                })
                addView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(Design.text(a, c.name, 15f, 500).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                    val line = listOfNotNull(LibbyText.cardLine(c), if (c.id in refused) "needs signing in again" else null).joinToString("  ·  ")
                    if (line.isNotEmpty()) addView(Design.text(a, line, 12.5f, if (c.id in refused) 600 else 400, if (c.id in refused) Design.INK else Design.SECONDARY).apply { setPadding(0, Design.dp(a, 3f), 0, 0) })
                })
                addView(ImageView(a).apply {
                    setImageDrawable(Design.IconDrawable(Design.Icon.CHEVRON_RIGHT, Design.dp(a, 18f), Design.INK))
                    layoutParams = LinearLayout.LayoutParams(Design.dp(a, 18f), Design.dp(a, 18f)).apply { leftMargin = Design.dp(a, 8f) }
                })
            })
            addView(Design.rowRule(a))
        })
        for ((label, go) in listOf<Pair<String, () -> Unit>>(
            "Find your library" to { a.startActivity(Intent(a, LibbySignInActivity::class.java)) },
            "Import from another device" to { a.startActivity(Intent(a, LibbyAccountActivity::class.java).putExtra(LibbyAccountActivity.EXTRA_CODE, true)) },
        )) body.addView(LinearLayout(a).apply {
            setPadding(Design.dp(a, 20f), Design.dp(a, 10f), Design.dp(a, 20f), 0)
            addView(Design.pillButton(a, label, if (label.startsWith("Find")) Design.Icon.ADD else null, false) { go() }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(a, 46f))
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Design.dpf(a, Design.BOX_RADIUS_DP); setColor(Design.PAPER); setStroke(Design.dp(a, 1.5f), Design.INK) }
            })
        })
    }

    /**
     * The results: their heading (what was asked, how many, the filters and where: the filter panel that sets them is
     * closed) after the arrow back to Browse, a line on a library that could not be searched, each title once, and More.
     */
    private fun results(body: LinearLayout, f: Found) {
        body.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(Design.dp(a, 8f), Design.dp(a, 10f), Design.dp(a, 20f), Design.dp(a, 4f))
            // back to Browse, asking nothing (2026-09-24: "There's no back button when you click any of those 4
            // options"): an arrow at the start of the heading, as every other screen's; Back and the search key on an
            // empty field do the same
            addView(Design.IconButton(a, Design.Icon.BACK, 22f, Design.TAP_DP, Design.TAP_DP).apply {
                contentDescription = "Back to Browse"
                setOnClickListener { toBrowse() }
            })
            addView(Design.sectionLabel(a, heading(f)).apply {
                setPadding(Design.dp(a, 4f), 0, 0, 0); setLineSpacing(0f, 1.25f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        })
        failedNote(f)?.let { body.addView(note(it)) }
        if (f.entries.isEmpty()) body.addView(note(nothing(f)))
        for (e in f.entries) {
            val p = pick(e, f) ?: continue
            if (f.several) body.addView(row(p.hit.info, entryStatus(e, p), entryAction(e, p, f)) { entryDialog(e, f) })
            else body.addView(row(p.hit.info, hitStatus(p.hit, p.card), hitAction(p.hit, p.card)) { hitDialog(p.hit, p.card) })
        }
        if (f.hasMore) body.addView(LinearLayout(a).apply {
            setPadding(Design.dp(a, 20f), Design.dp(a, 12f), Design.dp(a, 20f), Design.dp(a, 12f))
            addView(Design.pillButton(a, "More results", null, false) { more() }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(a, 48f)) })
        })
    }

    /**
     * Ways in without a search word, while no results show: three lists and the subjects, two by two. Nothing is asked
     * until one is tapped; each then asks the libraries a search would, one request each, and shows as a search does.
     * One tapped during the quiet refresh waits for it ([answerAwaited]).
     */
    private fun browse(body: LinearLayout) {
        body.addView(Design.sectionLabel(a, "Browse"))
        val f = store.filters
        val ways = listOf<Pair<String, () -> Unit>>(
            LibbyText.AVAILABLE_NOW to { list(f.copy(availableOnly = true), null, Found.BY_AVAILABLE) },
            "Newly added" to { list(f.copy(sort = "newlyadded"), null, Found.BY_SORT) },
            "Most popular" to { list(f.copy(sort = "mostpopular"), null, Found.BY_SORT) },
            "Subjects" to { subjects() },
        )
        for (two in ways.chunked(2)) body.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(Design.dp(a, 20f), 0, Design.dp(a, 20f), Design.dp(a, 8f))
            two.forEachIndexed { i, (label, go) ->
                addView(Design.pillButton(a, label, null, false) { if (!answerAwaited()) go() }.apply {
                    contentDescription = "Browse: $label"
                    layoutParams = LinearLayout.LayoutParams(0, Design.dp(a, 44f), 1f).apply { if (i > 0) leftMargin = Design.dp(a, 8f) }
                })
            }
        })
    }

    /**
     * Where to search, what to show and the order, behind one button left of Refresh (2026-09-24: "I don't like
     * all of these buttons for Libby tab. Just add a filter icon for all of those items to the left of refresh and the
     * default is all items"). Outlined while everything is at its default (every library, nothing narrowed, the best
     * match first); filled, as a chosen tool is, while anything is not, so the button itself says results are narrowed.
     */
    private fun filterIcon(): View {
        val on = !atDefaults()
        return Design.IconButton(a, Design.Icon.FILTER, 20f, 46f, 38f).apply {
            setSelectedState(on)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Design.dpf(a, Design.SMALL_RADIUS_DP); setColor(if (on) Design.INK else Design.PAPER); setStroke(Design.dp(a, 1.5f), Design.INK)
            }
            contentDescription = if (on) "Filter, on" else "Filter"
            (layoutParams as LinearLayout.LayoutParams).rightMargin = Design.dp(a, 8f)
            setOnClickListener { filterMenu() }
        }
    }

    /** The card chosen to search with, as [LibbyStore.searchIn] would be set for it: its id, or [LibbyStore.ALL]. */
    private fun chosenId(): String = chosenCard()?.id ?: LibbyStore.ALL

    /** Every library (or the one card there is), nothing narrowed, the best match first. */
    private fun atDefaults(): Boolean = shownFilters() == SearchFilters() && (shelf.cards.size <= 1 || chosenCard() == null)

    /**
     * The filters of what the tab shows: the results' own while results show (a Browse list's order included), else the
     * ones kept for the next search. The filter button and its panel go by these, so they say what is on the page.
     */
    private fun shownFilters(): SearchFilters = found?.filters ?: store.filters

    /**
     * The filter panel, under the heading as the Books tab's sort menu is under its button: which library to search
     * (with more than one card), Available now and DRM-free, the order, then Libraries (add a library, sign a card in
     * again, rename or remove one), Reset and Done. Taps change the panel only; what it shows when it closes (Done, a tap
     * outside it, Back) is kept, and with results showing they are asked again with it, once, however much changed.
     */
    private fun filterMenu() {
        if (filterPop != null) return
        val anchor = headRow ?: return
        var pick = chosenId()
        var f = shownFilters()
        // the choices, which scroll when there are more libraries than the room under the heading takes; Reset and
        // Done under them, always in sight
        val panel = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val foot = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(Design.dp(a, 14f), Design.dp(a, 10f), Design.dp(a, 14f), Design.dp(a, 12f))
        }
        val scroll = InkScroll(a).apply { addView(panel); isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        val frame = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Design.dpf(a, 12f); setColor(Design.PAPER); setStroke(Design.dp(a, 2f), Design.INK)
            }
            // inside the outline: the rules between sections stop at it rather than cut through it
            Design.dp(a, 2f).let { setPadding(it, it, it, it) }
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(Design.rowRule(a))
            addView(foot)
        }
        val width = minOf(Design.dp(a, 340f), a.resources.displayMetrics.widthPixels - 2 * Design.dp(a, 20f))
        val pop = android.widget.PopupWindow(frame, width, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            animationStyle = 0; elevation = 0f
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        }
        var leaveFor: (() -> Unit)? = null
        fun paint(tapped: Boolean = true) {
            panel.removeAllViews()
            if (shelf.cards.size > 1) {
                panel.addView(menuLabel("Search in"))
                panel.addView(menuChoice("All libraries", pick == LibbyStore.ALL) { pick = LibbyStore.ALL; paint() })
                // two cards at one library would be two rows alike: each is told by its own line, as in Libraries, else
                // by its place among them
                val alike = shelf.cards.groupBy { it.name }
                for (c in shelf.cards) {
                    val same = alike.getValue(c.name)
                    val label = if (same.size < 2) c.name else c.name + "  ·  " + (LibbyText.cardLine(c) ?: "Card ${same.indexOf(c) + 1}")
                    panel.addView(menuChoice(label, pick == c.id) { pick = c.id; paint() })
                }
            }
            panel.addView(menuRow("Libraries", LibbyText.librariesLine(shelf.cards, store.refused.count { shelf.card(it) != null })) {
                leaveFor = { a.startActivity(Intent(a, LibbyAccountActivity::class.java)) }; pop.dismiss()
            })
            panel.addView(Design.rowRule(a))
            panel.addView(menuLabel("Show only"))
            panel.addView(menuSwitch(LibbyText.AVAILABLE_NOW, f.availableOnly) { f = f.copy(availableOnly = !f.availableOnly); paint() })

            panel.addView(Design.rowRule(a))
            panel.addView(menuLabel("Sort by"))
            val sorts = SearchFilters.SORTS
            val chosen = sorts.indexOf(f.sort).coerceAtLeast(0)
            panel.addView(Design.segmented(a, sorts.map { LibbyText.sortName(it) }, chosen) { i -> if (i != chosen) { f = f.copy(sort = sorts[i]); paint() } }.apply {
                (layoutParams as LinearLayout.LayoutParams).apply {
                    leftMargin = Design.dp(a, 16f); rightMargin = Design.dp(a, 14f); topMargin = Design.dp(a, 6f); bottomMargin = Design.dp(a, 14f)
                }
                for (i in 0 until childCount) getChildAt(i).apply { isSelected = i == chosen; contentDescription = LibbyText.sortName(sorts[i]) + if (i == chosen) ", chosen" else "" }
            })
            foot.removeAllViews()
            val plain = pick == LibbyStore.ALL && f == SearchFilters()
            foot.addView(Design.pillButton(a, "Reset", null, false) { if (!plain) { pick = LibbyStore.ALL; f = SearchFilters(); paint() } }.apply {
                alpha = if (plain) 0.45f else 1f; contentDescription = "Reset filters"
                layoutParams = LinearLayout.LayoutParams(0, Design.dp(a, 46f), 1f)
            })
            foot.addView(Design.pillButton(a, "Done", null, true) { pop.dismiss() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, Design.dp(a, 46f), 1f).apply { leftMargin = Design.dp(a, 10f) }
            })
            // a choice changed inside the open panel: the panel asks for its own box (review R16)
            if (tapped) PanelClean.popupChanged(a, pop)
        }
        paint(tapped = false)
        pop.setOnDismissListener {
            filterPop = null
            PanelClean.popupGone(a)
            choose(pick, f)
            leaveFor?.invoke()
        }
        // no taller than the screen shows under the heading (the gesture bar's strip left out): past that, the choices
        // scroll inside it and Reset and Done stay where they are
        val shown = android.graphics.Rect().also { a.window.decorView.getWindowVisibleDisplayFrame(it) }
        val at = IntArray(2).also { anchor.getLocationOnScreen(it) }
        val room = shown.bottom - at[1] - anchor.height - Design.dp(a, 14f)
        frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        if (room > 0 && frame.measuredHeight > room) {
            pop.height = room
            scroll.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        pop.showAsDropDown(anchor, -Design.dp(a, 20f), Design.dp(a, 2f), Gravity.END)
        filterPop = pop
        PanelClean.popupShown(pop)
    }

    /**
     * What the filter panel showed when it closed, kept: with no results showing, for the next search (nothing asked);
     * with results, they are asked again once with it, of the library chosen when that changed, else of the results'
     * own libraries, and it is kept only once that is back ([find]), as each pill's change was.
     */
    private fun choose(scopeId: String, next: SearchFilters) {
        val scopeChanged = scopeId != chosenId()
        val f = found
        // nothing to ask: the same place and the filters the page shows (the panel opened on them)
        if (!scopeChanged && next == shownFilters()) { host.redraw(); return }
        val cards = when { f == null -> emptyList(); scopeChanged -> scope(scopeId); else -> cardsOf(f) }
        if (f == null || cards.isEmpty()) { store.searchIn = scopeId; store.filters = next; host.redraw(); return }
        if (paused()) return
        // a search's filters are kept for the next one; a Browse list's are its own (see [list])
        find(cards, f.query, next, f.subject, f.lead, if (scopeChanged) scopeId else null, keep = f.query.isNotBlank())
    }

    private fun menuLabel(s: String) = Design.text(a, s.uppercase(), 11.5f, 500, Design.SECONDARY).apply {
        letterSpacing = 0.08f; setPadding(Design.dp(a, 16f), Design.dp(a, 12f), Design.dp(a, 16f), Design.dp(a, 2f))
    }

    /** One of several to choose from: bold with a check when chosen, as the sort menu's are. */
    private fun menuChoice(label: String, on: Boolean, onTap: () -> Unit): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(Design.dp(a, 16f), 0, Design.dp(a, 14f), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(a, 44f))
        isClickable = true; isSelected = on
        contentDescription = label + if (on) ", chosen" else ""
        setOnClickListener { if (!on) onTap() }
        addView(Design.text(a, label, 15f, if (on) 600 else 400).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(ImageView(a).apply {
            if (on) setImageDrawable(Design.IconDrawable(Design.Icon.CHECK, Design.dp(a, 19f), Design.INK))
            layoutParams = LinearLayout.LayoutParams(Design.dp(a, 19f), Design.dp(a, 19f)).apply { leftMargin = Design.dp(a, 8f) }
        })
    }

    /** A filter that is on or off: its name and a switch, the track filled while on. */
    private fun menuSwitch(label: String, on: Boolean, onTap: () -> Unit): View =
        Design.switchRow(a, label, on, true) { onTap() }.apply {
            setPadding(Design.dp(a, 16f), 0, Design.dp(a, 14f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(a, 46f))
            isSelected = on; contentDescription = label + if (on) ", on" else ", off"
        }

    /** A row that opens another screen: a library card, its name, a line under it, and a chevron. */
    private fun menuRow(label: String, line: String, onTap: () -> Unit): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(Design.dp(a, 16f), Design.dp(a, 8f), Design.dp(a, 14f), Design.dp(a, 8f))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Design.dp(a, 4f) }
        minimumHeight = Design.dp(a, 54f)
        isClickable = true; contentDescription = "$label, $line"          // the line too, for a screen reader (review R19)
        setOnClickListener { onTap() }
        addView(ImageView(a).apply {
            setImageDrawable(Design.IconDrawable(Design.Icon.CARD, Design.dp(a, 22f), Design.INK))
            layoutParams = LinearLayout.LayoutParams(Design.dp(a, 22f), Design.dp(a, 22f)).apply { rightMargin = Design.dp(a, 12f) }
        })
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Design.text(a, label, 15f, 500))
            addView(Design.text(a, line, 12.5f, 400, Design.SECONDARY).apply { setPadding(0, Design.dp(a, 3f), 0, 0) })
        })
        addView(ImageView(a).apply {
            setImageDrawable(Design.IconDrawable(Design.Icon.CHEVRON_RIGHT, Design.dp(a, 18f), Design.INK))
            layoutParams = LinearLayout.LayoutParams(Design.dp(a, 18f), Design.dp(a, 18f)).apply { leftMargin = Design.dp(a, 8f) }
        })
    }

    /** One title: its cover, title, author, series and year, what it is doing, and one button. Tapping the row opens its dialog. */
    private fun row(info: TitleInfo, status: String, action: Pair<String, () -> Unit>?, onTap: () -> Unit): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(Design.dp(a, 20f), Design.dp(a, 10f), Design.dp(a, 20f), Design.dp(a, 10f))
            isClickable = true; setOnClickListener { onTap() }
            addView(cover(info), LinearLayout.LayoutParams(Design.dp(a, 44f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = Design.dp(a, 14f) })
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(Design.text(a, info.title, 15.5f, 500).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                if (info.author.isNotBlank()) addView(Design.text(a, info.author, 13f, 400, Design.SECONDARY).apply { maxLines = 1; setPadding(0, Design.dp(a, 3f), 0, 0) })
                LibbyText.about(info)?.let { addView(Design.text(a, it, 13f, 400, Design.SECONDARY).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, Design.dp(a, 2f), 0, 0) }) }
                addView(Design.text(a, status, 12.5f, 400, Design.SECONDARY).apply { setPadding(0, Design.dp(a, 3f), 0, 0) })
            })
            if (action != null) addView(smallPill(action.first, !busy, action.second).apply { (layoutParams as LinearLayout.LayoutParams).leftMargin = Design.dp(a, 10f) })
        })
        addView(Design.rowRule(a))
    }

    /** A title's cover in its slot, decoded once at the slot's size and kept ([Covers.bitmap]), not on every redraw. */
    private fun cover(info: TitleInfo): View = BookShape(a).apply {
        background = android.graphics.drawable.GradientDrawable().apply { setColor(Design.CHROME); setStroke(Design.dp(a, 1f), Design.OUTLINE); cornerRadius = Design.dpf(a, 3f) }
        covers.bitmap(info.id)?.let { bmp ->
            addView(ImageView(a).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP; setPadding(1, 1, 1, 1) },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun smallPill(label: String, enabled: Boolean, onClick: () -> Unit): View = Design.text(a, label, 13.5f, 500, if (enabled) Design.INK else Design.SECONDARY).apply {
        gravity = Gravity.CENTER
        setPadding(Design.dp(a, 14f), 0, Design.dp(a, 14f), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Design.dp(a, 38f))
        minWidth = Design.dp(a, 76f)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Design.dpf(a, Design.SMALL_RADIUS_DP); setColor(Design.PAPER); setStroke(Design.dp(a, 1.5f), if (enabled) Design.INK else Design.OUTLINE) }
        isClickable = enabled
        if (enabled) setOnClickListener { onClick() }
    }

    private fun note(s: String) = Design.text(a, s, 13.5f, 400, Design.INK).apply { setPadding(Design.dp(a, 20f), Design.dp(a, 4f), Design.dp(a, 20f), Design.dp(a, 8f)); setLineSpacing(0f, 1.3f) }

    private fun updated(): String = if (store.shelfAt <= 0) "Not fetched yet" else "Updated " + android.text.format.DateFormat.getTimeFormat(a).format(java.util.Date(store.shelfAt))

    /**
     * The results' heading: what they are ("Results for "emma"", "Romance", "Newly added"), how many, the filters the
     * name has not said, and where, when there is a choice: "NEWLY ADDED  ·  UP TO 1,204  ·  DRM-FREE  ·  ALL LIBRARIES".
     */
    private fun heading(f: Found): String {
        val name = LibbyText.listName(f.query, f.subject?.name, f.lead, f.filters)
        return (listOf(name, count(f)) + inForce(f.filters, name) + listOfNotNull(where(f))).joinToString("  ·  ")
    }

    /** How many: the library's own count; from several, up to their sum, as a title two libraries have counts twice. */
    private fun count(f: Found): String {
        val totals = f.sources.mapNotNull { it.page?.total }.filter { it > 0 }
        return (if (totals.size > 1) "up to " else "") + LibbyText.number(totals.sum())
    }

    /** Where the results are from, when there is more than one card: "all libraries", or the one chosen. */
    private fun where(f: Found): String? = when {
        shelf.cards.size <= 1 -> null
        f.several -> "all libraries"
        else -> cardsOf(f).firstOrNull()?.name
    }

    /** The results empty: "Nothing found for "emma" among books available now.", "Nothing in Romance at ...". */
    private fun nothing(f: Found): String {
        val what = when {
            f.query.isNotBlank() -> "Nothing found for \"${f.query}\""
            f.subject != null -> "Nothing in ${f.subject.name}"
            else -> "Nothing in this list"
        }
        val at = when { shelf.cards.size <= 1 -> ""; f.several -> " at these libraries"; else -> cardsOf(f).firstOrNull()?.let { " at ${it.name}" }.orEmpty() }
        return what + at + among(f.filters) + "."
    }

    /** The libraries that could not be searched, and which the results are from then. */
    private fun failedNote(f: Found): String? {
        val failed = f.sources.mapNotNull { it.failed }
        if (failed.isEmpty()) return null
        val from = f.sources.filter { it.failed == null }.mapNotNull { shelf.card(it.cardId)?.name }
        return failed.joinToString(" ") + if (from.isNotEmpty() && f.entries.isNotEmpty()) " These are from ${LibbyText.and(from)}." else ""
    }

    /** What a search was narrowed to, less what [name] already says (a list called "Available now"). */
    private fun inForce(f: SearchFilters, name: String = ""): List<String> = listOfNotNull(
        if (f.availableOnly && name != LibbyText.AVAILABLE_NOW) "available now" else null,
        if (f.sort != SearchFilters.RELEVANCE && name != LibbyText.sortName(f.sort)) LibbyText.sortName(f.sort).lowercase() else null)

    private fun among(f: SearchFilters): String = if (f.availableOnly) " among books available now" else ""

    // ------------------------------------------------------------------ what each title says

    private fun loanStatus(l: Loan): String {
        val due = listOfNotNull(LibbyText.due(l.expires, LibbyPlugin.now()), if (renewOffered(l)) "can be renewed" else null).joinToString("  ·  ")
        // every book reads the same way, in the app, and it goes unsaid (2026-09-23, and 2026-09-24: "Treat them
        // all as the same as long as they can be borrowed or placed on hold"); only what is not a book is named
        return listOfNotNull(due, LibbyText.readsAs(l.info)).filter { it.isNotBlank() }.joinToString("  ·  ")
    }

    /**
     * A hold's line: a copy waiting to be borrowed, or delivery paused, says all there is; else what is known of the
     * wait (when a title not out yet comes, the place in line, Libby's estimate), "On hold" when nothing is. Then how
     * it reads, when not in the app. Only the line's first word takes a capital: on the shelf and in the hold's dialog
     * the line starts with the wait ("Next in line  ·  about 3 weeks"); a search result already on hold ([inResults])
     * starts with "On hold", once, and the wait follows in lowercase ("On hold  ·  next in line  ·  about 3 weeks").
     */
    private fun holdStatus(h: Hold, inResults: Boolean = false): String = LibbyText.holdLine(h, inResults)

    /**
     * A result's line: whether it can be had now, else how long the line is ("6 waiting on 2 copies", "+1 Lucky Day"),
     * when a title not out yet comes, and whether a hold can be placed at all; then how it reads, when not in the app. "Not owned" goes
     * by Libby's own word when it sends one: a title it owns may have no copies yet, and still takes holds.
     */
    private fun hitStatus(h: Hit, card: Card?): String {
        shelf.hold(h.info.id)?.takeIf { shelf.loan(h.info.id) == null }?.let { return holdStatus(it, inResults = true) }
        val onLoan = shelf.loan(h.info.id) != null
        val notOwned = h.notOwned
        val avail = when {
            onLoan -> "Borrowed"
            h.isAvailable -> "Available now"
            h.info.preRelease -> listOfNotNull(LibbyText.coming(h.info.releaseDate), LibbyText.waiting(h.holdsCount, h.ownedCopies), LibbyText.lucky(h.luckyDayCopies)).joinToString("  ·  ")
            notOwned -> "Not owned by this library"
            else -> listOfNotNull(LibbyText.waiting(h.holdsCount, h.ownedCopies), LibbyText.wait(h.waitDays), LibbyText.lucky(h.luckyDayCopies)).joinToString("  ·  ").ifBlank { "Wait list" }
        }
        val waits = !onLoan && !notOwned && !h.borrowable
        val noHolds = when {
            !waits -> null
            !h.isHoldable -> "cannot be placed on hold"
            card?.canPlaceHolds == false -> "this card cannot place holds"
            else -> null
        }
        return listOfNotNull(avail, noHolds, LibbyText.readsAs(h.info)).joinToString("  ·  ")
    }

    /**
     * A title's line in results from several libraries: where it is to be had soonest ([p]) and how ("Available now at
     * Lakeside Downloadable Library", "Available in about 3 weeks at ..."), the line there, and how it reads. On loan
     * or on hold already, as in a single library's results.
     */
    private fun entryStatus(e: Entry, p: Pick): String {
        shelf.hold(e.id)?.takeIf { shelf.loan(e.id) == null }?.let { return holdStatus(it, inResults = true) }
        val h = p.hit; val lib = p.card.name
        if (shelf.loan(e.id) != null) return listOfNotNull("Borrowed", LibbyText.readsAs(h.info)).joinToString("  ·  ")
        val noLine = !h.borrowable && !h.notOwned && (!h.isHoldable || !p.card.canPlaceHolds)
        val first = when {
            h.isAvailable -> "Available now at $lib"
            h.luckyDay -> "Lucky Day copy now at $lib"
            h.notOwned -> if (e.at.size > 1) "Not owned by these libraries" else "Not owned by $lib"
            h.info.preRelease -> LibbyText.coming(h.info.releaseDate) + " at $lib"
            noLine -> "No copy now at $lib"
            h.waitDays > 0 -> "Available in ${LibbyText.wait(h.waitDays)} at $lib"
            else -> "Wait list at $lib"
        }
        val waits = !h.borrowable && !h.notOwned
        val why = when {
            !noLine -> null
            !h.isHoldable -> "cannot be placed on hold there"
            else -> "your card there cannot place holds"
        }
        // where on a line of its own: with a long library name, a line of both broke in the middle of a clause; no second
        // line when there is nothing more to say (it was left empty once how a title reads went unsaid)
        val more = listOfNotNull(if (waits) LibbyText.waiting(h.holdsCount, h.ownedCopies) else null, why, LibbyText.readsAs(h.info))
            .joinToString("  ·  ").replaceFirstChar { it.uppercase() }
        return if (more.isEmpty()) first else first + "\n" + more
    }

    /** One library's part in a title's details: "Riverside Public Library District: 16 waiting on 9 copies, about 4 weeks". */
    private fun libraryLine(c: Card, h: Hit): String {
        if (h.notOwned) return "Not owned by ${c.name}"
        val copies = if (h.ownedCopies > 0) "${h.availableCopies} of ${h.ownedCopies} cop${if (h.ownedCopies == 1) "y" else "ies"} on the shelf" else null
        val what = when {
            h.isAvailable -> listOfNotNull("available now", copies)
            else -> listOfNotNull(
                if (h.luckyDay) "a Lucky Day copy now" else if (h.info.preRelease) LibbyText.coming(h.info.releaseDate).replaceFirstChar { it.lowercase() } else null,
                LibbyText.waiting(h.holdsCount, h.ownedCopies), if (h.luckyDay) null else LibbyText.wait(h.waitDays),
                if (h.luckyDay) null else if (!h.isHoldable) "no holds taken" else if (!c.canPlaceHolds) "this card cannot place holds" else null,
            ).ifEmpty { listOf("wait list") }
        }
        return "${c.name}: ${what.joinToString(", ")}"
    }

    /**
     * A loan's one button, Read, whatever the book (2026-09-24: treat them all the same): the copy on this reader
     * when it has one, else Libby's own reader in this app, else, when a file is the only way, the file (asked first, as
     * Libby then keeps the loan in that format). What is not an ebook opens in Libby.
     */
    private fun loanAction(l: Loan): Pair<String, () -> Unit>? = when {
        downloaded(l) != null -> "Read" to { host.openBook(downloaded(l)!!) }
        l.info.readable -> "Read" to { if (!paused()) LibbyReadActivity.open(a, l.cardId, l.info.id, l.info.kind, l.info.title) }      // it asks Libby to open the loan
        l.info.downloadFormat != null -> "Read" to { if (!paused()) confirmDownload(l) }
        else -> (if (l.info.kind == "audiobook") "Listen in Libby" else "Read in Libby") to { LibbyPlugin.openLibby(a) }
    }

    /** Renew is offered: Libby's window for it has opened, and Libby has not just turned this loan down because others wait. */
    private fun renewOffered(l: Loan) = l.renewable(LibbyPlugin.now()) && !LibbyPlugin.renewWasRefused(l)

    private fun holdAction(h: Hold): Pair<String, () -> Unit>? = if (h.isAvailable) "Borrow" to { confirmBorrow(h.info, h.cardId, false) } else null

    /**
     * Borrow while a copy (or a Lucky Day copy) is there; a hold only where Libby says the library takes one, whatever its
     * copies, and the card may place holds at all. A card at its limit says so on the tap, before anything is sent.
     */
    private fun hitAction(h: Hit, card: Card): Pair<String, () -> Unit>? {
        if (shelf.loan(h.info.id) != null || shelf.hold(h.info.id) != null) return null
        return when {
            h.borrowable -> "Borrow" to { if (!paused() && !full(card, loans = true)) borrowHit(h, card) }
            h.isHoldable && card.canPlaceHolds -> "Hold" to { if (!paused() && !full(card, loans = false)) confirmHold(h.info, card) }
            else -> null
        }
    }

    /**
     * Borrow or Hold on a title found in several libraries, at the library it is to be had soonest from ([p]). Either
     * asks every library first ([takeAnywhere]): the numbers of a search go stale, and the question names the library
     * it will use.
     */
    private fun entryAction(e: Entry, p: Pick, f: Found): Pair<String, () -> Unit>? {
        if (shelf.loan(e.id) != null || shelf.hold(e.id) != null) return null
        return when {
            p.hit.borrowable -> "Borrow" to { if (!paused() && !full(p.card, loans = true)) takeAnywhere(e, asked(f), borrow = true) }
            p.hit.isHoldable && p.card.canPlaceHolds -> "Hold" to { if (!paused() && !full(p.card, loans = false)) takeAnywhere(e, asked(f), borrow = false) }
            else -> null
        }
    }

    /** The results' libraries asked about a title of theirs: those still on the shelf, less one whose search failed. */
    private fun asked(f: Found): List<Card> = f.sources.filter { it.failed == null }.mapNotNull { shelf.card(it.cardId) }

    /** Room on each of [cards] for a loan and for a hold, read now for a job to use on the worker. */
    private fun rooms(cards: List<Card>): (Card, Boolean) -> Boolean {
        val loans = cards.filter { fullText(it, loans = true) == null }.map { it.id }.toSet()
        val holds = cards.filter { fullText(it, loans = false) == null }.map { it.id }.toSet()
        return { c, forLoan -> c.id in (if (forLoan) loans else holds) }
    }

    /**
     * [card] at its loan limit ([loans]) or its hold limit: says so ("10 of 10 loans on this card") and is true, and
     * nothing is sent. False when there is room or the limit is not known. Counted by the card's own count, which is
     * Libby's and comes in the same sync as the shelf, so the shelf is never the fresher; only a card that sends none
     * is counted from its titles on the shelf, leaving out the kinds Libby does not count toward the limit ([UNCOUNTED]).
     */
    private fun full(card: Card, loans: Boolean): Boolean {
        val said = fullText(card, loans) ?: return false
        PanelClean.toast(a, said, long = true)
        return true
    }

    private fun fullText(card: Card, loans: Boolean): String? = if (loans)
        LibbyText.full(card.loanCount ?: shelf.loans.count { it.cardId == card.id && it.info.kind !in UNCOUNTED }, card.loanLimit, "loans")?.let { "$it. Return one to borrow another." }
    else LibbyText.full(card.holdCount ?: shelf.holds.count { it.cardId == card.id }, card.holdLimit, "holds")?.let { "$it. Cancel one to place another." }

    private fun downloaded(l: Loan): Long? = db.pluginBook(LibbyPlugin.id, ref(l.cardId, l.info.id))
    private fun ref(cardId: String, titleId: String) = "$cardId/$titleId"

    // ------------------------------------------------------------------ dialogs

    /**
     * A title's details open whole, like every question here: what they need from Libby is fetched first, while the
     * heading says so, then the one dialog opens, whose buttons then need nothing more before their own question (two
     * dialogs one after the other cost the panel one clean; a fetch between them would cost two). Nothing is fetched
     * while Libby asked for a pause or another answer is awaited: the dialog then shows what there is.
     */
    private fun loanDialog(l: Loan) {
        val card = shelf.card(l.cardId)
        // in Libby's renewal window, the Renew question is made ready in the same job, so it opens straight from here
        val renew = card != null && renewOffered(l)
        if (card == null || (!needsRecord(l.info) && !renew) || !calm() || busy) { showLoan(l.copy(info = known(l.info)), card, null); return }
        run("Asking Libby about \"${l.info.title}\"") {
            val info = if (needsRecord(l.info)) record(card, l.info) else known(l.info)
            val ready = if (renew) readyOrNull(info, card, false) else null;
            { showLoan(l.copy(info = info), card, ready) }
        }
    }

    /**
     * A loan's details. In Libby's renewal window its first button is Renew (reading stays on the row's own button);
     * before it, the details say when the window opens. A renewal Libby turned down because others wait offers a hold
     * instead, where the card can place one.
     */
    private fun showLoan(l: Loan, card: Card?, ready: Ready?) {
        val now = LibbyPlugin.now()
        val refused = LibbyPlugin.renewWasRefused(l, now)
        val renewLine = when {
            refused -> "Others are waiting for it, so Libby will not renew it."
            l.renewableOn > now && l.expires > now -> LibbyText.renewFrom(l.renewableOn, now) { android.text.format.DateFormat.getTimeFormat(a).format(java.util.Date(it)) }
            else -> null
        }
        // laid out in parts (2026-10-16: "poorly laid out"): the cover with the title, who wrote it and where it is
        // from; the loan; the download; the catalog's facts small; the description under a rule. One scrolling content,
        // so the buttons keep their place (a view beside a message pushed them off under a long description, 2026-10-02)
        val d = Design.dialog(a)
        var dlg: android.app.Dialog? = null
        // a rail down its right margin says there is more and pages it as a book turns (2026-10-16)
        d.setView(com.bookedos.reader.ui.ScrollRail.around(a, loanView(l, card, renewLine) { dlg?.dismiss() }))
        when {
            card != null && refused && card.canPlaceHolds && shelf.hold(l.info.id) == null ->
                d.setPositiveButton("Place hold") { _, _ -> if (!paused() && !full(card, loans = false)) confirmHold(l.info, card) }
            card != null && renewOffered(l) ->
                d.setPositiveButton("Renew") { _, _ -> if (!paused()) { if (ready != null) askRenew(l, ready) else confirmRenew(l) } }
            else -> loanAction(l)?.let { (label, f) -> d.setPositiveButton(label) { _, _ -> f() } }
        }
        d.setNeutralButton("Return") { _, _ ->
            if (paused()) return@setNeutralButton
            Design.dialog(a).setTitle("Return early?").setMessage("\"${l.info.title}\" goes back to ${card?.name ?: "the library"} now.")
                .setPositiveButton("Return") { _, _ ->
                    act("Returning", "Returned", Effect(l.info.id, l.cardId, loans = true, adds = false)) { api.returnLoan(l.cardId, l.info.id) }
                }
                .setNegativeButton("Keep", null).show()
        }
        d.setNegativeButton("Close", null)
        dlg = d.show()
    }

    /** A loan's details as [showLoan] lays them out. */
    private fun loanView(l: Loan, card: Card?, renewLine: String?, close: () -> Unit): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        val side = Design.dp(a, 24f)
        setPadding(side, Design.dp(a, 22f), side, Design.dp(a, 20f))
        val info = l.info
        fun line(s: String, size: Float, weight: Int, color: Int, top: Float = 0f, max: Int = 0) = Design.text(a, s, size, weight, color).apply {
            setLineSpacing(0f, 1.15f); if (max > 0) { maxLines = max; ellipsize = android.text.TextUtils.TruncateAt.END }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Design.dp(a, top) }
        }
        val ink = Design.DIALOG_INK; val soft = DIALOG_SECONDARY
        // the cover and who and what
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(cover(info), LinearLayout.LayoutParams(Design.dp(a, 76f), Design.dp(a, 114f)).apply { rightMargin = Design.dp(a, 18f) })
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(line(info.title, 21f, 700, ink, max = 3))
                info.subtitle.ifBlank { null }?.let { addView(line(it, 14.5f, 400, soft, 2f, max = 2)) }
                info.author.ifBlank { null }?.let { addView(line(it, 16f, 500, ink, 8f)) }
                listOfNotNull(LibbyText.about(info), card?.name).joinToString("  ·  ").ifBlank { null }?.let { addView(line(it, 13.5f, 400, soft, 4f)) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        // the loan
        addView(line(loanStatus(l), 16f, 600, ink, 18f))
        renewLine?.let { addView(line(it, 14f, 400, soft, 2f)) }
        // the copy for reading offline
        if (info.readable && info.kind == "ebook") addView(offlineRow(l, close).apply { setPadding(0, Design.dp(a, 10f), 0, Design.dp(a, 2f)) })
        // what the catalog says, small
        val facts = listOfNotNull(
            LibbyText.stars(info), info.subjects.take(6).joinToString(", ").ifBlank { null },
            listOfNotNull(info.publisher.ifBlank { null }, info.languages.joinToString(", ").ifBlank { null }).joinToString("  ·  ").ifBlank { null },
            info.isbn.ifBlank { null }?.let { "ISBN $it" },
        )
        if (facts.isNotEmpty()) {
            addView(rule(14f))
            facts.forEachIndexed { i, f -> addView(line(f, 13.5f, 400, soft, if (i == 0) 0f else 3f)) }
        }
        // the description
        info.description.ifBlank { null }?.let { desc ->
            addView(rule(14f))
            addView(line(LibbyText.clip(desc, DESCRIPTION_MAX), 15.5f, 400, ink).apply { setLineSpacing(0f, 1.3f) })
        }
    }

    /** A hairline across the content with [gap] dp either side. */
    private fun rule(gap: Float): View = View(a).apply {
        setBackgroundColor(if (Design.dark) 0xFF3A3A3A.toInt() else 0xFFDDDBD6.toInt())
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(a, 1f)).apply { topMargin = Design.dp(a, gap); bottomMargin = Design.dp(a, gap) }
    }

    /** A dialog's words as [Design.dialog]'s own message shows them, for a dialog whose content is a view. */
    private fun dialogText(s: String): TextView = TextView(a).apply {
        text = s; setTextColor(Design.DIALOG_INK); setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f); setLineSpacing(0f, 1.15f)
    }

    /**
     * The switch on a loan: on, Libby's reader keeps its copy of the book on the device, downloaded by that reader run
     * unseen over the library (LibbyDownloadActivity, 2026-10-16: "don't have it auto open the book"); off, the copy goes the next time the book is opened, since only the
     * reader can let it go. The words say how far it is.
     */
    private fun offlineRow(l: Loan, close: () -> Unit): View {
        val kept = store.offline(l.info.id)
        val on = kept?.wanted == true
        val running = LibbyDownloadActivity.progress[l.info.id]
        // a button (2026-10-16: "make it a button to download"): Download, or once kept Remove the download; while
        // it runs it says how far and does nothing
        val label = when {
            on && kept?.stored == true -> "Remove download"
            on && running != null -> "Downloading" + (if (running > 0) " $running%" else "")
            on -> "Download for offline"   // asked before and never finished: asked again
            else -> "Download for offline"
        }
        // its own row, the dialog's width (pillButton is sized for a row of buttons: no width of its own)
        val box = android.widget.FrameLayout(a).apply { setPadding(0, Design.dp(a, 8f), 0, Design.dp(a, 8f)) }
        box.addView(pillButton(l, label, on, running, kept, close), android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(a, 52f)))
        return box
    }

    private fun pillButton(l: Loan, label: String, on: Boolean, running: Int?, kept: LibbyStore.Offline?, close: () -> Unit): View {
        return Design.pillButton(a, label, null, !on) {
            if (on && running != null && kept?.stored != true) return@pillButton
            close()
            if (on && kept?.stored == true) {
                store.setOffline(l.info.id, if (kept?.stored == true) kept.copy(wanted = false) else null)
                if (kept?.stored == true) PanelClean.toast(a, "The copy for offline reading goes the next time the book is opened")
            } else if (!LibbyReadActivity.online(a)) {
                // nothing started or recorded without a connection: the shelf stayed on "Downloading" (2026-10-31)
                PanelClean.toast(a, "Not connected to Wi-Fi. Connect, then download")
            } else if (!paused()) {
                store.setOffline(l.info.id, LibbyStore.Offline(l.cardId, wanted = true, stored = false, url = "", expires = 0L, at = LibbyPlugin.now()))
                LibbyDownloadActivity.start(a, l.cardId, l.info.id, l.info.kind, l.info.title); PanelClean.toast(a, "Downloading for offline reading")
            }
        }
    }

    /**
     * A hold's details; one that has come in also has its Borrow question made ready, in the same job, unless the card is
     * at its loan limit (its Borrow then says so). One still waiting can be seen in Libby instead.
     */
    private fun holdDialog(h: Hold) {
        val card = shelf.card(h.cardId)
        val prepare = h.isAvailable && card != null && fullText(card, loans = true) == null
        if (card == null || (!needsRecord(h.info) && !prepare) || !calm() || busy) { showHold(h.copy(info = known(h.info)), card, null); return }
        run("Asking Libby about \"${h.info.title}\"") {
            val info = if (needsRecord(h.info)) record(card, h.info) else known(h.info)
            val ready = if (prepare) readyOrNull(info, card, false) else null;
            { showHold(h.copy(info = info), card, ready) }
        }
    }

    private fun showHold(h: Hold, card: Card?, ready: Ready?) {
        val d = Design.dialog(a).setTitle(h.info.title).setMessage(details(h.info, card, holdStatus(h)))
        if (h.isAvailable) d.setPositiveButton("Borrow") { _, _ -> if (ready != null) askBorrow(ready) else confirmBorrow(h.info, h.cardId, false) }
        else if (card != null && card.libraryKey.isNotBlank()) d.setPositiveButton("See in Libby") { _, _ -> LibbyPlugin.openLibrary(a, card.libraryKey) }
        d.setNeutralButton("Cancel hold") { _, _ ->
            if (paused()) return@setNeutralButton
            Design.dialog(a).setTitle("Cancel this hold?").setMessage("You lose your place in line for \"${h.info.title}\".")
                .setPositiveButton("Cancel hold") { _, _ ->
                    act("Cancelling the hold", "Hold cancelled", Effect(h.info.id, h.cardId, loans = false, adds = false)) { api.cancelHold(h.cardId, h.info.id) }
                }
                .setNegativeButton("Keep it", null).show()
        }
        d.setNegativeButton("Close", null).show()
    }

    /**
     * A result's details, with the library's live numbers for it (a search is a snapshot) and, while it can be borrowed,
     * its Borrow question made ready. Nothing is asked for a result there is nothing to do with.
     */
    private fun hitDialog(h: Hit, card: Card) {
        if (hitAction(h, card) == null || !calm() || busy) { showHit(h, card, null); return }
        val room = fullText(card, loans = true) == null
        run("Asking Libby about \"${h.info.title}\"") {
            val now = live(h, card)
            val ready = if (now.borrowable && room) readyOrNull(now.info, card, !now.isAvailable) else null;
            { keep(card.id, now); showHit(now, card, ready) }
        }
    }

    private fun showHit(h: Hit, card: Card, ready: Ready?) {
        val copies = if (h.ownedCopies > 0) "${h.availableCopies} of ${h.ownedCopies} cop${if (h.ownedCopies == 1) "y" else "ies"} on the shelf" else null
        val d = Design.dialog(a).setTitle(h.info.title).setMessage(details(h.info, card, hitStatus(h, card), copies))
        hitAction(h, card)?.let { (label, f) ->
            if (label == "Borrow") d.setPositiveButton("Borrow") { _, _ -> if (ready != null) askBorrow(ready) else f() }
            else d.setPositiveButton("Place hold") { _, _ -> f() }
        }
        if (card.libraryKey.isNotBlank()) d.setNeutralButton("See in Libby") { _, _ -> LibbyPlugin.openLibrary(a, card.libraryKey) }
        d.setNegativeButton("Close", null).show()
    }

    /**
     * A title's details in results from several libraries: every library's live numbers first, one call each (nothing
     * is asked for a title there is nothing to do with), then one line per library, and Borrow or Place hold at the
     * library it is to be had soonest from, its question made ready in the same job.
     */
    private fun entryDialog(e: Entry, f: Found) {
        val p = pick(e, f)
        val cards = asked(f)
        if (p == null || entryAction(e, p, f) == null || cards.isEmpty() || !calm() || busy) { showEntry(e, f, p, null, null); return }
        val room = rooms(cards)
        run("Asking Libby about \"${e.info.title}\"", results = true) {
            val (now, silent) = liveEverywhere(e, cards)
            val at = Soonest.pick(now, cards, room)
            val ready = if (at != null && at.hit.borrowable && room(at.card, true)) readyOrNull(at.hit.info, at.card, !at.hit.isAvailable) else null;
            {
                found = found?.with(now)
                if (at == null) showEntry(e, f, p, null, null) else showEntry(now, f, at, silent, ready)
            }
        }
    }

    /**
     * The details of [e], had soonest at [p]. [silent]: the libraries that did not answer just now, null when none was
     * asked (the lines then name only the libraries the search found it at). A library that did not answer keeps its
     * search's numbers for where to borrow, but its line, and the hold question, do not pass them off as live ones.
     * [ready]: its Borrow question, made ready.
     */
    private fun showEntry(e: Entry, f: Found, p: Pick?, silent: Set<String>?, ready: Ready?) {
        val lines = cardsOf(f).mapNotNull { c ->
            val h = e.at[c.id]
            when {
                silent != null && c.id in silent -> if (h != null) libraryLine(c, h) + " (from the search; it did not answer just now)" else "${c.name} did not answer."
                h != null -> libraryLine(c, h)
                silent == null -> null
                f.sources.any { it.cardId == c.id && it.failed != null } -> null
                else -> "Not owned by ${c.name}"
            }
        }
        val info = p?.hit?.info ?: e.info
        val d = Design.dialog(a).setTitle(info.title).setMessage(details(info, null, p?.let { entryStatus(e, it) }, lines.joinToString("\n").ifBlank { null }))
        if (p != null) entryAction(e, p, f)?.let { (label, go) ->
            if (label == "Borrow") d.setPositiveButton("Borrow") { _, _ -> if (ready != null) askBorrow(ready) else go() }
            // the numbers were just read: the question opens straight away, with nothing asked between the two
            else d.setPositiveButton("Place hold") { _, _ ->
                if (silent == null) go() else if (!paused() && !full(p.card, loans = false)) confirmHold(p.hit.info, p.card, if (p.card.id in silent) null else lineOf(p.hit))
            }
        }
        p?.card?.takeIf { it.libraryKey.isNotBlank() }?.let { c -> d.setNeutralButton("See in Libby") { _, _ -> LibbyPlugin.openLibrary(a, c.libraryKey) } }
        d.setNegativeButton("Close", null).show()
    }

    /**
     * Borrow or Hold on a title found in several libraries: every library's live numbers first, one call each, in turn;
     * then where it is to be had soonest is worked out again from them, and one question opens, naming that library:
     * Borrow while a copy is there (its periods asked there only), else a hold at the shortest line. A copy that has
     * gone everywhere after a Borrow is said, and a hold offered, as in one library's results. Nothing is sent before Yes.
     */
    private fun takeAnywhere(e: Entry, cards: List<Card>, borrow: Boolean) {
        if (cards.isEmpty()) return
        val room = rooms(cards)
        run("Asking Libby about \"${e.info.title}\"", results = true) {
            val (now, silent) = liveEverywhere(e, cards)
            val p = Soonest.pick(now, cards, room)
            val ready = if (p != null && p.hit.borrowable && room(p.card, true)) ready(p.hit.info, p.card, !p.hit.isAvailable) else null;
            {
                found = found?.with(now)
                when {
                    ready != null -> askBorrow(ready)
                    p == null || p.hit.notOwned -> message = "None of these libraries has \"${e.info.title}\" now."
                    p.hit.borrowable -> message = fullText(p.card, loans = true)
                    borrow -> gone(p.hit, p.card)
                    // a library that did not answer: its line is the search's, not said as if just read
                    else -> noHold(p.hit, p.card)?.let { message = it } ?: confirmHold(p.hit.info, p.card, if (p.card.id in silent) null else lineOf(p.hit))
                }
            }
        }
    }

    /**
     * On the worker: [e] as each library of [cards] has it now, one call each, in turn. A library that does not own it
     * answers nothing for it (seen live) and drops out; one that does not answer keeps what its search said, and is in
     * the set returned. A "whoa" still stops everything, and so does the tab closing ([stillOpen]).
     */
    private fun liveEverywhere(e: Entry, cards: List<Card>): Pair<Entry, Set<String>> {
        // another library's record of the title, for one the search did not find it at: whether that one owns it is its own
        val any = e.at.values.first().let { it.copy(info = it.info.copy(owned = null)) }
        val at = LinkedHashMap<String, Hit>(); val silent = HashSet<String>()
        for (c in cards) {
            stillOpen()
            val live = liveOrNull(c, listOf(e.id))
            val now = live?.get(e.id)
            when {
                live == null -> { silent += c.id; e.at[c.id]?.let { at[c.id] = it } }
                now != null -> at[c.id] = (e.at[c.id] ?: any).with(now)
            }
        }
        return Entry(e.id, at) to silent
    }

    /** How long the line is, for a question: "16 waiting on 9 copies, about 4 weeks"; null when nobody waits and no wait is known. */
    private fun lineOf(h: Hit): String? = listOfNotNull(LibbyText.waiting(h.holdsCount, h.ownedCopies), LibbyText.wait(h.waitDays)).joinToString(", ").ifBlank { null }

    /**
     * A title's dialog text: its subtitle, author, series and year, the card, what it is doing and how it reads when not in the app,
     * then what the catalog says of it (rating, subjects, publisher, language, ISBN), and its description.
     */
    private fun details(info: TitleInfo, card: Card?, status: String?, extra: String? = null): String {
        val (head, description) = detailsSplit(info, card, status, extra)
        return if (description == null) head else head + "\n\n" + description
    }

    /** The title's lines, and its description apart (null when it has none). */
    private fun detailsSplit(info: TitleInfo, card: Card?, status: String?, extra: String? = null): Pair<String, String?> {
        val facts = listOfNotNull(info.publisher.ifBlank { null }, info.languages.joinToString(", ").ifBlank { null }, info.isbn.ifBlank { null }?.let { "ISBN $it" })
        val head = listOfNotNull(
            info.subtitle.ifBlank { null }, info.author.ifBlank { null }, LibbyText.about(info), card?.name, status, extra,
            LibbyText.stars(info), info.subjects.take(6).joinToString(", ").ifBlank { null }, facts.joinToString("  ·  ").ifBlank { null },
        ).joinToString("\n")
        return head to (if (info.description.isBlank()) null else LibbyText.clip(info.description, DESCRIPTION_MAX))
    }

    /** A loan or hold comes from the sync without its description: its catalog record has not been fetched yet. */
    private fun needsRecord(info: TitleInfo) = info.description.isBlank() && !LibbyPlugin.records.containsKey(info.id)

    /** [info] with the catalog record already fetched for it, if any. */
    private fun known(info: TitleInfo): TitleInfo = LibbyPlugin.records[info.id]?.let { info.fill(it) } ?: info

    /**
     * On the worker: [info] with its catalog record, fetched once per title and kept. As it was when the record does not
     * come: details are not worth a refusal. A "whoa" still stops everything.
     */
    private fun record(card: Card, info: TitleInfo): TitleInfo {
        LibbyPlugin.records[info.id]?.let { return info.fill(it) }
        val r = try { api.title(card, info.id) } catch (e: LibbyApi.LibbyError) { if (e.result == "whoa") throw e; null } catch (e: java.io.IOException) { if (!onlyThis(e)) throw e; null }
        if (r != null) LibbyPlugin.records[info.id] = r
        return if (r != null) info.fill(r) else info
    }

    /**
     * Downloading takes the loan in that format, and Libby then keeps it in it (no Kindle for it after): so it asks.
     * [lead] is what came before, when the question follows a borrow ("Borrowed, due Oct 7"): said in it, not as a toast
     * under it, so the panel repaints once.
     */
    private fun confirmDownload(l: Loan, lead: String? = null) {
        Design.dialog(a).setTitle("Read on this reader?").setMessage(if (lead != null) "$lead.\n${fileText(l)}" else fileText(l))
            .setPositiveButton("Download") { _, _ -> download(l) }.setNegativeButton("Not now", null).show()
    }

    /** Why a loan that only comes as a file is asked about first: the file is how it reads here, and Libby keeps it so. */
    private fun fileText(l: Loan) =
        "\"${l.info.title}\" comes to this reader as a file, to read here. Libby then keeps this loan in that format, so it cannot also go to a Kindle."



    /** The hold question, naming the library, and the line there ([line], "16 waiting on 9 copies, about 4 weeks") when it was just read. */
    private fun confirmHold(info: TitleInfo, card: Card, line: String? = null) {
        val waits = line?.let { " " + it.replaceFirstChar { c -> c.uppercase() } + "." }.orEmpty()
        Design.dialog(a).setTitle("Place a hold?").setMessage("\"${info.title}\" at ${card.name}.$waits Libby lets you know when it is ready.")
            .setPositiveButton("Place hold") { _, _ -> placeHold(info, card) }
            .setNegativeButton("Not now", null).show()
    }

    /**
     * The hold, and where it stands in line, from the hold Libby sends back or else the fresh shelf ("Hold placed, 3rd
     * in line").
     */
    private fun placeHold(info: TitleInfo, card: Card) {
        if (full(card, loans = false)) return
        var line: Int? = null
        act("Placing the hold", "Hold placed", Effect(info.id, card.id, loans = false, adds = true),
            said = { s -> LibbyText.holdPlaced(line ?: s?.hold(info.id)?.position) }) { line = api.placeHold(card, info.id) }
    }

    /**
     * A borrow (or a renewal) ready to ask about: the title with its kind, the card, whether it takes a Lucky Day copy,
     * and Libby's periods for it. [period] is the one Yes sends: Libby's preference until another is tapped in the
     * question, and kept nowhere else.
     */
    private class Ready(val info: TitleInfo, val card: Card, val luckyDay: Boolean, val periods: Periods) {
        var period: Period? = periods.preferred
    }

    /** On the worker: what the Borrow question needs, the title's kind (for a record without one) and Libby's periods for it. */
    private fun ready(info: TitleInfo, card: Card, luckyDay: Boolean): Ready {
        val kind = info.kind.ifBlank { api.kindOf(card, info.id) }
        return Ready(info.copy(kind = kind), card, luckyDay, api.loanPeriods(card, info.id, kind))
    }

    /**
     * As [ready] for a details dialog, or null when the kind or period does not come for a reason that stops only this:
     * its Borrow then asks on its own. What stops everything (a "whoa", a lost link) still does.
     */
    private fun readyOrNull(info: TitleInfo, card: Card, luckyDay: Boolean): Ready? = try { ready(info, card, luckyDay) }
        catch (e: LibbyApi.LibbyError) { if (stops(e)) throw e; null } catch (e: java.io.IOException) { if (!onlyThis(e)) throw e; null }

    /**
     * Borrow asks first, and its question is whole when it shows: the title's kind (for a record without one) and the
     * lending period Libby offers for it are fetched while the heading says so, then the one dialog opens. A dialog that
     * filled in afterwards would cost the panel a second clean.
     */
    private fun confirmBorrow(info: TitleInfo, cardId: String, luckyDay: Boolean) {
        val card = shelf.card(cardId) ?: return
        if (paused() || full(card, loans = true)) return
        val known = known(info)
        run("Asking Libby about \"${info.title}\"") {
            val r = ready(known, card, luckyDay);
            { askBorrow(r) }
        }
    }

    /**
     * Borrow from the results: as [confirmBorrow], with the library's live numbers first (a search is a snapshot, and its
     * copy may have gone since). Gone: why, and a hold offered instead. The Lucky Day copy is only asked for while there
     * still is one; with a copy back on the shelf, the ordinary one is.
     */
    private fun borrowHit(h: Hit, card: Card) {
        run("Asking Libby about \"${h.info.title}\"") {
            val now = live(h, card)
            val r = if (now.borrowable) ready(now.info, card, !now.isAvailable) else null;
            { keep(card.id, now); if (r != null) askBorrow(r) else gone(now, card) }
        }
    }

    /** The Borrow question. With more than one period on offer, they are chosen from under the words, which then leave it out. */
    private fun askBorrow(r: Ready) {
        val info = r.info; val card = r.card
        r.period = r.periods.preferred
        val chooser = periodChooser(r)
        val lines = listOfNotNull(
            "\"${info.title}\" from ${card.name}" + (r.period?.takeIf { chooser == null }?.let { " for " + LibbyText.period(it) } ?: "") + ".",
            LibbyText.readsAs(info)?.let { it.replaceFirstChar { c -> c.uppercase() } + "." },
            if (r.luckyDay) "This is a Lucky Day copy, so it skips the line." else null,
        )
        Design.dialog(a).setTitle("Borrow it?").setMessage(lines.joinToString("\n")).apply { if (chooser != null) setView(chooser) }
            .setPositiveButton("Borrow") { _, _ -> borrow(r) }
            .setNegativeButton("Not now", null).show()
    }

    /**
     * The lending-period choice inside a Borrow or Renew question: Libby's options for the title in one segmented row,
     * the one it prefers filled. A tap moves the fill and what Yes sends, and nothing else: no request, no second
     * dialog, only the row repainted (the question stays up, so the panel is not cleaned). Five or more options show
     * their numbers alone, the unit said once above them. Null with fewer than two: there is nothing to choose.
     *
     * Drawn in the dialog's own fixed ink, as its text fields are: the dialog stays light in dark mode, where Design.INK
     * and PAPER turn round. The cells not chosen are left clear, on the dialog's own surface.
     */
    private fun periodChooser(r: Ready): View? {
        val options = r.periods.options
        if (options.size < 2) return null
        val unit = options.map { it.unit }.distinct().singleOrNull()
        val bare = options.size >= 5 && unit != null
        val ink = Design.DIALOG_INK; val paper = DIALOG_PAPER
        val stroke = Design.dp(a, 1.5f); val r8 = Design.dpf(a, 8f)
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Design.dp(a, 24f), Design.dp(a, 8f), Design.dp(a, 24f), Design.dp(a, 6f))
            addView(Design.text(a, if (bare) "Lending period, in $unit" else "Lending period", 13f, 500, DIALOG_SECONDARY).apply { setPadding(0, 0, 0, Design.dp(a, 8f)) })
            val cells = options.map { p ->
                Design.text(a, if (bare) "${p.n}" else LibbyText.period(p), 14.5f, 500, ink).apply {
                    gravity = Gravity.CENTER; maxLines = 1; contentDescription = LibbyText.period(p)
                }
            }
            fun paint() = cells.forEachIndexed { i, c ->
                val on = options[i] == r.period
                c.isSelected = on
                c.setTextColor(if (on) paper else ink)
                c.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (on) ink else android.graphics.Color.TRANSPARENT); setStroke(stroke, ink)
                    cornerRadii = when (i) {
                        0 -> floatArrayOf(r8, r8, 0f, 0f, 0f, 0f, r8, r8)
                        cells.size - 1 -> floatArrayOf(0f, 0f, r8, r8, r8, r8, 0f, 0f)
                        else -> FloatArray(8)
                    }
                }
            }
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                cells.forEachIndexed { i, c ->
                    // each cell's edge laid over its neighbour's, so every divider is one stroke wide
                    addView(c, LinearLayout.LayoutParams(0, Design.dp(a, 44f), 1f).apply { if (i > 0) leftMargin = -stroke })
                    c.setOnClickListener { if (r.period != options[i]) { r.period = options[i]; paint() } }
                }
            })
            paint()
        }
    }

    /**
     * The borrow itself, after Yes. Libby sends the loan back: its end goes in the toast ("Borrowed, due Oct 7"), from
     * the fresh shelf when the answer has none. A DRM-free loan then gets the Download question at once, which asks as
     * ever (it takes the loan in that format); one already downloaded here, or copy-protected, gets the toast alone.
     */
    private fun borrow(r: Ready) {
        val info = r.info; val card = r.card
        if (full(card, loans = true)) return
        var back: Loan? = null
        fun onShelf(s: Shelf?) = s?.loans?.firstOrNull { it.info.id == info.id && it.cardId == card.id }
        // every book alike once borrowed (2026-09-24): it is said, and it is on the shelf with its Read; a loan that
        // only comes as a file asks about that when it is first read, not here
        act("Borrowing", "Borrowed", Effect(info.id, card.id, loans = true, adds = true),
            said = { s -> LibbyText.borrowed(back?.expires?.takeIf { it > 0 } ?: onShelf(s)?.expires ?: 0L, LibbyPlugin.now()) }) { back = api.borrow(card, info, r.luckyDay, r.period) }
    }

    /** Renew from a loan's details that opened without its question ready (its periods did not come): asked first, then the question, whole. */
    private fun confirmRenew(l: Loan) {
        val card = shelf.card(l.cardId) ?: return
        if (paused()) return
        val known = known(l.info)
        run("Asking Libby about \"${l.info.title}\"") {
            val r = ready(known, card, false);
            { askRenew(l, r) }
        }
    }

    /**
     * The Renew question: the loan, its library and its end now, and the period, chosen as a borrow's is. Libby sets the
     * new end, so the question does not guess it.
     */
    private fun askRenew(l: Loan, r: Ready) {
        r.period = r.periods.preferred
        val chooser = periodChooser(r)
        val lines = listOfNotNull(
            "\"${l.info.title}\" at ${r.card.name}" + (LibbyText.dueOn(l.expires, LibbyPlugin.now())?.let { ", due $it" } ?: "") + ".",
            r.period?.takeIf { chooser == null }?.let { "Lending period: " + LibbyText.period(it) + "." },
        )
        Design.dialog(a).setTitle("Renew it?").setMessage(lines.joinToString("\n")).apply { if (chooser != null) setView(chooser) }
            .setPositiveButton("Renew") { _, _ -> renew(l, r) }
            .setNegativeButton("Not now", null).show()
    }

    /**
     * The renewal itself, after Yes. The new end comes from Libby's answer, else from the fresh shelf once it has moved
     * ("Renewed, due Oct 21"); after a failure on the way, the fresh shelf decides ([Renewal]). Turned down: said by
     * [renewRefused], which may offer a hold on the loan's details (never in a question of its own here: that would open
     * after network work).
     */
    private fun renew(l: Loan, r: Ready) {
        var back: Loan? = null
        fun later(x: Loan?) = x?.expires?.takeIf { it > l.expires }
        act("Renewing", "Renewed", Renewal(l.info.id, l.cardId, l.expires),
            said = { s -> LibbyText.renewed(later(back) ?: later(s?.loans?.firstOrNull { it.info.id == l.info.id && it.cardId == l.cardId }) ?: 0L, LibbyPlugin.now()) },
            refusal = { e -> renewRefused(l, r.card, e) }) { back = api.renew(r.card, r.info, r.period) }
    }

    /**
     * On the worker: a renewal Libby turned down, in words. Libby renews only while nobody waits for the title, so when
     * its word names holds or the renewal, or names nothing plain, the library's live line is asked (one catalog call):
     * people waiting are said with their number, and the loan's details then offer a hold. Any other word is Libby's,
     * and so is a 404 (the loan is not there to renew, whoever waits).
     */
    private fun renewRefused(l: Loan, card: Card, e: LibbyApi.LibbyError): () -> Unit {
        val word = LibbyApi.plainWords(listOf(e.result, e.upstream).filter { it.isNotBlank() }.joinToString(" "))
        val holds = Regex("\\bholds?\\b|\\bwait").containsMatchIn(word)
        val plain = e.code != 404 && e.upstream.isBlank() && (e.result.isBlank() || e.result.startsWith("upstream"))
        val waiting = if (holds || plain || "renew" in word) liveOrNull(card, listOf(l.info.id))?.get(l.info.id)?.holdsCount ?: 0 else 0
        val why = sentence(e)
        if (!holds && waiting <= 0) return { message = "\"${l.info.title}\" was not renewed. $why" }
        val who = if (waiting > 0) "$waiting ${if (waiting == 1) "person is" else "people are"} waiting for it" else "others are waiting for it"
        return {
            LibbyPlugin.refuseRenewal(l)
            val next = when {
                shelf.hold(l.info.id) != null -> "Your hold on it brings it back to you in turn."
                !card.canPlaceHolds -> "This card cannot place holds."
                // the row's own pill reads or opens the book: the hold is in the details, which its title opens
                else -> "Tap its title below to place a hold, so it comes back to you in turn."
            }
            // Libby's own word goes first when it named something other than the line (the line is then only likely why)
            message = if (holds || plain) "\"${l.info.title}\" was not renewed: $who. $next" else "\"${l.info.title}\" was not renewed. $why ${who.replaceFirstChar { it.uppercase() }}. $next"
        }
    }

    /** The copy went between the search and the tap: why, and the line instead where the library takes holds (asked first, as ever). */
    private fun gone(h: Hit, card: Card) {
        val why = "The last copy of \"${h.info.title}\" was just taken, so it cannot be borrowed now."
        noHold(h, card)?.let { message = "$why $it"; return }
        val line = listOfNotNull(LibbyText.waiting(h.holdsCount, h.ownedCopies), LibbyText.wait(h.waitDays)).joinToString(", ")
        Design.dialog(a).setTitle("Place a hold instead?")
            .setMessage(listOfNotNull(why, line.ifBlank { null }?.let { it.replaceFirstChar { c -> c.uppercase() } + "." }, "A hold at ${card.name} gets you in line.").joinToString("\n"))
            .setPositiveButton("Place hold") { _, _ -> placeHold(h.info, card) }
            .setNegativeButton("Not now", null).show()
    }

    /** Why no hold can be placed on [h] at [card] ("This card cannot place holds."), or null when one can. */
    private fun noHold(h: Hit, card: Card): String? = when {
        !h.isHoldable -> "${card.name} does not take holds on it."
        !card.canPlaceHolds -> "This card cannot place holds."
        else -> fullText(card, loans = false)
    }

    /**
     * A borrow of [h] turned down because its copy was just taken, in words that fit its row as the live numbers left
     * it: a hold is suggested only where one can be placed. The live numbers not yet showing it gone: that alone.
     */
    private fun takenText(h: Hit, card: Card): String =
        if (h.borrowable) LibbyApi.TAKEN else LibbyApi.TAKEN + " " + (noHold(h, card) ?: "Place a hold to get in line.")

    // ------------------------------------------------------------------ talking to Libby

    /**
     * The search key: [query] in the libraries chosen in the filter panel. On an empty field it goes back to Browse, asking
     * nothing, as Back does ([toBrowse]).
     */
    override fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) { toBrowse(); return }
        if (!usable()) { PanelClean.toast(a, if (store.expired) "Link Libby again first" else "Link Libby first"); return }
        val cards = scope().ifEmpty { PanelClean.toast(a, "Tap Refresh to fetch your library cards"); return }
        find(cards, q, store.filters, null, "")
    }

    /**
     * From results (a search, a list) back to the tab's first page, asking nothing: the arrow on the results' heading,
     * Back, the search key on an empty field. The page is swapped for another, so the panel is cleaned (the owner,
     * 2026-09-24, on ghosting). Returns whether there was anything to leave, else Back leaves the shelf.
     *
     * It always works (review 2, S1: Back did nothing at all while any tapped job ran, a download for a minute). A search,
     * list or More on its way, or waiting, is let go: its answer is not shown ([letGo]), so it cannot come back over
     * Browse. Anything else (a borrow, a download) goes on and is said in the heading until it is back. A line about the
     * results (a library that could not be asked for more) goes with them.
     */
    private fun toBrowse(): Boolean {
        // the link has run out: that page is the same with results or without, and Back leaves (review 2)
        if (!usable()) { found = null; return false }
        val waiting = queued?.results == true
        val running = busy && asking && !letGo
        if (found == null && !waiting && !running) return false
        if (waiting) queued = null
        if (running) { letGo = true; quietJob = true }
        val swap = found != null
        found = null; host.setQuery("")
        if (!answerAwaited()) message = null
        host.redraw(clean = swap)
        return true
    }

    override fun back(): Boolean = toBrowse()

    /**
     * A list tapped under Browse (or a subject chosen), asked of the libraries a search would ask. Its order and filter
     * are the list's own ("Most popular", "Available now"), not kept for what follows: going back leaves every filter as
     * it was (2026-09-24: "the default is all items"; a list used to leave its order set, and the filter button on).
     */
    private fun list(filters: SearchFilters, subject: Subject?, lead: String) {
        if (!usable() || paused()) return
        val cards = scope().ifEmpty { PanelClean.toast(a, "Tap Refresh to fetch your library cards"); return }
        // a list is not a search: the field lets go of the last search's words
        host.setQuery("")
        find(cards, "", filters, subject, lead, keep = false)
    }

    /**
     * [q] (blank: a list, of [subject] when there is one) in the libraries of [cards], one after another, with [filters].
     * The query, filters and scope ([scope], when it changes) are the results' only once they are back, the filter
     * panel included: a search turned away changes nothing, so they never show what the results were not asked with.
     * [keep]: the filters are also kept for the next search (a search's are; a Browse list's are its own). A
     * library that could not be searched is said under the heading, the others' titles shown; all of them failing is
     * the heading's message, the results left as they were.
     */
    private fun find(cards: List<Card>, q: String, filters: SearchFilters, subject: Subject?, lead: String, scope: String? = null, keep: Boolean = true) {
        run("Searching " + if (cards.size > 1) "all libraries" else cards.single().name, results = true) {
            val asked = eachLibrary(cards) { c -> api.search(c, q, 1, filters, subject?.id.orEmpty()) }
            val entries = Found.merge(emptyList(), asked.mapNotNull { r -> r.value?.let { r.card.id to it.hits } })
            covers.fetch(entries.map { it.info })
            val sources = asked.map { r -> Source(r.card.id, r.value, r.error?.let { couldNot(r.card, it, "searched") }) };
            {
                found = Found(q, subject, lead, filters, sources, entries, LibbyPlugin.now())
                if (keep) store.filters = filters
                if (scope != null) store.searchIn = scope
            }
        }
    }

    /**
     * On the worker: [call] for each of [cards] in turn. One that fails (the catalog refusing, no connection) is noted
     * and the next still asked; a "whoa" stops at once, as ever, and so does the tab closing ([stillOpen]). All of them
     * failing throws the first failure, so it reads as a single library's does; unless [allMayFail], for a caller with
     * something else to show then (the subjects kept from before).
     */
    private fun <T : Any> eachLibrary(cards: List<Card>, allMayFail: Boolean = false, call: (Card) -> T): List<Asked<T>> {
        val out = cards.map { c ->
            stillOpen()
            try { Asked(c, call(c), null) }
            catch (e: LibbyApi.LibbyError) { if (stops(e)) throw e; Asked<T>(c, null, e) }
            catch (e: java.io.IOException) { if (!onlyThis(e)) throw e; Asked<T>(c, null, e) }
        }
        if (!allMayFail && out.isNotEmpty() && out.all { it.error != null }) throw out.first().error!!
        return out
    }

    /** On the worker, before each library of a loop: the tab has closed, or the job was let go, so it ends here rather than ask the next. */
    private fun stillOpen() {
        if (closed) throw java.io.InterruptedIOException("the Libby screen was closed")
        if (letGo) throw java.io.InterruptedIOException("let go")
    }

    /**
     * On the worker: [e] ends only its own request (a library not answering, a timeout, no connection), not the job. The
     * tab closing ends the job: its interrupt reaches a request under way as an InterruptedIOException (a timeout is one
     * too, but only that request's).
     */
    private fun onlyThis(e: java.io.IOException) = !closed && !letGo && (e !is java.io.InterruptedIOException || e is java.net.SocketTimeoutException)

    /** What one library answered: [value], or why it did not ([error]). */
    private class Asked<T : Any>(val card: Card, val value: T?, val error: Exception?)

    /**
     * A library that failed, in a sentence: "Lakeside Downloadable Library could not be searched (no connection)."
     * The HTTP code only when it was a failure: an answer that came (200) but could not be read says so in words.
     */
    private fun couldNot(card: Card, e: Exception, what: String): String = when {
        e !is LibbyApi.LibbyError -> "${card.name} could not be $what (no connection)."
        e.code > 0 && e.code !in 200..299 -> "${card.name} could not be $what (HTTP ${e.code})."
        else -> "${card.name} could not be $what: ${e.message}"
    }

    /**
     * The next page from each library that has one, asked the way the results were (their filters, not the panel's now),
     * in turn, and merged as the first pages were: a title already showing gains the library, a new one goes at the end.
     * Added to the results as they are when it comes, not as they were at the tap: a quiet refresh it waited behind may
     * have brought their numbers up to date meanwhile. Results that are another search's by then are left alone.
     */
    private fun more() {
        val f = found ?: return
        val next = f.sources.filter { it.hasMore }.mapNotNull { s -> shelf.card(s.cardId)?.let { it to s.page!!.page + 1 } }.toMap()
        if (next.isEmpty()) return
        run("Loading more", results = true) {
            val asked = eachLibrary(next.keys.toList()) { c -> api.search(c, f.query, next.getValue(c), f.filters, f.subject?.id.orEmpty()) }
            covers.fetch(asked.flatMap { it.value?.hits.orEmpty() }.map { it.info })
            val failed = asked.mapNotNull { r -> r.error?.let { couldNot(r.card, it, "asked for more") } };
            {
                val cur = found
                if (cur != null && cur.sameAsk(f) && cur.pages == f.pages) found = cur.plus(asked.mapNotNull { r -> r.value?.let { r.card.id to it } })
                if (failed.isNotEmpty()) message = failed.joinToString(" ")
            }
        }
    }

    /**
     * Subjects, under Browse: the libraries' subjects in one list, the ones with the most titles first; a tap on one
     * closes it and shows that subject's list. Asked once a run per library (the answer is large), before the list opens:
     * it opens whole, and at once on later taps. A library whose subjects did not come is asked again on the next tap,
     * and failing again leaves it out: the list opens with the others' kept from before. Only when no library's subjects
     * are known does the heading say why.
     */
    private fun subjects() {
        if (!usable() || paused()) return
        val cards = scope().ifEmpty { PanelClean.toast(a, "Tap Refresh to fetch your library cards"); return }
        val known = cards.map { LibbyPlugin.subjects[it.libraryKey] }
        if (known.all { it != null }) { chooseSubject(Subject.merge(known.filterNotNull())); return }
        run("Asking for subjects") {
            val todo = cards.filter { LibbyPlugin.subjects[it.libraryKey] == null }
            // those asked all failing is not the end while another library's subjects are kept
            val asked = eachLibrary(todo, allMayFail = todo.size < cards.size) { c -> api.subjects(c) }
            for (r in asked) r.value?.let { LibbyPlugin.subjects[r.card.libraryKey] = it }
            val all = Subject.merge(cards.mapNotNull { LibbyPlugin.subjects[it.libraryKey] })
            val failed = asked.firstNotNullOfOrNull { it.error };
            {
                when {
                    all.isNotEmpty() -> chooseSubject(all)
                    failed != null -> message = sentence(failed)
                    else -> message = "The library's catalog sent no subjects."
                }
            }
        }
    }

    /** The Subjects list, names only (the counts differ by library): a tap closes it and shows that subject's list. */
    private fun chooseSubject(all: List<Subject>) {
        if (all.isEmpty()) return
        Design.pickDialog(a, "Subjects", all.map { it.name }) { i -> list(store.filters, all[i], "") }
    }

    private fun refresh(quiet: Boolean) {
        run(if (quiet) null else "Asking Libby", quiet = quiet) {
            val s = fresh();
            { setShelf(s) }
        }
    }

    /**
     * Quietly, what shows brought up to date once it is five minutes old: the shelf (a sync) and the results' numbers
     * (one catalog call per library for the titles it sent, per 100 titles). Nothing when both are recent: the tab is made each time it is chosen, and going
     * to Books and back is no reason to ask Libby again.
     */
    private fun catchUp() {
        val shelfOld = System.currentTimeMillis() - store.shelfAt > LibbyPlugin.STALE_MS
        // on the shelf ([onShelf]) the results are not shown, so their numbers are not asked for
        val f = if (onShelf) null else found?.takeIf { it.entries.isNotEmpty() && LibbyPlugin.now() - it.at > LibbyPlugin.STALE_MS }
        // each library about the titles it sent
        val asks = f?.let { asked(it).map { c -> c to it.entries.filter { e -> c.id in e.at }.map { e -> e.id } }.filter { (_, ids) -> ids.isNotEmpty() } }.orEmpty()
        if (!shelfOld && asks.isEmpty()) return
        run(null, quiet = true) {
            val s = if (shelfOld) fresh() else null
            val live = asks.map { (c, ids) -> stillOpen(); c.id to liveOrNull(c, ids) };
            {
                if (s != null) setShelf(s)
                // asked or not answered, they are left for another five minutes
                if (f != null && asks.isNotEmpty() && found === f) found = live.fold(f) { acc, (cardId, m) -> if (m != null) acc.withLive(cardId, m) else acc }.copy(at = LibbyPlugin.now())
            }
        }
    }

    /** The shelf from Libby, with the home's due dates and the covers brought up to it. On the worker. */
    private fun fresh(): Shelf = api.sync().also { s -> fetchedAt = store.shelfAt; endsFrom(s); covers.fetch(s.loans.map { it.info } + s.holds.map { it.info }) }

    /** [h] as its library has it now; as it was when the live answer does not come (the borrow itself is then the last word). On the worker. */
    private fun live(h: Hit, card: Card): Hit = liveOrNull(card, listOf(h.info.id))?.get(h.info.id)?.let { h.with(it) } ?: h

    /** The catalog's live numbers for [ids], or null when they do not come. A "whoa" still stops everything, and so does the tab closing. */
    private fun liveOrNull(card: Card, ids: List<String>): Map<String, Availability>? = try { api.availability(card.libraryKey, ids) }
        catch (e: LibbyApi.LibbyError) { if (e.result == "whoa") throw e; null } catch (e: java.io.IOException) { if (!onlyThis(e)) throw e; null }

    /** [h] in place of what the library of [cardId] had of the same title in the results. */
    private fun keep(cardId: String, h: Hit) { found = found?.with(cardId, h) }

    /** What stops everything, not only the one request: a "whoa", a lost or run-out link, a client Libby no longer takes. */
    private fun stops(e: LibbyApi.LibbyError) = (e.code == 401 && !LibbyApi.cardRefused(e)) || e.result in STOPS

    /** Libby turning down this one change (a limit reached, the copy gone). */
    private fun refusedOnly(e: LibbyApi.LibbyError) = e.code in 400..499 && !stops(e)

    /**
     * What a change does to the shelf, for reading a fresh one: [titleId] on [cardId], among the loans ([loans]) or the
     * holds, put there ([adds]: a borrow, a hold) or taken off (a return, a cancel).
     */
    private open class Effect(val titleId: String, val cardId: String, val loans: Boolean, val adds: Boolean) {
        /**
         * Whether [s] shows it went through: true, false, or null when it cannot tell. The title seen there says so either
         * way; the title missing only once Libby says that card's loans (or holds) all came, as a partial sync leaves
         * some out.
         */
        open fun happened(s: Shelf): Boolean? {
            val there = if (loans) s.loans.any { it.info.id == titleId && it.cardId == cardId } else s.holds.any { it.info.id == titleId && it.cardId == cardId }
            val whole = if (loans) s.loansComplete(cardId) else s.holdsComplete(cardId)
            return when { there -> adds; whole -> !adds; else -> null }
        }
    }

    /**
     * A renewal of the loan of [titleId] on [cardId], which ended at [was]: it went through when the loan is there with a
     * later end, and not when its end is the same or a whole sync no longer has it. A loan there with no end, or missing
     * from a partial sync, cannot tell.
     */
    private class Renewal(titleId: String, cardId: String, private val was: Long) : Effect(titleId, cardId, loans = true, adds = false) {
        override fun happened(s: Shelf): Boolean? {
            val l = s.loans.firstOrNull { it.info.id == titleId && it.cardId == cardId }
            return when {
                l != null -> if (l.expires > 0) l.expires > was else null
                s.loansComplete(cardId) -> false
                else -> null
            }
        }
    }

    /**
     * An action that changes the account, then a fresh shelf, and [done] as a toast. A change that went through is
     * reported even when the shelf then does not come. One that failed on Libby's side or on the way (a 5xx, a timeout)
     * may still have gone through, so it is never sent again: the fresh shelf says what happened, read by [effect] (the
     * loan is there, the hold is gone), and a shelf that cannot tell (a partial sync) says so rather than guess. A
     * "whoa" stops at once, with no shelf asked for; one that meets the shelf afterwards stops what would follow (no
     * Refresh advised, no question), since Libby would refuse it. A borrow or hold of one of the results that Libby
     * turns down brings that row up to date instead, from the catalog's live numbers, so it stops offering what was just
     * refused, and a copy just taken is worded by what the row then offers ([takenText]).
     *
     * Once it has gone through, [said] words it from what Libby sent back and the fresh shelf (null when that did not
     * come), and [then] may follow it with a question of its own, which then says it instead of a toast. A change with
     * words of its own for a refusal ([refusal], a renewal) has them worked out on the worker, and no shelf is asked for.
     */
    private fun act(
        doing: String, done: String, effect: Effect,
        said: (Shelf?) -> String = { done }, then: (Shelf?, String) -> Boolean = { _, _ -> false },
        refusal: ((LibbyApi.LibbyError) -> (() -> Unit))? = null, change: () -> Unit,
    ) {
        // only what the change's own library has of it: another library's would be read at, and worded for, the wrong one
        val watched = if (effect.adds) found?.entry(effect.titleId)?.at?.get(effect.cardId) else null
        val watchedCard = if (watched != null) shelf.card(effect.cardId) else null
        run(doing) {
            var failure: Exception? = null
            var refused: LibbyApi.LibbyError? = null
            var own: LibbyApi.LibbyError? = null
            try { change() } catch (e: LibbyApi.LibbyError) {
                when {
                    e.code >= 500 && e.result != "whoa" -> failure = e
                    watched != null && watchedCard != null && refusedOnly(e) -> refused = e
                    refusal != null && refusedOnly(e) -> own = e
                    else -> throw e
                }
            } catch (e: java.io.IOException) { failure = e }
            val no = refused
            val now = if (no != null && watched != null && watchedCard != null) live(watched, watchedCard) else null
            val told = own?.let { refusal?.invoke(it) }
            val s = if (no == null && own == null) try { fresh() } catch (_: Exception) { null } else null
            {
                if (s != null) setShelf(s)
                val why = (failure as? LibbyApi.LibbyError)?.let { "HTTP ${it.code}" } ?: "no answer"
                val seen = s?.let { effect.happened(it) }
                // the shelf met a "whoa": Libby turns everything away for a while, Refresh and a Download included
                val slowed = !calm()
                when {
                    told != null -> told()
                    no != null -> {
                        if (now != null) keep(effect.cardId, now)
                        message = if (now != null && watchedCard != null && LibbyApi.TITLE_GONE in listOf(no.result, no.upstream)) takenText(now, watchedCard) else sentence(no)
                    }
                    failure == null || seen == true -> {
                        val told = said(s)
                        if (s == null) message = "$told. The shelf did not refresh; " + (if (slowed) pauseText() + "." else "tap Refresh.")
                        if (slowed || !then(s, told)) PanelClean.toast(a, told)
                    }
                    seen == false -> message = "It did not go through ($why). The shelf below is as Libby has it now."
                    slowed -> message = "Libby did not confirm it, so it may have gone through. ${pauseText()}, then tap Refresh before trying again."
                    s != null -> message = "Libby did not confirm it. Tap Refresh before trying again: it may have gone through."
                    else -> message = "Libby did not answer. Tap Refresh before trying again: it may have gone through."
                }
            }
        }
    }

    /**
     * The home's due dates for downloaded books, from the shelf just fetched. A loan no longer there has ended, but only
     * when Libby says that card's loans all came (a partial sync leaves some out, and the book keeps its date).
     */
    private fun endsFrom(s: Shelf) {
        for ((book, _) in db.pluginBooks(LibbyPlugin.id)) {
            val ref = db.pluginRef(book.id) ?: continue
            val loan = s.loans.firstOrNull { ref(it.cardId, it.info.id) == ref }
            if (loan != null) db.setPluginBook(book.id, LibbyPlugin.id, ref, loan.expires)
            else if (s.loansComplete(ref.substringBefore('/'))) db.setPluginBook(book.id, LibbyPlugin.id, ref, 1L)
        }
    }

    /**
     * The loan's file into the library, then opened: a loan that only comes as a file reads this way (its Read). Asking
     * Libby for it takes the loan in that format whether or not the
     * file then arrives, so the shelf is fetched once afterwards either way, to show it: unless Libby stopped everything
     * (a "whoa", a lost or run-out link, an outdated client), when that sync would be turned away too. The identity is
     * renewed first, on its own: a renewal that fails ends it there, with Libby never asked for the file.
     */
    private fun download(l: Loan) {
        val format = l.info.downloadFormat ?: return
        run("Downloading \"${l.info.title}\"") {
            downloading = true
            try { api.refreshIfOld() } catch (e: Exception) { downloading = false; throw e }
            val ext = if (format.id.contains("pdf")) "pdf" else "epub"
            val tmp = File(a.cacheDir, "libby-${System.nanoTime()}.$ext")
            var stopped = false
            val outcome: () -> Unit = try {
                val url = try { api.downloadUrl(l.cardId, l.info.id, format.id) } catch (e: LibbyApi.LibbyError) { stopped = stops(e); throw e }
                var last = -1
                LibbyPlugin.http(a).download(url, tmp) { done, total ->
                    val pct = if (total > 0) (done * 100 / total).toInt() else -1
                    if (pct >= 0 && pct / 10 != last / 10) { last = pct; a.runOnUiThread { host.status("Downloading \"${l.info.title}\", $pct%") } }
                }
                LibbyDownload.refusal(tmp, ext)?.let { throw LibbyApi.LibbyError(0, "", it) }
                a.runOnUiThread { host.status("Adding \"${l.info.title}\" to the library") }
                val safe = l.info.title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifBlank { "Libby book" }
                val id = when (val r = LibbyPlugin.addBook(a, db, tmp, "$safe.$ext", "libby:${ref(l.cardId, l.info.id)}")) {
                    is Importer.Result.Added -> r.id
                    is Importer.Result.Exists -> r.id
                    is Importer.Result.Skipped -> throw LibbyApi.LibbyError(0, "", "The reader could not add it: ${r.why}.")
                    is Importer.Result.Failed -> throw LibbyApi.LibbyError(0, "", "The reader could not add it: ${r.why}.")
                }
                db.setPluginBook(id, LibbyPlugin.id, ref(l.cardId, l.info.id), l.expires)
                db.rename(id, l.info.title, l.info.author)
                // Libby's cover art is the book's real cover; the rendered first page may not be
                covers.file(l.info.id).takeIf { it.exists() }?.let { f ->
                    BitmapFactory.decodeFile(f.absolutePath)?.let { bmp ->
                        java.io.FileOutputStream(Importer(a, db).coverFile(id)).use { o -> bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, o) }
                    }
                };
                // it was downloaded to be read (the loan's Read): it opens now, before the sync after it, and only over
                // its own screen: over another (a book opened meanwhile) it would take that one's place (review, S1)
                val said = "\"${l.info.title}\" is on your shelf."
                if (closed) com.bookedos.reader.ui.ShelfImports.landed(a, said)
                else a.runOnUiThread {
                    if (closed || a.isDestroyed) com.bookedos.reader.ui.ShelfImports.landed(a, said)
                    else if (com.bookedos.reader.epd.InFront.resumed(a)) host.openBook(id) else PanelClean.toast(a, said)
                };
                {}
            } catch (e: Exception) {
                val msg = sentence(e);
                { message = msg }
            } finally { tmp.delete() }
            val s = if (!stopped && calm() && !closed) try { fresh() } catch (_: Exception) { null } else null
            downloading = false;
            { if (s != null) setShelf(s); outcome() }
        }
    }

    /**
     * One thing at a time: shows [doing] (null: quietly), runs [work] on the worker, then on the main thread applies what it
     * returns and draws once. A failure shows as the heading's message, the shelf left as it was. Inside the wait Libby
     * asked for after a "whoa" nothing is sent at all: a tapped job says until when, a quiet one just does not run.
     * Returns whether the job was taken.
     */
    private fun run(doing: String?, quiet: Boolean = false, results: Boolean = false, work: () -> (() -> Unit)): Boolean {
        if (!calm()) { if (!quiet) PanelClean.toast(a, pauseText()); return false }
        if (busy) {
            // a tapped action waits behind a quiet refresh (or a search let go); anything else is one too many
            if (quietJob && !quiet && queued == null) { queued = Job(doing, results, work); message = "${doing ?: "Working"}..."; host.redraw(); return true }
            if (!quiet) PanelClean.toast(a, "One moment: Libby is still answering")
            return false
        }
        busy = true; quietJob = quiet; asking = results; letGo = false; val g = ++gen
        if (doing != null) { message = "$doing..."; host.redraw() }
        worker.execute {
            val apply = try { work() } catch (e: Exception) { val msg = sentence(e); ({ message = msg }) }
            a.runOnUiThread {
                if (g != gen || a.isDestroyed) return@runOnUiThread
                // let go (Back): nothing it brought is shown, not even its failure
                val dropped = letGo
                busy = false; quietJob = false; asking = false; letGo = false; message = null
                val was = found
                if (!dropped) apply()
                messageQuiet = quiet
                // a job that waited behind a quiet refresh goes now, unless that refresh met a "whoa"
                val next = queued; queued = null
                if (next != null && run(next.doing, results = next.results, work = next.work)) return@runOnUiThread
                // new results (a search, a list, a filter or a library changed) swap the page: cleaned; the same results
                // brought up to date, More, or the shelf's rows: a partial
                host.status(null); host.redraw(clean = LibbyText.swapped(was, found))
            }
        }
        return true
    }

    /** A failure as the heading's sentence. */
    private fun sentence(e: Exception): String = (e as? LibbyApi.LibbyError)?.message ?: when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException -> "No connection to Libby. Check Wi-Fi and try again."
        else -> "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
    }

    private companion object {
        /** Libby's words that stop everything rather than one request. */
        val STOPS = setOf("whoa", "missing_chip", "client_upgrade_required")
        /**
         * Kinds of loan Libby does not count toward a card's loan limit (help.libbyapp.com/en-us/6003.htm): magazines.
         * Its "Extras" do not count either, but their kind has not been seen.
         */
        val UNCOUNTED = setOf("magazine")
        /** A description longer than this is cut at a word in the dialog. */
        const val DESCRIPTION_MAX = 1500
        /** The words on a filled cell in a question: the dialog's own paper, white, or black on dark pages ([Design.dialog]). */
        val DIALOG_PAPER get() = if (Design.dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        /** A caption inside a question: the dialog's secondary grey, light or dark. */
        val DIALOG_SECONDARY get() = if (Design.dark) 0xFFB0B0AC.toInt() else 0xFF5E5C57.toInt()
    }
}

/** How long things take, how big they are and how they read, in words. */
object LibbyText {
    /** "Due today", "Due tomorrow", "Due in 5 days", "Loan ended", or "" when unknown. */
    fun due(expires: Long, now: Long = System.currentTimeMillis()): String {
        if (expires <= 0) return ""
        if (expires < now) return "Loan ended"
        val zone = java.time.ZoneId.systemDefault()
        val days = java.time.temporal.ChronoUnit.DAYS.between(
            java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), java.time.Instant.ofEpochMilli(expires).atZone(zone).toLocalDate())
        return when (days) { 0L -> "Due today"; 1L -> "Due tomorrow"; else -> "Due in $days days" }
    }

    /** A loan's end as a date: "Oct 7", with the year when it is not this one; null when unknown. */
    fun dueOn(expires: Long, now: Long = System.currentTimeMillis()): String? {
        if (expires <= 0) return null
        val zone = java.time.ZoneId.systemDefault()
        val d = java.time.Instant.ofEpochMilli(expires).atZone(zone).toLocalDate()
        val year = java.time.Instant.ofEpochMilli(now).atZone(zone).year
        return d.format(java.time.format.DateTimeFormatter.ofPattern(if (d.year == year) "MMM d" else "MMM d, yyyy", java.util.Locale.getDefault()))
    }

    /** After a borrow: "Borrowed, due Oct 7", or "Borrowed" when Libby did not say when it ends. */
    fun borrowed(expires: Long, now: Long = System.currentTimeMillis()): String = dueOn(expires, now)?.let { "Borrowed, due $it" } ?: "Borrowed"

    /** After a renewal: "Renewed, due Oct 21", or "Renewed" when Libby did not say the new end. */
    fun renewed(expires: Long, now: Long = System.currentTimeMillis()): String = dueOn(expires, now)?.let { "Renewed, due $it" } ?: "Renewed"

    /**
     * When Libby starts taking a renewal, said before then: "Can be renewed from Oct 4", or from its time when that is
     * today ("Can be renewed from 4:00 PM today", [time] writing the time as the reader's clock does).
     */
    fun renewFrom(at: Long, now: Long, time: (Long) -> String): String {
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate() == java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        return "Can be renewed from " + if (today) time(at) + " today" else dueOn(at, now).orEmpty()
    }

    /** After a hold: "Hold placed, 3rd in line" ("next in line" when first), or "Hold placed" when Libby did not say. */
    fun holdPlaced(position: Int?): String = listOfNotNull("Hold placed", position?.let(::place)).joinToString(", ")

    /** A hold's place in words: "next in line" for the first, then "2nd in line", "3rd in line"; null when unknown (0). */
    fun place(position: Int): String? = when {
        position <= 0 -> null
        position == 1 -> "next in line"
        else -> "${ordinal(position)} in line"
    }

    /** 2nd, 3rd, 4th, 11th, 12th, 13th, 21st, 102nd: the teens take "th" whatever their last digit. */
    fun ordinal(n: Int): String {
        val suffix = if (n % 100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
        return "$n$suffix"
    }

    /**
     * A card at its limit: "10 of 10 loans on this card" ([what] is "loans" or "holds"); null while there is room, and
     * when the limit is not known (0).
     */
    fun full(count: Int, limit: Int, what: String): String? =
        if (limit > 0 && count >= limit) "$count of $limit ${if (limit == 1) what.removeSuffix("s") else what} on this card" else null

    /**
     * How a title reads, only where it is not a book read here: its kind, in Libby ("audiobook, in Libby"). Every ebook
     * reads in this app, however Libby lends it, and that goes unsaid (2026-09-23: "it's a given it is read in
     * the app"; 2026-09-24: no DRM toggle, filter or word, "Treat them all as the same").
     */
    fun readsAs(info: TitleInfo): String? = if (info.isEbook) null else "${info.kind}, in Libby"

    /**
     * A hold's line (LibbyTab's, and the shelf's): a copy waiting to be borrowed, or delivery paused, says all there is;
     * else what is known of the wait (when a title not out yet comes, the place in line, Libby's estimate), "On hold" when
     * nothing is. Then how it reads, when it is not a book. Only the line's first word takes a capital; one in search
     * results ([inResults]) starts with "On hold", once, and the wait follows in lowercase.
     */
    fun holdLine(h: Hold, inResults: Boolean = false): String {
        val parts = mutableListOf<String>()
        when {
            h.isAvailable -> parts += "your copy is ready"
            h.suspended -> parts += "delivery paused"
            else -> {
                if (h.info.preRelease) parts += coming(h.info.releaseDate).replaceFirstChar { it.lowercase() }
                place(h.position)?.let { parts += it }
                wait(h.waitDays)?.let { parts += it }
            }
        }
        if (inResults || parts.isEmpty()) parts.add(0, "on hold")
        readsAs(h.info)?.let { parts += it }
        return parts.joinToString("  ·  ").replaceFirstChar { it.uppercase() }
    }

    /** A file's size: "about 1.2 MB", "about 480 KB"; null when unknown. */
    fun size(bytes: Long): String? = when {
        bytes <= 0 -> null
        bytes < 1_000_000 -> "about ${maxOf(1, (bytes + 500) / 1000)} KB"
        else -> "about " + java.math.BigDecimal.valueOf(bytes / 1_000_000.0).setScale(1, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + " MB"
    }

    /** A lending period: "14 days", "1 day". */
    fun period(p: Period): String = "${p.n} " + if (p.n == 1) p.unit.removeSuffix("s") else p.unit

    /**
     * Libby's estimated wait in words: "about 5 days", "about 4 weeks", "about 4 months"; null when there is none. A
     * unit is used once the wait is three of it (days under three weeks, weeks under three months), and the count is
     * rounded up: the wait said is never shorter than Libby's estimate and less than a third longer, and a hold that
     * comes sooner than said is the better surprise.
     */
    fun wait(days: Int): String? {
        if (days <= 0) return null
        val (unit, length) = WAIT_UNITS.firstOrNull { days >= 3 * it.second } ?: ("day" to 1.0)
        val n = kotlin.math.ceil(days / length).toInt()
        return "about $n $unit" + if (n == 1) "" else "s"
    }

    /** The units a wait is said in beyond days, the longest first, with their length in days (a month: a year's twelfth). */
    private val WAIT_UNITS = listOf("month" to 365.25 / 12, "week" to 7.0)

    /** How long the line is: "6 waiting on 2 copies", "6 waiting" when the copies are not known; null when nobody waits. */
    fun waiting(holds: Int, copies: Int): String? = when {
        holds <= 0 -> null
        copies <= 0 -> "$holds waiting"
        else -> "$holds waiting on $copies cop${if (copies == 1) "y" else "ies"}"
    }

    /** Copies that skip the line (Libby's Lucky Day) beside it: "+1 Lucky Day"; null when there are none. */
    fun lucky(copies: Int): String? = if (copies > 0) "+$copies Lucky Day" else null

    /**
     * Where a title sits in its series and the year it came out: "Book 2 of Bridgerton, 2015", "Books 1-3 of Bridgerton"
     * (a collection), "2015"; null when neither is known.
     */
    fun about(info: TitleInfo): String? {
        val order = info.seriesOrder.trim()
        val series = info.series.trim().ifBlank { null }?.let { s ->
            when {
                order.isEmpty() -> s
                order.any { it == '-' || it == ',' || it == '&' } -> "Books $order of $s"
                else -> "Book $order of $s"
            }
        }
        return listOfNotNull(series, info.year.ifBlank { null }).joinToString(", ").ifBlank { null }
    }

    /** A title not out yet: "Coming Nov 4", with the year when it is not this one; "Coming soon" when the date is unknown or past. */
    fun coming(date: String, today: java.time.LocalDate = java.time.LocalDate.now()): String {
        val d = try { java.time.LocalDate.parse(date) } catch (_: Exception) { null }
        if (d == null || !d.isAfter(today)) return "Coming soon"
        return "Coming " + d.format(java.time.format.DateTimeFormatter.ofPattern(if (d.year == today.year) "MMM d" else "MMM d, yyyy", java.util.Locale.getDefault()))
    }

    /** A rating: "4.3 stars from 1,849 ratings"; null when unrated. */
    fun stars(info: TitleInfo): String? {
        if (info.stars <= 0) return null
        val from = if (info.starCount > 0) " from " + String.format(java.util.Locale.getDefault(), "%,d", info.starCount) + " rating" + (if (info.starCount == 1) "" else "s") else ""
        return String.format(java.util.Locale.US, "%.1f", info.stars) + " stars" + from
    }

    /**
     * Under Libraries, in the filter panel and Settings: how many libraries there are to search (two cards at one library
     * are one library, and then the cards are counted too), and how many cards the library would not confirm last time
     * ("2 libraries, 1 to sign in again", "1 library, 2 cards"); "Add a library" with none.
     */
    fun librariesLine(cards: List<Card>, refused: Int): String {
        if (cards.isEmpty()) return "Add a library"
        val libraries = cards.distinctBy { it.libraryKey.ifBlank { it.id } }.size
        return "$libraries librar${if (libraries == 1) "y" else "ies"}" +
            (if (cards.size > libraries) ", ${cards.size} cards" else "") + (if (refused > 0) ", $refused to sign in again" else "")
    }

    /**
     * A card's own line on its tile in Libraries: the name given to it when that is not the library's ("Kids' card"),
     * and the number it signs in with, only its last four digits ("Card ending 4821"), or the username when it is not
     * a number. Null when there is neither. A name of digits alone is Libby's own for a card nobody named (seen on
     * real cards, 2026-09-24: "1234567"), and says nothing the number does not.
     */
    fun cardLine(c: Card): String? {
        val user = c.username.trim()
        val digits = user.filter { it.isDigit() }
        val who = when {
            user.isEmpty() -> null
            digits.length >= 5 && user.all { it.isDigit() || it == ' ' || it == '-' } -> "Card ending " + digits.takeLast(4)
            else -> "Signed in as $user"
        }
        val named = c.cardName.trim().takeIf { it.any { ch -> ch.isLetter() } && !it.equals(c.libraryName.trim(), ignoreCase = true) }?.let { "\"$it\"" }
        return listOfNotNull(named, who).joinToString("  ·  ").ifBlank { null }
    }

    /**
     * The results [now] are another page than [was]: shown where there were none, put away, or another search or list
     * (or the same asked another way). The same search brought up to date, or with More, is not.
     */
    fun swapped(was: Found?, now: Found?): Boolean = when {
        was === now -> false
        was == null || now == null -> true
        else -> !now.sameAsk(was)
    }

    /** The Sort pill's word for an order. */
    fun sortName(sort: String): String = when (sort) { "newlyadded" -> "Newly added"; "mostpopular" -> "Most popular"; else -> "Relevance" }

    /** The filter pill's words, and a Browse list's. */
    const val AVAILABLE_NOW = "Available now"

    /**
     * What results are called in their heading: "Results for "emma""; with no search word, the [subject]'s name, else
     * the list the filters make, what was tapped for it ([lead]) first: "Available now", "Newly added", "Most popular",
     * and "All titles" when they make none.
     */
    fun listName(query: String, subject: String?, lead: String, f: SearchFilters): String = when {
        query.isNotBlank() -> "Results for \"$query\""
        subject != null -> subject
        lead == Found.BY_AVAILABLE && f.availableOnly -> AVAILABLE_NOW
        f.sort != SearchFilters.RELEVANCE -> sortName(f.sort)
        f.availableOnly -> AVAILABLE_NOW
        else -> "All titles"
    }

    /** A count as the reader's locale groups it: "28,689". */
    fun number(n: Int): String = String.format(java.util.Locale.getDefault(), "%,d", n)

    /** Names in a sentence: "A", "A and B", "A, B and C". */
    fun and(names: List<String>): String = if (names.size <= 1) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()

    /** [s] cut at a word near [max] characters, with "..." after, when it is longer. */
    fun clip(s: String, max: Int): String = if (s.length <= max) s else s.take(max).substringBeforeLast(' ').trimEnd(',', ';', ':', '.') + "..."
}

/**
 * What a download has to look like before it goes into the library. A DRM-free EPUB is a zip ("PK"), a PDF starts
 * "%PDF". One that starts "<" is a page, not a book: an Adobe license (an ACSM) or an error, which the reader cannot
 * open and must not add.
 */
object LibbyDownload {
    fun refusal(f: File, ext: String): String? {
        val head = ByteArray(64)
        val n = try { f.inputStream().use { it.read(head) } } catch (_: Exception) { -1 }
        if (n <= 0) return "The download was empty. Nothing was added. Try again."
        val start = String(head, 0, n, Charsets.ISO_8859_1)
        if (start.removePrefix("\u00EF\u00BB\u00BF").trimStart().startsWith("<"))
            return "Libby sent a web page or a license instead of the book, so nothing was added. Try again later, or read it in Libby."
        return when {
            ext == "epub" && !start.startsWith("PK") -> "The download is not an EPUB file, so nothing was added."
            ext == "pdf" && !start.startsWith("%PDF") -> "The download is not a PDF file, so nothing was added."
            else -> null
        }
    }
}

/**
 * Covers for the tab, fetched from Libby's image server once each and kept in the cache folder. Fetched a few at a time
 * before the tab draws, so the panel paints the list once with its covers rather than twice; decoded there too, at the
 * size a row shows them, and kept decoded, so a redraw decodes nothing (each redraw used to decode every cover again,
 * full size, on the main thread). Every row's cover is looked up on each redraw, in the same order, so the cache holds
 * far more than the tab shows: a least-recently-used cache smaller than one pass would miss on every row.
 */
class Covers(ctx: Context) {
    private val dir = File(ctx.cacheDir, "libby-covers").also { it.mkdirs() }
    private val appCtx = ctx.applicationContext
    /** A row's cover slot, in pixels: 44 dp across, and half again as high (BookShape). A cover is decoded to just cover it. */
    private val slot = Design.dp(ctx, 44f)

    fun file(titleId: String) = File(dir, titleId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".img")

    fun fetch(titles: List<TitleInfo>) {
        val todo = titles.filter { it.coverUrl.startsWith("https://") && !file(it.id).exists() }.distinctBy { it.id }.take(48)
        if (todo.isNotEmpty()) {
            val pool = Executors.newFixedThreadPool(4)
            for (t in todo) pool.execute {
                val f = file(t.id); val part = File(f.path + ".part")
                try { LibbyPlugin.http(appCtx).download(t.coverUrl, part) { _, _ -> }; if (!part.renameTo(f)) part.delete() } catch (_: Exception) { part.delete() }
            }
            pool.shutdown()
            pool.awaitTermination(12, TimeUnit.SECONDS)
        }
        for (t in titles.distinctBy { it.id }.take(96)) bitmap(t.id)       // decoded here, on the worker, not while drawing
    }

    /**
     * [titleId]'s cover, decoded once and kept; null while there is none (or it is not a picture). One decode at a time,
     * so a redraw that meets the worker decoding the same cover waits for it rather than decoding it again. The lock is
     * the decodes' own, not the cache's: a redraw finding a cover already kept never waits behind a decode.
     */
    fun bitmap(titleId: String): android.graphics.Bitmap? {
        kept.get(titleId)?.let { return it }
        synchronized(decoding) {
            kept.get(titleId)?.let { return it }
            if (titleId in unreadable) return null
            val f = file(titleId)
            if (!f.exists()) return null
            val bmp = decode(f)
            if (bmp == null) unreadable += titleId else kept.put(titleId, bmp)
            return bmp
        }
    }

    /**
     * [f] at the size that just covers the slot: the largest power-of-two step down still covering it, then scaled the
     * rest of the way. On the Boox a 300 x 400 px cover comes out 105 x 140 px, some 29 KB, where the step alone left it
     * at 150 x 200 (60 KB). A cover smaller than the slot is kept as it is.
     */
    private fun decode(f: File): android.graphics.Bitmap? {
        decodes.incrementAndGet()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        val w = bounds.outWidth; val h = bounds.outHeight
        val scale = if (w > 0 && h > 0) minOf(1.0, maxOf(slot.toDouble() / w, slot * 1.5 / h)) else 1.0
        val fitW = Math.ceil(w * scale - 1e-6).toInt(); val fitH = Math.ceil(h * scale - 1e-6).toInt()
        var step = 1
        while (scale < 1.0 && w / (step * 2) >= fitW && h / (step * 2) >= fitH) step *= 2
        val sampled = try {
            BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = step; inPreferredConfig = android.graphics.Bitmap.Config.RGB_565 })
        } catch (_: Exception) { null } ?: return null
        if (scale >= 1.0 || sampled.width <= fitW) return sampled
        val fit = try { android.graphics.Bitmap.createScaledBitmap(sampled, fitW, fitH, true) } catch (_: Exception) { return sampled }
        if (fit !== sampled) sampled.recycle()
        return fit
    }

    companion object {
        /**
         * Covers decoded, by title id (the same at every library), up to an eighth of the app's memory, between 8 and
         * 32 MB: at about 29 KB a cover, 8 MB holds some 280 rows' covers and 32 MB over a thousand.
         */
        private val kept = object : android.util.LruCache<String, android.graphics.Bitmap>(
            (Runtime.getRuntime().maxMemory() / 8).coerceIn(8L shl 20, 32L shl 20).toInt()) {
            override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
        }
        /** Held while a cover is decoded: one decode at a time ([bitmap]). */
        private val decoding = Any()
        private val unreadable: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        /** How many covers have been decoded, for the tests. */
        val decodes = java.util.concurrent.atomic.AtomicInteger()
        /** Drop what is kept decoded (with the account). */
        fun forget() { kept.evictAll(); unreadable.clear() }
    }
}
