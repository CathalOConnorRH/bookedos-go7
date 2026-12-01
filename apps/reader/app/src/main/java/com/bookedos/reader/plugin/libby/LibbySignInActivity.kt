// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.bookedos.reader.data.Prefs
import com.bookedos.reader.ui.Design
import com.bookedos.reader.ui.Eink
import com.bookedos.reader.ui.PanelClean
import java.util.concurrent.Executors
import com.bookedos.reader.ui.InkScroll

/**
 * Adding a library with its card, or signing a card in again (2026-09-24: "allow the end user be able to add,
 * edit, etc libraries and enter in their library card and pin when applicable").
 *
 * Three steps, each the whole screen: find the library (Libby's library search, by name, city or ZIP code); choose the
 * member library that gave the card, when the library shares Libby with others; then type the card number and, when the
 * library asks for one, the PIN, and Sign in. Opened from a card's Sign in again, it starts at the last step with the
 * number filled in ([EXTRA_WEBSITE], [EXTRA_ILS], [EXTRA_USER]).
 *
 * Two things happen on pages that are not this reader's, shown here in a web view for the person to use, never filled in
 * or answered by the reader: Libby's check that a person is signing in (when Libby asks for it, as its own app shows it),
 * and a library that signs its readers in on its own page. Libby then sends them back to one of its own addresses, which
 * the view stops at, and the sign-in goes on with what came back.
 *
 * The PIN lives in its field until the card is signed in, then is cleared; it is never saved with the screen's state,
 * written anywhere or logged.
 */
class LibbySignInActivity : Activity() {

    private lateinit var store: LibbyStore
    private lateinit var api: LibbyApi
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private val worker = Executors.newSingleThreadExecutor()
    private var busy = false
    private var message: String? = null

    /** The identity this sign-in goes as, made on the first call to Libby (LibbyApi.beginSignIn). */
    private var session: LibbyApi.SignIn? = null
    /** The last search's libraries (null: nothing searched yet) and its words. */
    private var hits: List<LibraryHit>? = null
    private var searched = ""
    private var library: LibraryHit? = null
    private var forms: SignInForms? = null
    private var form: SignInForm? = null
    /** Signing a card in again: its card system, to choose that form without asking. */
    private var againIls = ""
    private var again = false

    // kept across rebuilds, so what is typed (and the keyboard) stays
    private lateinit var searchBox: LinearLayout
    private lateinit var userBox: LinearLayout
    private lateinit var pinBox: LinearLayout
    private val searchField get() = Design.fieldEdit(searchBox)
    private val userField get() = Design.fieldEdit(userBox)
    private val pinField get() = Design.fieldEdit(pinBox)

