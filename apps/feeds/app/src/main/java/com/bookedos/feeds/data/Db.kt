// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Feeds' database (the Feeds design, finding 5):
 * - identity is namespaced: a feed belongs to an account (UNIQUE account, url), an article to a feed (UNIQUE feed, guid),
 *   so the same guid in two feeds is two articles;
 * - one refresh at a time: the `meta` row `refresh` holds its owner and start, taken and released in transactions;
 * - each feed's ingest is one transaction (articles, their search rows, the feed's fetch state);
 * - read and star changes carry `state_at` (local change time) and `state_dirty` (not yet acknowledged by a service), so a
 *   later sync keeps the newer side;
 * - webpage text and pictures live in their own tables with sizes, for the cache budget and eviction (Store.evict).
 * The Saved list (Save to Feeds) is an ordinary feed of kind "saved" in the local account.
 */
class Db private constructor(ctx: Context, name: String?) : SQLiteOpenHelper(ctx, name, null, VERSION) {

    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE accounts(id INTEGER PRIMARY KEY, kind TEXT NOT NULL, name TEXT NOT NULL, server TEXT NOT NULL DEFAULT '',
            user TEXT NOT NULL DEFAULT '', created INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE folders(id INTEGER PRIMARY KEY, account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
            name TEXT NOT NULL, position INTEGER NOT NULL DEFAULT 0, UNIQUE(account_id, name))""")
        db.execSQL("""CREATE TABLE feeds(id INTEGER PRIMARY KEY, account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
            kind TEXT NOT NULL DEFAULT 'feed', url TEXT NOT NULL, title TEXT NOT NULL DEFAULT '', custom_title TEXT NOT NULL DEFAULT '',
            site_url TEXT NOT NULL DEFAULT '', icon_url TEXT NOT NULL DEFAULT '',
            folder_id INTEGER REFERENCES folders(id) ON DELETE SET NULL,
            display TEXT NOT NULL DEFAULT 'auto', layout TEXT NOT NULL DEFAULT '', muted TEXT NOT NULL DEFAULT '',
            etag TEXT NOT NULL DEFAULT '', last_modified TEXT NOT NULL DEFAULT '',
            last_fetch INTEGER NOT NULL DEFAULT 0, last_ok INTEGER NOT NULL DEFAULT 0, error TEXT NOT NULL DEFAULT '',
            fails INTEGER NOT NULL DEFAULT 0, next_fetch INTEGER NOT NULL DEFAULT 0, summary_only INTEGER NOT NULL DEFAULT 0,
            added INTEGER NOT NULL, remote_id TEXT NOT NULL DEFAULT '', UNIQUE(account_id, url))""")
        db.execSQL("""CREATE TABLE articles(id INTEGER PRIMARY KEY, feed_id INTEGER NOT NULL REFERENCES feeds(id) ON DELETE CASCADE,
            guid TEXT NOT NULL, url TEXT NOT NULL DEFAULT '', external_url TEXT NOT NULL DEFAULT '', title TEXT NOT NULL DEFAULT '',
            author TEXT NOT NULL DEFAULT '', published INTEGER, updated INTEGER, ingested INTEGER NOT NULL, seq INTEGER NOT NULL,
            summary TEXT NOT NULL DEFAULT '', content TEXT NOT NULL DEFAULT '', image_url TEXT NOT NULL DEFAULT '',
            read INTEGER NOT NULL DEFAULT 0, starred INTEGER NOT NULL DEFAULT 0, read_at INTEGER, muted INTEGER NOT NULL DEFAULT 0,
            state_at INTEGER NOT NULL DEFAULT 0, state_dirty INTEGER NOT NULL DEFAULT 0, position INTEGER NOT NULL DEFAULT 0,
            remote_id TEXT NOT NULL DEFAULT '', UNIQUE(feed_id, guid))""")
        db.execSQL("CREATE INDEX articles_list ON articles(read, published)")
        db.execSQL("CREATE INDEX articles_feed ON articles(feed_id, published)")
        db.execSQL("CREATE INDEX articles_seq ON articles(seq)")
        db.execSQL("CREATE INDEX articles_remote ON articles(remote_id)")
        db.execSQL("""CREATE TABLE texts(article_id INTEGER PRIMARY KEY REFERENCES articles(id) ON DELETE CASCADE,
            html TEXT NOT NULL, usable INTEGER NOT NULL, lead_image TEXT NOT NULL DEFAULT '', fetched INTEGER NOT NULL, bytes INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE images(url TEXT PRIMARY KEY, file TEXT NOT NULL, bytes INTEGER NOT NULL, width INTEGER NOT NULL,
            height INTEGER NOT NULL, fetched INTEGER NOT NULL, used INTEGER NOT NULL)""")
        db.execSQL("CREATE TABLE image_refs(url TEXT NOT NULL, article_id INTEGER NOT NULL REFERENCES articles(id) ON DELETE CASCADE, PRIMARY KEY(url, article_id))")
        db.execSQL("CREATE VIRTUAL TABLE search USING fts4(title, author, body, tokenize=unicode61)")
        db.execSQL("""CREATE TABLE editions(id INTEGER PRIMARY KEY, target INTEGER NOT NULL, made INTEGER, boundary INTEGER NOT NULL,
            ready INTEGER NOT NULL DEFAULT 0, place INTEGER NOT NULL DEFAULT 0, UNIQUE(target))""")
        db.execSQL("""CREATE TABLE edition_items(edition_id INTEGER NOT NULL REFERENCES editions(id) ON DELETE CASCADE,
            article_id INTEGER NOT NULL REFERENCES articles(id) ON DELETE CASCADE, position INTEGER NOT NULL, section TEXT NOT NULL,
            PRIMARY KEY(edition_id, article_id))""")
        db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        searchTrigger(db)
        val now = System.currentTimeMillis()
        db.insert("accounts", null, ContentValues().apply { put("id", LOCAL); put("kind", "local"); put("name", "On this device"); put("created", now) })
        db.insert("feeds", null, ContentValues().apply {
            put("account_id", LOCAL); put("kind", "saved"); put("url", "feeds:saved"); put("title", "Saved"); put("display", "web"); put("added", now)
        })
    }

    /** Version 2: the ids a sync service gives its feeds and articles (sync/accounts), "" for the local account's. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE feeds ADD COLUMN remote_id TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE articles ADD COLUMN remote_id TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE INDEX articles_remote ON articles(remote_id)")
        }
        if (oldVersion < 3) {
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS search USING fts4(title, author, body, tokenize=unicode61)")
            db.execSQL("DELETE FROM search WHERE docid NOT IN (SELECT id FROM articles)"); searchTrigger(db)
        }
    }

    /** Version 3: an article's search row goes with it (article ids are reused after a delete; a stale row answered for
     *  the new article and blocked its own). */
    private fun searchTrigger(db: SQLiteDatabase) =
        db.execSQL("CREATE TRIGGER IF NOT EXISTS search_gone AFTER DELETE ON articles BEGIN DELETE FROM search WHERE docid = old.id; END")

    companion object {
        const val VERSION = 3
        const val LOCAL = 1L
        @Volatile private var shared: Db? = null
        fun get(ctx: Context): Db = shared ?: synchronized(this) { shared ?: Db(ctx.applicationContext, "feeds.db").also { shared = it } }
        /** tests: the next [get] opens the database again (each test has its own app and files) */
        fun resetForTest() { synchronized(this) { shared?.close(); shared = null } }
        /** an in-memory database, for tests */
        fun memory(ctx: Context): Db = Db(ctx, null)
    }
}

inline fun <T> SQLiteDatabase.tx(block: SQLiteDatabase.() -> T): T {
    beginTransaction()
    try { val r = block(); setTransactionSuccessful(); return r } finally { endTransaction() }
}

fun Cursor.str(c: String): String = getString(getColumnIndexOrThrow(c)) ?: ""
fun Cursor.long(c: String): Long = getLong(getColumnIndexOrThrow(c))
fun Cursor.longOrNull(c: String): Long? = getColumnIndexOrThrow(c).let { if (isNull(it)) null else getLong(it) }
fun Cursor.int(c: String): Int = getInt(getColumnIndexOrThrow(c))
inline fun <T> Cursor.all(row: (Cursor) -> T): List<T> = use { val out = ArrayList<T>(count); while (moveToNext()) out.add(row(this)); out }
