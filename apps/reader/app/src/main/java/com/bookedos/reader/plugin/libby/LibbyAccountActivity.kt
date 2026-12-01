// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.Eink
import com.bookedos.reader.ui.PanelClean
import java.util.concurrent.Executors
import com.bookedos.reader.ui.InkScroll

/**
 * The reader's Libby account: its libraries, and linking and unlinking the reader.
 *
 * Linked, it is Libraries: each library card as a card of its own (the library, the card's name and number, its loans
 * and holds, and whether the library wants it signed in again), tapped for Sign in again, Rename or Remove, and Add a
 * library under them (LibbySignInActivity, with a card number and PIN). Not linked, the two ways in:
 * Import from another device (a setup code from Libby on a phone; [EXTRA_CODE] opens straight onto it) and Find your
 * library.
 *
 * Libby's own way: this reader asks Libby for a setup code and shows it; the person types it on a phone or tablet
 * already signed in to Libby (Menu, Copy To Another Device, Enter Setup Code). There is nothing to tap here after
 * that: the reader asks Libby every few seconds whether the code has been typed, and links as soon as it has.
 *
 * The code works for 60 seconds, counted down under it. One ticker does both jobs, once a second: it repaints only the
 * countdown's own line, in Regal (PanelClean.text), so the panel neither flashes nor redraws the page, and when a poll
 * is due it sends one (never two at once). The page itself is rebuilt only as the code comes and when it is done with
 * (linked, ran out, refused), each time followed by one clean of the screen.
 */
class LibbyAccountActivity : Activity() {

    private lateinit var store: LibbyStore
    private lateinit var api: LibbyApi
    private lateinit var body: LinearLayout
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var code: LibbyApi.LinkCode? = null
    private var message: String? = null
    private var busy = false
    /** The setup code's steps are showing, rather than the choice between a library card and a code. */
    private var codeSteps = false
    /**
     * The identity the reader had when the setup code's steps were opened ("" when it was not linked): a code can now be
     * used while the reader is linked (Import from another device, from Libraries), so "the reader is linked" no longer
     * says a code went through. [newlyLinked] does.
     */
    private var linkedWith = ""
    /** When the shelf shown was fetched: a card signed in on the sign-in screen brings a newer one. */
    private var shownAt = 0L
    /** Whether the page shown was built linked: a card signed in whose shelf did not come changes this, not [shownAt] (review R21). */
    private var shownLinked = false
    /** The page's scroll, for the partial the screen asks for when it is rebuilt in place ([work]). */
    private lateinit var page: ScrollView

    // ------------------------------------------------------------------ the live code

    /** The countdown and a status line under it: kept across rebuilds, so a tick only ever changes their text. */
    private lateinit var countdown: TextView
    private lateinit var status: TextView
    private var resumed = false
    /** A poll is out: never two at once. */
    private var polling = false
    /** When the last poll came back, or the code was shown: the next poll goes [pollDelay] after it. */
    private var lastAnswerAt = 0L
    private var pollDelay = POLL_MS
    /** The poll after the minute is up has been sent: nothing more is asked for this code. */
    private var lastSent = false
    /** Libby could not be reached for the last word on a code: Check again is offered rather than "it ran out". */
    private var unsure = false
    /** Bumped whenever a code is dropped, so an answer for an older one is not applied (unless it linked the reader). */
    private var gen = 0

