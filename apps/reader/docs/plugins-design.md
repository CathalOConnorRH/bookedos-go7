# Plugins in BookedReader (design, 2026-09-23)

The owner: "We want the BookedReader app to be able to handle plugins. The first: libby-dashboard.koplugin (review it
for inspiration, not a copy). Make it work so it can browse or search your library catalog and place new holds.
Plugins get a settings section, a tab in the library, and a preview on the home if a book is downloaded from it."

Research: docs/plugin-research-plugin.md (the koplugin), docs/plugin-research-api.md (Libby and OverDrive calls),
docs/plugin-research-app.md (where things plug in). The koplugin has no licence (all rights reserved) and does NOT
search or place holds; those come from the public catalog API (thunder) and the account API (sentry) as other open
clients document them. Nothing here is copied from any of them.

## What a plugin is
Compiled-in Kotlin behind `plugin/ReaderPlugin` (no code is ever downloaded or loaded at run time; KOReader plugins
are Lua and cannot run here). `Plugins.all` lists them. Each has an id, a name, its own private settings file
(`plugin_<id>`, excluded from backups: it holds account tokens), and:
- a Settings section (enable switch, account, options),
- a tab on the shelf (next to "Books") while enabled,
- books it downloads, recorded in the `plugin_books` table (book id, plugin id, reference, loan end), shown on the
  home as a "From <plugin>" row of covers.
Off by default. Nothing touches the network until its tab or its settings are opened.

## Libby
- Account: the reader shows an 8-digit setup code (Libby's current direction); the owner types it on his phone in
  Libby, Menu, Copy To Another Device. The code lasts about a minute; no live countdown (e-ink), a "valid until"
  time and a Check button. Then clone, re-mint, sync. Identity is a ~7 day JWT, re-minted when under 2 days are
  left and once on a 403 missing_chip. Unlink removes it locally.
- Tab: loans (due date; Download for DRM-free EPUB/PDF, Open once downloaded, otherwise "Read in Libby"), holds
  (place in line, estimated wait, Ready to borrow), and search results from the shelf's search field (searched on
  the keyboard's search key, not per keystroke) for one library card at a time, with availability and one action
  each: Borrow, Place hold, On hold, Borrowed.
- Actions change the owner's real account: every one is a deliberate tap in a title's dialog; Return and Cancel hold
  ask again. Nothing runs by itself; tests never call Libby.
- DRM: nearly all in-copyright library ebooks are Adobe ADEPT (or Kindle, or read in the browser). The reader opens
  no DRM and will not break it (that is circumvention). Only "ebook-epub-open" and "ebook-pdf-open" are downloaded;
  everything else offers Read in Libby. A search option narrows results to titles this reader can download.
- Politeness: one request at a time, sync on open, after an action and on Refresh; stop on 403 "whoa" and say so.
- Offline (2026-10-02: Libby lets a book be downloaded and read without Wi-Fi): a protected loan read in
  Libby's own reader gets a "Download for offline" switch, on the loan's dialog and in More on the reading screen.
  Libby's reader has no download command of its own here; its copy is the web engine's cache of the parts it
  fetches (sent cacheable for a day). On, the skin has the reader fetch every part with its own fetch (B.offline,
  111 parts of Life of Pi in about 2.5 minutes the first time, seconds after) and the app records the choice,
  whether the fetch went through, and the pass's address the page was fetched at (LibbyStore.Offline). The cache,
  cleared at every close since 2026-09-23, stays while a loan is wanted offline. With no connection a kept loan is
  loaded at that address in the mode that serves the cache even when expired, nothing asked of Libby's servers
  (OfflineOpen); one not kept says how to keep it. The record goes with the loan. The reader alone decodes its
  parts, as it always did, and its own expiry check stands; nothing of the book passes through the app.
- One page across the screen in landscape too (2026-10-02): the skin sets Libby's own page-spread setting to one
  page (its layout manager's spread(false)), so a turned reader shows one wide page as local books do.
- Terms: OverDrive's terms bar unofficial clients; the account could be suspended and the API can change. Personal
  use of the owner's own card at human pace; he is told this.

## Code
- plugin/ReaderPlugin.kt, plugin/Plugins.kt, plugin/PluginPrefs.kt
- plugin/libby/Http.kt (interface + HttpURLConnection, https only), LibbyApi.kt (calls), LibbyModels.kt (parsing),
  LibbyStore.kt (identity, cards, last sync), LibbyPlugin.kt (settings rows, tab), LibbyAccountActivity.kt (linking)
- data/Db.kt v6: plugin_books table; deleteBook clears it
- ui/LibraryActivity.kt: tab strip, plugin tab body, "From <plugin>" row, search on IME action on plugin tabs
- ui/SettingsActivity.kt: a section per plugin
- res/xml backup rules excluding the plugin settings files

## Since 2026-09-24 afternoon: no tabs

The owner: "There is no more tabs." A plugin no longer has a tab on the shelf, and nothing has a "From <plugin>" row:
- The shelf is one list of every book there is to read here, whatever brought it, each line starting with its source
  (Local, Libby, Web Catalog), and the plugin's own titles that are not books in the library yet (Libby's loans read in
  its reader, and its holds, in their own section). A source filter narrows it (ui/ShelfItems.kt, ui/LibraryActivity.kt).
- A plugin's page (Libby's search, Browse, filter, loans, holds, libraries) is a screen of its own, opened from Add books
  (plugin/libby/LibbyActivity.kt hosts LibbyTab). On the shelf the same code runs without drawing (LibbyTab(onShelf = true))
  for what the plugin's titles do there (Read, Renew, Return, Borrow, Cancel hold) and for its quiet refresh.
- "Show Libby on the shelf" (Settings) is whether Libby's loans and holds are on the shelf; Add books offers Libby either way.
- Every Libby loan reads the same way (Read); nothing says DRM (2026-09-24).