    /** Libby's check or the library's own page, while one is showing, and which of the two. */
    private var web: WebView? = null
    private var webIsCheck = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Design.setDark(Prefs(this).darkMode)
        store = LibbyStore(this); api = LibbyPlugin.api(this)
        searchBox = Design.field(this, "Library, city or ZIP code", Design.Icon.SEARCH)
        searchField.apply {
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEARCH) { find(); true } else false }
        }
        userBox = Design.field(this, "")
        userField.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_NEXT
            if (android.os.Build.VERSION.SDK_INT >= 26) setAutofillHints(View.AUTOFILL_HINT_USERNAME)
        }
        pinBox = Design.field(this, "")
        pinField.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            typeface = userField.typeface               // a password field turns monospace by itself; the dots need not
            letterSpacing = 0.25f                       // but in this face they sit close: spaced, they can be counted
            imeOptions = EditorInfo.IME_ACTION_DONE
            // the PIN is never put in the screen's saved state (an EditText saves its text by default)
            isSaveEnabled = false
            if (android.os.Build.VERSION.SDK_INT >= 26) setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { signIn(null); true } else false }
        }
        val website = intent.getStringExtra(EXTRA_WEBSITE).orEmpty()
        if (website.isNotBlank()) {
            again = true
            library = LibraryHit(website, intent.getStringExtra(EXTRA_LIBRARY).orEmpty().ifBlank { "Your library" }, "", "")
            againIls = intent.getStringExtra(EXTRA_ILS).orEmpty()
            userField.setText(intent.getStringExtra(EXTRA_USER).orEmpty())
        }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Design.PAPER) }
        Eink.insetForStatusBar(root)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = InkScroll(this).apply { addView(body); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        setContentView(root)
        build()
        if (again) loadForms()
    }

    /**
     * This screen's web pages (Libby's check, the library's sign-in) need the web engine's timers, which are the whole
     * process's: a Libby book left open behind may have paused them (WebTimers). Started, they run; the reading window
     * does not pause them while this screen is started. This screen never pauses them itself.
     */
    override fun onStart() { super.onStart(); WebTimers.started(this) }
    override fun onStop() { super.onStop(); WebTimers.stopped(this) }

    override fun onDestroy() {
        gen++
        web?.let { it.stopLoading(); it.destroy() }
        worker.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            web != null -> closeWeb(if (webIsCheck) "Libby's check was closed before it finished." else "The library's sign-in was closed before it finished.")
            // Back steps back through the screen before it leaves it (not from Sign in again: that came straight here)
            !again && form != null && (forms?.forms?.size ?: 0) > 1 -> { form = null; message = null; rebuilt() }
            !again && library != null -> { library = null; forms = null; form = null; message = null; rebuilt() }
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------ the screen

    private fun build() {
        root.removeAllViews()
        root.addView(Design.header(this, title()) { onBackPressed() })
        root.addView(Design.hairline(this))
        val w = web
        if (w != null) { root.addView(w, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)); return }
        root.addView(scroll)
        body.removeAllViews()
        listOf(searchBox, userBox, pinBox).forEach { (it.parent as? ViewGroup)?.removeView(it) }
        val lib = library
        val fs = forms
        val f = form
        when {
            lib == null -> findStep()
            fs == null -> waiting(lib)
            f == null -> chooseStep(lib, fs)
            else -> cardStep(lib, f)
        }
    }

    private fun title(): String = when {
        web != null && webIsCheck -> "Libby's check"
        web != null -> "Sign in at the library"
        again -> "Sign in again"
        else -> "Add a library"
    }

    /** Rebuilt and one clean, for a step that has changed the screen (not for a keystroke). */
    private fun rebuilt() { build(); PanelClean.screenChanged(this) }

    private fun findStep() {
        body.addView(heading("Find your library"))
        body.addView(para("Search by the library's name, its city or a ZIP code."))
        body.addView(padded(searchBox))
        body.addView(button(if (busy) "Searching..." else "Search", filled = true) { find() })
        message?.let { body.addView(para(it, bold = true)) }
        val found = hits ?: return
        if (found.isEmpty()) { body.addView(para("No library found for \"$searched\". Try its city or ZIP code.")); return }
        body.addView(Design.sectionLabel(this, if (found.size == 1) "1 library" else "${found.size} libraries"))
        for (h in found) {
            body.addView(row(h.name, h.place) { choose(h) })
            body.addView(Design.rowRule(this))
        }
    }

    private fun waiting(lib: LibraryHit) {
        body.addView(heading(lib.name))
        if (busy) body.addView(para("Asking Libby how this library signs its readers in..."))
        message?.let { body.addView(para(it, bold = true)) }
        if (!busy) body.addView(button("Try again", filled = true) { loadForms() })
        if (!again) body.addView(button("Choose another library", filled = false) { library = null; message = null; rebuilt() })
    }

    /** A library shared by several (Lakeside): which of them gave the card. */
    private fun chooseStep(lib: LibraryHit, fs: SignInForms) {
        body.addView(heading(lib.name))
        if (fs.forms.isEmpty()) {
            body.addView(para(if (fs.others.isNotEmpty()) "This library gives its cards through Libby's own sign-up, which this reader does not offer. " +
                "Get a card in Libby, then add it here with its number." else "Libby did not offer a way to sign in to this library."))
            message?.let { body.addView(para(it, bold = true)) }
            if (!again) body.addView(button("Choose another library", filled = false) { library = null; forms = null; message = null; rebuilt() })
            return
        }
        body.addView(para("Which library gave you your card?"))
        message?.let { body.addView(para(it, bold = true)) }
        for (x in fs.forms) {
            body.addView(row(x.name, if (x.external) "Signs in on its own page" else "") { form = x; message = null; rebuilt() })
            body.addView(Design.rowRule(this))
        }
    }

    /** The card: its number and PIN (or the library's own page), Sign in, and what happens to them. */
    private fun cardStep(lib: LibraryHit, f: SignInForm) {
        // a member of a shared library by its own name, and what it is part of; a library with one way in by the name it was found by
        val member = (forms?.forms?.size ?: 0) > 1
        body.addView(heading(if (member) f.name else lib.name))
        if (member && !f.name.equals(lib.name, ignoreCase = true)) body.addView(para("Part of ${lib.name}.").apply { setPadding(paddingLeft, 0, paddingRight, paddingBottom) })
        if (f.external) {
            body.addView(para("${if (member) f.name else lib.name} signs its readers in on its own page. It opens here; once you have signed in there, the card is added."))
            message?.let { body.addView(para(it, bold = true)) }
            body.addView(button(if (busy) "Signing in..." else "Continue to sign in", filled = true) { if (!busy) openWeb(LibbyApi.libraryPage(lib.websiteId, f.ils), check = false) })
        } else {
            body.addView(label(f.userLabel))
            userField.hint = ""
            body.addView(padded(userBox))
            if (f.userHint.isNotEmpty()) body.addView(small(f.userHint))
            val pin = f.pinLabel
            if (pin != null) {
                body.addView(label(pin))
                pinField.hint = ""
                body.addView(padded(pinBox))
                if (f.pinHelp.isNotEmpty()) body.addView(small("Forgot it? The library can help: " + Uri.parse(f.pinHelp).host.orEmpty().removePrefix("www.")).apply {
                    isClickable = true; paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                    setOnClickListener { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(f.pinHelp))) } catch (_: Exception) { PanelClean.toast(this@LibbySignInActivity, "No browser to open it in") } }
                })
                userField.imeOptions = EditorInfo.IME_ACTION_NEXT
            } else userField.imeOptions = EditorInfo.IME_ACTION_DONE
            userField.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { signIn(null); true } else false }
            message?.let { body.addView(para(it, bold = true)) }
            body.addView(button(if (busy) "Signing in..." else "Sign in", filled = true) { signIn(null) })
        }
        if (!again && ((forms?.forms?.size ?: 0) > 1)) body.addView(button("Choose another library", filled = false) { form = null; message = null; rebuilt() })
        body.addView(Design.sheetNote(this, "The card " + (if (f.pinLabel != null) "number and PIN go" else "goes") + " straight to Libby, which checks " +
            (if (f.pinLabel != null) "them" else "it") + " with the library, as Libby's own app does. The card then joins your Libby account, on every device where you use it. This reader never keeps a PIN."))
    }

    // ------------------------------------------------------------------ talking to Libby

    private fun find() {
        val q = searchField.text.toString().trim()
        if (q.isEmpty()) { message = "Type a library's name, a city or a ZIP code first."; rebuilt(); return }
        if (paused()) return
        hideKeyboard()
        work { val found = api.findLibraries(q); { hits = found; searched = q; message = null } }
    }

    private fun choose(h: LibraryHit) { library = h; forms = null; form = null; message = null; loadForms() }

    private fun loadForms() {
        val lib = library ?: return
        if (paused()) { rebuilt(); return }
        work {
            val s = session ?: api.beginSignIn().also { session = it }
            val fs = api.signInForms(s, lib.websiteId);
            {
                forms = fs
                form = fs.forms.firstOrNull { againIls.isNotBlank() && it.ils == againIls } ?: fs.forms.singleOrNull()
                message = null
            }
        }
    }

    /** Sign the card in with what is typed, and Libby's check's answer when it asked for one ([captcha]). */
    private fun signIn(captcha: String?) {
        val s = session; val fs = forms; val f = form
        if (s == null || fs == null || f == null || busy) return
        val user = userField.text.toString().trim()
        val pin = pinField.text.toString()
        if (user.isEmpty()) { message = "Type the ${f.userLabel.lowercase().replace("pin", "PIN")} first."; rebuilt(); return }
        if (f.pinLabel != null && pin.isEmpty()) { message = "Type the ${f.pinLabel.let { if (it == "PIN") it else it.lowercase().replace("pin", "PIN") }} too."; rebuilt(); return }
        if (paused()) return
        hideKeyboard()
        work(onCheck = { key -> openWeb(LibbyApi.checkPage(key), check = true) }) {
            val added = api.signIn(s, fs, f, user, pin, captcha);
            { done(added) }
        }
    }

    private fun done(added: LibbyApi.Added) {
        pinField.setText("")
        val name = added.card?.name ?: library?.name ?: "The library"
        PanelClean.toast(this, if (again) "$name is signed in again." else "$name added. Its loans and holds are " + LibbyAccountActivity.whereShown(store) + ".", long = !store.enabled)
        setResult(RESULT_OK)
        finish()
    }

    /**
     * On the worker: [job], whose answer is applied on the main thread, then the screen rebuilt once. Libby asking for
     * its check first goes to [onCheck] with the check's key; any other failure becomes the screen's message.
     */
    private fun work(onCheck: ((String) -> Unit)? = null, job: () -> (() -> Unit)) {
        if (busy) return
        busy = true; message = null; build()
        val g = gen
        worker.execute {
            val apply: () -> Unit = try { job() } catch (e: LibbyApi.CaptchaNeeded) {
                val key = e.key;
                { if (onCheck != null && key.isNotBlank()) onCheck(key) else message = "Libby wants to check that a person is signing in, and did not say how. Try again in a minute." }
            } catch (e: Exception) {
                val msg = (e as? LibbyApi.LibbyError)?.message ?: "No connection to Libby. Check Wi-Fi and try again.";
                { message = msg }
            }
            runOnUiThread {
                if (isDestroyed || g != gen) return@runOnUiThread
                busy = false
                apply()
                if (!isFinishing) rebuilt()
            }
        }
    }
    private var gen = 0

    private fun paused(): Boolean {
        if (LibbyPlugin.now() >= store.slowUntil) return false
        message = "Libby asked for a pause. Try after " + android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(store.slowUntil)) + "."
        rebuilt()
        return true
    }

    // ------------------------------------------------------------------ pages that are not this reader's

    /**
     * Libby's check ([check]) or the library's own sign-in page, shown for the person to use. Only https pages load; the
     * address Libby sends them back to is stopped at, never loaded ([back]).
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun openWeb(url: String, check: Boolean) {
        hideKeyboard()
        val w = WebView(this).apply {
            settings.javaScriptEnabled = true           // Libby's check and the libraries' sign-in pages are scripts
            settings.domStorageEnabled = true
            settings.allowFileAccess = false; settings.allowContentAccess = false
            settings.setSupportMultipleWindows(false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    val u = request.url.toString()
                    if (LibbyApi.isSignInReturn(u)) { back(request.url); return true }
                    return !u.startsWith("https://")
                }
                override fun onPageStarted(view: WebView, u: String, favicon: android.graphics.Bitmap?) {
                    if (LibbyApi.isSignInReturn(u)) { view.stopLoading(); back(Uri.parse(u)) }
                }
            }
        }
        // a library's sign-in may go through another site (its card system's) and come back: its cookies are its own
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        web = w; webIsCheck = check
        rebuilt()
        w.loadUrl(url)
    }

    /** Libby sent the person back: the check's answer, or the library sign-in's continuation, goes on to Libby. */
    private fun back(u: Uri) {
        if (web == null) return
        val check = webIsCheck
        closeWeb(null)
        if (check) {
            val token = u.getQueryParameter("captcha").orEmpty()
            if (token.isBlank()) { message = "Libby's check did not finish. Try again."; rebuilt(); return }
            signIn(token)
        } else {
            val cont = u.getQueryParameter("continuation").orEmpty()
            val s = session
            if (cont.isBlank() || s == null) { message = "The library's sign-in did not finish. Try again."; rebuilt(); return }
            work { val added = api.completeExternal(s, cont); { done(added) } }
        }
    }

    private fun closeWeb(msg: String?) {
        val w = web ?: return
        web = null
        w.stopLoading(); (w.parent as? ViewGroup)?.removeView(w); w.destroy()
        if (msg != null) message = msg
        rebuilt()
    }

    // ------------------------------------------------------------------ pieces

    private fun hideKeyboard() {
        val v = currentFocus ?: return
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun heading(s: String) = Design.text(this, s, 19f, 600).apply {
        setPadding(Design.dp(context, 20f), Design.dp(context, 24f), Design.dp(context, 20f), Design.dp(context, 4f)); setLineSpacing(0f, 1.15f)
    }

    private fun para(s: String, bold: Boolean = false) = Design.text(this, s, 14.5f, if (bold) 500 else 400, Design.INK).apply {
        setPadding(Design.dp(context, 20f), Design.dp(context, 8f), Design.dp(context, 20f), Design.dp(context, 4f)); setLineSpacing(0f, 1.4f)
    }

    private fun label(s: String) = Design.text(this, s, 13.5f, 600).apply {
        setPadding(Design.dp(context, 20f), Design.dp(context, 18f), Design.dp(context, 20f), Design.dp(context, 8f))
    }

    private fun small(s: String) = Design.text(this, s, 12.5f, 400, Design.SECONDARY).apply {
        setPadding(Design.dp(context, 22f), Design.dp(context, 6f), Design.dp(context, 20f), 0); setLineSpacing(0f, 1.3f)
    }

    private fun padded(v: View): View = LinearLayout(this).apply {
        setPadding(Design.dp(context, 20f), 0, Design.dp(context, 20f), 0)
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 48f)))
    }

    private fun button(label: String, filled: Boolean, onClick: () -> Unit): View = LinearLayout(this).apply {
        setPadding(Design.dp(context, 20f), Design.dp(context, 16f), Design.dp(context, 20f), 0)
        addView(Design.pillButton(this@LibbySignInActivity, label, null, filled) { if (!busy) onClick() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(context, 50f))
            if (!filled) background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Design.dpf(context, Design.BOX_RADIUS_DP); setColor(Design.PAPER); setStroke(Design.dp(context, 1.5f), Design.INK) }
            alpha = if (busy) 0.5f else 1f
        })
    }

    /** A library or a member library to choose: its name, a line under it, a chevron. */
    private fun row(title: String, line: String, onTap: () -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(Design.dp(context, 20f), Design.dp(context, 12f), Design.dp(context, 20f), Design.dp(context, 12f))
        minimumHeight = Design.dp(context, 56f)
        isClickable = true; contentDescription = title
        setOnClickListener { if (!busy) onTap() }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Design.text(context, title, 15.5f, 500).apply { setLineSpacing(0f, 1.15f) })
            if (line.isNotEmpty()) addView(Design.text(context, line, 13f, 400, Design.SECONDARY).apply { setPadding(0, Design.dp(context, 4f), 0, 0) })
        })
        addView(ImageView(context).apply {
            setImageDrawable(Design.IconDrawable(Design.Icon.CHEVRON_RIGHT, Design.dp(context, 18f), Design.INK))
            layoutParams = LinearLayout.LayoutParams(Design.dp(context, 18f), Design.dp(context, 18f)).apply { leftMargin = Design.dp(context, 8f) }
        })
    }

    companion object {
        /** Intent extras for Sign in again: the card's library (website id and name), its card system, its number. */
        const val EXTRA_WEBSITE = "websiteId"
        const val EXTRA_LIBRARY = "library"
        const val EXTRA_ILS = "ils"
        const val EXTRA_USER = "user"
    }
}