    private val tick: Runnable = Runnable {
        val c = code ?: return@Runnable
        if (!resumed || unsure) return@Runnable
        val t = LibbyPlugin.now()
        val left = c.expiresAt - t
        PanelClean.text(this, countdown, clockText(left), resumed)
        if (!polling && t < store.slowUntil) { endCode(pauseMessage()); return@Runnable }
        if (left <= 0) {
            // typed in the last seconds: Libby may have it yet, so one poll more, then its answer ends the code
            if (!polling && !lastSent) poll(c, last = true)
            return@Runnable
        }
        if (!polling && t - lastAnswerAt >= pollDelay) poll(c, last = false)
        main.postDelayed(tick, (left % 1000).let { if (it == 0L) 1000L else it } + 15L)   // just past the next second
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Design.setDark(Prefs(this).darkMode)
        store = LibbyStore(this); api = LibbyPlugin.api(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Design.PAPER) }
        Eink.insetForStatusBar(root)
        root.addView(Design.header(this, "Libby") { finish() }); root.addView(Design.hairline(this))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(InkScroll(this).also { page = it }.apply { addView(body); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) })
        // one line each, full width and centred, tabular figures: the text changes, the box never moves
        countdown = Design.text(this, "", 30f, 500).apply {
            gravity = Gravity.CENTER; maxLines = 1; fontFeatureSettings = "tnum"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(0, 0, 0, Design.dp(this@LibbyAccountActivity, 8f))
        }
        status = Design.text(this, "", 14.5f, 500, Design.INK).apply {
            gravity = Gravity.CENTER; maxLines = 1
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(Design.dp(context, 20f), Design.dp(context, 6f), Design.dp(context, 20f), Design.dp(context, 2f))
        }
        setContentView(root)
        codeSteps = intent.getBooleanExtra(EXTRA_CODE, false)
        linkedWith = store.identity
        build()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // back from signing a card in (or from the shelf, which fetched a newer one): shown as it is now
        if (code == null && !busy && (store.shelfAt != shownAt || (store.linked && !store.expired) != shownLinked)) { build(); PanelClean.screenChanged(this) }
        // a poll linked it while away (not while one is still out: its sync may yet undo the link, and its answer ends the code)
        if (code != null && !polling && newlyLinked()) { endCode(null); return }
        if (code != null) next()                                                        // asks at once if one is due
    }

    override fun onPause() { resumed = false; main.removeCallbacks(tick); super.onPause() }

    /**
     * The worker is let finish, not interrupted: a poll out when the screen goes may be in the middle of collecting an
     * account Libby has already handed over (the clone spends the code), and must get as far as keeping it. What it would
     * show is dropped (isDestroyed).
     */
    override fun onDestroy() { gen++; main.removeCallbacks(tick); worker.shutdown(); super.onDestroy() }

    private fun build() {
        body.removeAllViews()
        (countdown.parent as? ViewGroup)?.removeView(countdown); (status.parent as? ViewGroup)?.removeView(status)
        val c = code
        shownAt = store.shelfAt; shownLinked = store.linked && !store.expired
        // a code that went through closes its steps: the libraries it brought show
        if (c == null && codeSteps && newlyLinked()) codeSteps = false
        // a link that has run out is linked again the same way: a library card or a new code
        shownPage = when {
            store.linked && !store.expired && c == null && !codeSteps -> { libraries(); "libraries" }
            c != null -> { showCode(c); "code" }
            codeSteps -> { intro(); "intro" }
            else -> { ways(); "ways" }
        }
    }

    /** Which page [build] drew last: another after a job means the page was swapped, and is cleaned rather than touched up. */
    private var shownPage = ""

    /**
     * A setup code has linked the reader: linked, not run out, and to another chip than the one it had when the steps were
     * opened. The chip, not the identity: the tab renewing the identity meanwhile (same chip, a new token) is not a link.
     */
    private fun newlyLinked(): Boolean =
        store.linked && !store.expired && LibbyApi.shortChip(store.identity) != LibbyApi.shortChip(linkedWith)

    /** Import from another device: the setup code's steps, over the reader's link when it has one. */
    private fun startImport() {
        linkedWith = store.identity; codeSteps = true; message = null
        build(); PanelClean.screenChanged(this)
    }

    /**
     * Not linked: the two ways in, as the owner named them (2026-09-24): Import from another device (a setup code typed in
     * Libby on a phone or tablet brings every card there at once) and Find your library (searched for here, then signed
     * in with its card number and PIN).
     */
    private fun ways() {
        body.addView(heading(if (store.expired) "The link has run out" else "Add your libraries"))
        if (store.expired) body.addView(para("A link to Libby lasts about a week while the reader is used. Import from another device again, or find your library and sign in with its card."))
        body.addView(para("Import from another device: with Libby on your phone or tablet, a setup code brings every library card you have there at once."))
        body.addView(para("Find your library: search for it here and sign in with its card number and PIN."))
        message?.let { body.addView(para(it, bold = true)) }
        body.addView(pill("Import from another device", filled = true, enabled = !busy) { startImport() })
        body.addView(pill("Find your library", filled = false, enabled = !busy) { startActivity(android.content.Intent(this, LibbySignInActivity::class.java)) })
    }

    private fun intro() {
        if (store.expired) {
            body.addView(heading("The link has run out"))
            body.addView(para("A link to Libby lasts about a week while the reader is used. Link again the same way: on your phone, open Libby, " +
                "tap Menu, Copy To Another Device, then Enter Setup Code. Then show a new code here."))
            message?.let { body.addView(para(it, bold = true)) }
            body.addView(pill(if (busy) "Asking Libby..." else "Show a setup code", filled = true, enabled = !busy) { newCode() })
            return
        }
        val over = store.linked && !store.expired
        body.addView(heading("Import from another device"))
        body.addView(para("First, on your phone or tablet: open Libby, tap Menu, Copy To Another Device, then Enter Setup Code. " +
            "Leave that screen open."))
        body.addView(para("Then show a setup code here and type it on the phone. The code works for 60 seconds, counted down on screen, " +
            "and this reader links by itself once Libby has it. Your library cards, loans and holds then show " + whereShown(store) + "."))
        body.addView(para(if (over) "This reader then shows the Libby account on that device, with every library card it has, in place of the one it shows now."
            else "Nothing is shared but your Libby shelf. Unlinking later removes it from this reader."))
        message?.let { body.addView(para(it, bold = true)) }
        body.addView(pill(if (busy) "Asking Libby..." else "Show a setup code", filled = true, enabled = !busy) { newCode() })
        if (over) body.addView(pill("Back to your libraries", filled = false, enabled = !busy) { codeSteps = false; message = null; build(); PanelClean.screenChanged(this) })
        else body.addView(pill("Find your library instead", filled = false, enabled = !busy) { startActivity(android.content.Intent(this, LibbySignInActivity::class.java)) })
    }

    private fun showCode(c: LibbyApi.LinkCode) {
        body.addView(heading("Type this code in Libby"))
        body.addView(Design.text(this, c.shown, 44f, 500).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.08f; fontFeatureSettings = "tnum"
            setPadding(0, Design.dp(this@LibbyAccountActivity, 18f), 0, Design.dp(this@LibbyAccountActivity, 2f))
        })
        body.addView(countdown)
        body.addView(para("On your phone: Libby, Menu, Copy To Another Device, Enter Setup Code. " +
            "This reader links by itself as soon as Libby has the code.").apply { gravity = Gravity.CENTER })
        body.addView(status)
        message?.let { body.addView(para(it, bold = true).apply { gravity = Gravity.CENTER }) }
        if (unsure) {
            body.addView(pill(if (busy) "Checking..." else "Check again", filled = true, enabled = !busy) { check() })
            body.addView(pill("Show a new code", filled = false, enabled = !busy) { newCode() })
        } else {
            body.addView(pill("New code", filled = false, enabled = !busy) { newCode() })
        }
    }

    /**
     * Libraries: each card as a card, tapped for what can be done with it, then Add a library, Refresh and Unlink. What
     * is sent to Libby from here changes the account everywhere, so each change asks first.
     */
    private fun libraries() {
        val shelf = store.shelf()
        body.addView(heading("Your libraries"))
        body.addView(para(when {
            // linked, but the sync after it failed: the cards are there, the shelf just did not come (review 2, S5)
            shelf.cards.isEmpty() && store.shelfAt == 0L -> "Linked. Libby has not sent your libraries yet: tap Refresh."
            shelf.cards.isEmpty() -> "No library cards yet. Find your library to add one with its card number and PIN."
            else -> "Tap a library to sign in to it again, rename its card or remove it."
        }))
        for (card in shelf.cards) body.addView(tile(card, shelf))
        // the two ways to add libraries, named as on the linking screen: one with its card here, or all of another device's
        for ((label, icon, go) in listOf<Triple<String, Design.Icon?, () -> Unit>>(
            Triple("Find your library", Design.Icon.ADD) { startActivity(android.content.Intent(this, LibbySignInActivity::class.java)) },
            Triple("Import from another device", null) { startImport() },
        )) body.addView(LinearLayout(this).apply {
            setPadding(Design.dp(context, 20f), Design.dp(context, if (icon != null) 16f else 10f), Design.dp(context, 20f), 0)
            addView(Design.pillButton(this@LibbyAccountActivity, label, icon, false) { if (!busy) go() }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 52f))
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Design.dpf(context, Design.BOX_RADIUS_DP); setColor(Design.PAPER); setStroke(Design.dp(context, 1.5f), Design.INK) }
            })
        })
        message?.let { body.addView(para(it, bold = true)) }
        body.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(Design.dp(context, 20f), Design.dp(context, 20f), Design.dp(context, 20f), 0)
            addView(Design.pillButton(this@LibbyAccountActivity, if (busy) "Asking Libby..." else "Refresh", null, false) { if (!busy) refresh() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, Design.dp(context, 46f), 1f); alpha = if (busy) 0.5f else 1f
            })
            addView(Design.pillButton(this@LibbyAccountActivity, "Unlink this reader", null, false) { if (!busy) unlink() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, Design.dp(context, 46f), 1f).apply { leftMargin = Design.dp(context, 10f) }
                alpha = if (busy) 0.5f else 1f
            })
        })
        body.addView(Design.sheetNote(this, "A card number and PIN go straight to Libby, which checks them with the library, as Libby's own app does. " +
            "This reader never keeps a PIN. Removing a card or signing in changes your Libby account on every device where you use it."))
    }

    /**
     * One library card, drawn as one: its library, the card's own name and number ([LibbyText.cardLine]), its loans and
     * holds, and, when its library would not confirm it last time, that it needs signing in again. Tapped: its actions.
     */
    private fun tile(card: Card, shelf: Shelf): View = LinearLayout(this).apply {
        val refused = card.id in store.refused
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = Design.dpf(context, Design.BOX_RADIUS_DP); setColor(Design.PAPER); setStroke(Design.dp(context, if (refused) 3f else 1.5f), Design.INK)
        }
        setPadding(Design.dp(context, 16f), Design.dp(context, 14f), Design.dp(context, 12f), Design.dp(context, 14f))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Design.dp(context, 20f); rightMargin = Design.dp(context, 20f); topMargin = Design.dp(context, 12f)
        }
        isClickable = true
        val loans = card.loanCount ?: shelf.loans.count { it.cardId == card.id }
        val holds = card.holdCount ?: shelf.holds.count { it.cardId == card.id }
        // everything the tile says, for a screen reader: two cards at one library are told apart by their lines (review R19)
        contentDescription = listOfNotNull(card.name, LibbyText.cardLine(card), counts(loans, holds), if (refused) "needs signing in again" else null).joinToString(", ")
        setOnClickListener { if (!busy) cardActions(card) }
        addView(android.widget.ImageView(context).apply {
            setImageDrawable(Design.IconDrawable(Design.Icon.CARD, Design.dp(context, 30f), Design.INK, 0.8f))
            layoutParams = LinearLayout.LayoutParams(Design.dp(context, 30f), Design.dp(context, 30f)).apply { rightMargin = Design.dp(context, 14f) }
        })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Design.text(context, card.name, 16f, 600).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(0f, 1.15f) })
            LibbyText.cardLine(card)?.let { addView(Design.text(context, it, 13f, 400, Design.SECONDARY).apply { setPadding(0, Design.dp(context, 4f), 0, 0) }) }
            addView(Design.text(context, counts(loans, holds), 13f, 400, Design.SECONDARY).apply { setPadding(0, Design.dp(context, 3f), 0, 0) })
            if (refused) addView(Design.text(context, "Needs signing in again", 13.5f, 600).apply { setPadding(0, Design.dp(context, 6f), 0, 0) })
        })
        addView(android.widget.ImageView(context).apply {
            setImageDrawable(Design.IconDrawable(Design.Icon.CHEVRON_RIGHT, Design.dp(context, 18f), Design.INK))
            layoutParams = LinearLayout.LayoutParams(Design.dp(context, 18f), Design.dp(context, 18f)).apply { leftMargin = Design.dp(context, 8f) }
        })
    }

    private fun counts(loans: Int, holds: Int) = "$loans loan${if (loans == 1) "" else "s"}, $holds hold${if (holds == 1) "" else "s"}"

    /** What can be done with [card]: sign in to it again, rename it, remove it. */
    private fun cardActions(card: Card) {
        Design.dialog(this).setTitle(card.name).setItems(arrayOf("Sign in again", "Rename", "Remove from Libby")) { _, i ->
            when (i) {
                0 -> signInAgain(card)
                1 -> rename(card)
                else -> confirmRemove(card)
            }
        }.setNegativeButton("Close", null).show()
    }

    /** The sign-in screen, opened on [card]'s library and card system, its number filled in: the PIN is typed again. */
    private fun signInAgain(card: Card) {
        if (card.websiteId.isBlank()) { message = "Libby has not said which library this card is from. Tap Refresh, then try again."; build(); return }
        startActivity(android.content.Intent(this, LibbySignInActivity::class.java)
            .putExtra(LibbySignInActivity.EXTRA_WEBSITE, card.websiteId).putExtra(LibbySignInActivity.EXTRA_LIBRARY, card.name)
            .putExtra(LibbySignInActivity.EXTRA_ILS, card.ilsName).putExtra(LibbySignInActivity.EXTRA_USER, card.username))
    }

    /** Rename [card] in Libby (its name shows in Libby too): asked in a small dialog, sent on Save. */
    private fun rename(card: Card) {
        val input = android.widget.EditText(this).apply {
            // Libby's own name for a card nobody named is its number: nothing to start from
            setText(card.cardName.takeIf { n -> n.any { it.isLetter() } }.orEmpty()); setSelection(text.length); isSingleLine = true
            hint = "Card name"; setTextColor(Design.DIALOG_INK)
        }
        val box = android.widget.FrameLayout(this).apply {
            setPadding(Design.dp(context, 24f), Design.dp(context, 8f), Design.dp(context, 24f), 0); addView(input)
        }
        com.bookedos.reader.ui.Modal.show(Design.dialog(this).setTitle("Rename card").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty() && name != card.cardName) work { api.renameCard(card.id, name); api.sync(); { message = "Renamed to \"$name\"." } }
            }.setNegativeButton("Cancel", null), input)
    }

    /** Remove [card] from the Libby account, after saying what that does. Nothing is sent before Remove. */
    private fun confirmRemove(card: Card) {
        Design.dialog(this).setTitle("Remove ${card.name}?")
            .setMessage("This takes the card out of your Libby account, on this reader and on every other device where you use Libby. " +
                "Its loans are not returned and its holds are not cancelled; they show again if you add the card back. Books downloaded here stay on the shelf.")
            .setPositiveButton("Remove") { _, _ -> work { api.removeCard(card.id); api.sync(); { message = "${card.name} removed." } } }
            .setNegativeButton("Keep", null).show()
    }

    private fun unlink() {
        Design.dialog(this).setTitle("Unlink this reader?")
            .setMessage("Your Libby account stays as it is, on your phone and everywhere else. This reader forgets it; books already downloaded stay on the shelf.")
            .setPositiveButton("Unlink") { _, _ -> store.unlink(); code = null; codeSteps = false; linkedWith = ""; message = null; build() }
            .setNegativeButton("Keep", null).show()
    }

    // ------------------------------------------------------------------ the code's life

    /** A fresh code from Libby: the countdown starts, and the first poll goes [POLL_MS] later. */
    private fun begin(c: LibbyApi.LinkCode) {
        gen++
        code = c; message = null; unsure = false
        linkedWith = store.identity
        polling = false; lastSent = false; pollDelay = POLL_MS; lastAnswerAt = LibbyPlugin.now()
        countdown.text = clockText(c.expiresAt - LibbyPlugin.now()); status.text = ""
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // no sleeping in the middle of the minute
    }

    /** The ticker again now: repaint, and poll if one is due. Only on screen. */
    private fun next() { main.removeCallbacks(tick); if (resumed && code != null && !unsure) tick.run() }

    /** Ask Libby, on the worker, whether the code has been typed; the answer comes back on the main thread. */
    private fun poll(c: LibbyApi.LinkCode, last: Boolean) {
        polling = true
        if (last) lastSent = true
        val g = gen
        worker.execute {
            val answer: Any = try { api.checkLink(c) } catch (e: Exception) { e }
            runOnUiThread { if (!isDestroyed) polled(c, g, answer) }
        }
    }

    private fun polled(c: LibbyApi.LinkCode, g: Int, answer: Any) {
        polling = false
        lastAnswerAt = LibbyPlugin.now()
        // a link that went through stands, whatever happened on this screen meanwhile
        if (answer is LibbyApi.LinkState.Linked || newlyLinked()) { endCode(null); return }
        if (g != gen || code !== c) return
        when {
            answer === LibbyApi.LinkState.Expired -> endCode(RAN_OUT)
            answer === LibbyApi.LinkState.Waiting -> { pollDelay = POLL_MS; PanelClean.text(this, status, "", resumed); next() }
            answer is LibbyApi.LibbyError && answer.result == "whoa" -> endCode(pauseMessage())
            answer is LibbyApi.LibbyError && answer.code < 500 -> endCode(answer.message)
            else -> {
                // no connection, or Libby failing for the moment (a 5xx, an answer that did not read): keep asking,
                // more slowly after a failure on Libby's side; past the minute there is no asking left
                if (lastSent) {
                    unsure = true; message = UNSURE; status.text = ""
                    main.removeCallbacks(tick); window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    // a lone frame after a still minute, which the daemon's settle can miss: asked for (review 2, S4)
                    build(); repainted(); return
                }
                if (answer !is java.io.IOException) pollDelay = (pollDelay * 2).coerceAtMost(MAX_POLL_MS)
                PanelClean.text(this, status, "No answer from Libby yet. Still trying.", resumed)
                next()
            }
        }
    }

    /** The code is done with (linked, ran out, refused): the ticker stops first, then one rebuild and one clean. */
    private fun endCode(msg: String?) {
        main.removeCallbacks(tick)
        gen++
        code = null; unsure = false; message = msg
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        build()
        if (resumed) PanelClean.screenChanged(this)          // only for this screen, while it is the one in front
    }

    // ------------------------------------------------------------------ talking to Libby

    private fun newCode() {
        if (busy) return
        gen++; main.removeCallbacks(tick); code = null; unsure = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        work {
            when {
                newlyLinked() -> ({ message = null })        // a poll still out linked the reader meanwhile
                LibbyPlugin.now() < store.slowUntil -> ({ message = pauseMessage() })
                else -> { val c = api.startLink(); { begin(c) } }
            }
        }
    }

    /**
     * After the minute, when Libby could not be reached for its last word: ask once more, by hand. Its answer ends the
     * code as a poll's would (and with the same clean), unless Libby still cannot be reached.
     */
    private fun check() {
        val c = code ?: return
        if (busy) return
        if (LibbyPlugin.now() < store.slowUntil) { endCode(pauseMessage()); return }
        busy = true; build(); repainted()
        val g = gen
        worker.execute {
            val answer: Any = try { api.checkLink(c) } catch (e: Exception) { e }
            runOnUiThread { if (!isDestroyed) { busy = false; checked(c, g, answer) } }
        }
    }

    private fun checked(c: LibbyApi.LinkCode, g: Int, answer: Any) {
        if (answer is LibbyApi.LinkState.Linked || newlyLinked()) { endCode(null); return }
        if (g != gen || code !== c) { build(); repainted(); return }
        when {
            answer is LibbyApi.LibbyError && answer.result == "whoa" -> endCode(pauseMessage())
            answer is LibbyApi.LibbyError && answer.code < 500 -> endCode(answer.message)
            answer is LibbyApi.LinkState -> endCode(RAN_OUT)
            else -> { message = STILL_UNSURE; build(); repainted() }            // still no word from Libby: the choice stays
        }
    }

    private fun refresh() = work { api.sync(); { message = null } }

    private fun work(job: () -> (() -> Unit)) {
        if (busy) return
        busy = true; build(); repainted()
        worker.execute {
            val apply = try { job() } catch (e: Exception) {
                val msg = when {
                    // the link ran out (or Libby lost it): the page it lands on says so, with the ways back in; RELINK's
                    // "Settings, Libby, Your libraries" would send the reader to this very screen
                    e is LibbyApi.LibbyError && e.result in setOf("expired", "chip_changed") -> null
                    e is LibbyApi.LibbyError -> e.message
                    else -> "No connection to Libby. Check Wi-Fi and try again."
                }
                ({ message = msg })
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val was = shownPage
                busy = false; apply(); build()
                // another page (the intro for the code, the libraries a link brought, the ways in once the link ran out)
                // is a swap: cleaned, as every other swap here is; the same page touched up, a partial (review 2, S4)
                if (shownPage != was) PanelClean.screenChanged(this) else repainted()
                next()
            }
        }
    }

    /**
     * The page rebuilt in place (Refresh, a rename, a removal, Checking...): a partial of it, asked for by the screen
     * (the app owns its refresh; review R14). A dialog's own clean, when one has just closed, covers it instead.
     */
    private fun repainted() = PanelClean.changed(this, com.bookedos.reader.epd.UpdateQuality.TEXT, PanelClean.partialArea(this, page))

    private fun pauseMessage() =
        "Libby asked for a pause. Try after " + android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(store.slowUntil)) + "."

    // ------------------------------------------------------------------ pieces

    private fun heading(s: String) = Design.text(this, s, 19f, 600).apply { setPadding(Design.dp(context, 20f), Design.dp(context, 24f), Design.dp(context, 20f), Design.dp(context, 4f)) }

    private fun para(s: String, bold: Boolean = false) = Design.text(this, s, 14.5f, if (bold) 500 else 400, Design.INK).apply {
        setPadding(Design.dp(context, 20f), Design.dp(context, 8f), Design.dp(context, 20f), Design.dp(context, 4f)); setLineSpacing(0f, 1.4f)
    }

    private fun pill(label: String, filled: Boolean, enabled: Boolean, onClick: () -> Unit): View = LinearLayout(this).apply {
        setPadding(Design.dp(context, 20f), Design.dp(context, 14f), Design.dp(context, 20f), 0)
        addView(Design.pillButton(this@LibbyAccountActivity, label, null, filled) { if (enabled) onClick() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 50f))
            alpha = if (enabled) 1f else 0.5f
        })
    }

    companion object {
        /**
         * Where a card's loans and holds show: the Libby tab, which is only on the shelf while Libby is switched on
         * (Settings, Libby; a library can be added from there while it is off: review R13).
         */
        fun whereShown(store: LibbyStore): String =
            if (store.enabled) "on your shelf" else "on your shelf once Show Libby on the shelf is on (Settings, Libby)"

        /** An Intent extra: open on the setup code's steps rather than the choice of ways in. */
        const val EXTRA_CODE = "code"
        /** How often Libby is asked while a code is live, counted from its last answer: 15 at most in the minute. */
        const val POLL_MS = 4_000L
        /** The longest wait between polls after Libby has failed on its side (doubling from [POLL_MS]). */
        const val MAX_POLL_MS = 16_000L
        const val RAN_OUT = "That code ran out before Libby had it. Open Enter Setup Code on your phone first, then show a new code."
        const val UNSURE = "Libby could not be reached to finish. If you typed the code in time, tap Check again; otherwise show a new code."
        const val STILL_UNSURE = "Still no answer from Libby. Check Wi-Fi, then tap Check again, or show a new code."

        /** "1:00" down to "0:00", whole seconds rounded up, so the first second shows 1:00 and the last 0:01. */
        fun clockText(leftMs: Long): String {
            val s = ((leftMs.coerceAtLeast(0L) + 999L) / 1000L).coerceAtMost(99L * 60L)
            return "%d:%02d".format(s / 60, s % 60)
        }
    }
}
