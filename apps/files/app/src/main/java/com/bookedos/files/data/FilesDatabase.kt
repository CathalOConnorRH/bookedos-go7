// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.files.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.bookedos.files.core.Clash
import com.bookedos.files.core.JobKind
import com.bookedos.files.core.JobRecord
import com.bookedos.files.core.JobState
import com.bookedos.files.core.JournalStore
import com.bookedos.files.core.StepKind
import com.bookedos.files.core.StepRecord
import com.bookedos.files.core.StepStage
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The app's one database: the operation journal (the core's JournalStore), recents and bookmarks. Synchronous FULL
 * so every journal write is on disk when the call returns, which is what recovery after a power cut relies on.
 * Excluded from backup and device transfer (res/xml/data_extraction_rules.xml, plan R7).
 */
class FilesDatabase(ctx: Context) : SQLiteOpenHelper(ctx, NAME, null, 1), JournalStore {

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
        db.execSQL("PRAGMA synchronous=FULL")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE jobs(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, state TEXT NOT NULL, title TEXT NOT NULL,
            sources TEXT NOT NULL, dest TEXT, clash TEXT NOT NULL, created INTEGER NOT NULL, message TEXT, total INTEGER NOT NULL,
            recovered INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE steps(job INTEGER NOT NULL, idx INTEGER NOT NULL, kind TEXT NOT NULL, src TEXT, dest TEXT, temp TEXT,
            size INTEGER NOT NULL, src_mod INTEGER NOT NULL, hash TEXT, dest_mod INTEGER NOT NULL, stage TEXT NOT NULL, error TEXT,
            link INTEGER NOT NULL, extra TEXT, PRIMARY KEY(job, idx))""")
        db.execSQL("CREATE TABLE recents(ref TEXT PRIMARY KEY, name TEXT NOT NULL, opened INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE bookmarks(ref TEXT PRIMARY KEY, name TEXT NOT NULL, added INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    // ------------------------------------------------------------------ journal

    private fun enc(l: List<String>) = l.joinToString("\n") { URLEncoder.encode(it, Charsets.UTF_8) }
    private fun dec(s: String) = if (s.isEmpty()) emptyList() else s.split("\n").map { URLDecoder.decode(it, Charsets.UTF_8) }

    private fun jobValues(j: JobRecord) = ContentValues().apply {
        put("kind", j.kind.name); put("state", j.state.name); put("title", j.title); put("sources", enc(j.sources)); put("dest", j.destDir)
        put("clash", j.clash.name); put("created", j.created); put("message", j.message); put("total", j.totalBytes); put("recovered", if (j.recovered) 1 else 0)
    }

    private fun stepValues(s: StepRecord) = ContentValues().apply {
        put("job", s.jobId); put("idx", s.index); put("kind", s.kind.name); put("src", s.src); put("dest", s.dest); put("temp", s.temp)
        put("size", s.size); put("src_mod", s.srcModified); put("hash", s.hash); put("dest_mod", s.destModified); put("stage", s.stage.name)
        put("error", s.error); put("link", s.link); put("extra", s.extra)
    }

    private fun job(c: Cursor) = JobRecord(c.getLong(0), JobKind.valueOf(c.getString(1)), JobState.valueOf(c.getString(2)), c.getString(3),
        dec(c.getString(4)), c.getString(5), Clash.valueOf(c.getString(6)), c.getLong(7), c.getString(8), c.getLong(9), c.getInt(10) != 0)

    private fun step(c: Cursor) = StepRecord(c.getLong(0), c.getInt(1), StepKind.valueOf(c.getString(2)), c.getString(3), c.getString(4),
        c.getString(5), c.getLong(6), c.getLong(7), c.getString(8), c.getLong(9), StepStage.valueOf(c.getString(10)), c.getString(11),
        c.getInt(12), c.getString(13))

    private val JOB_COLS = "id, kind, state, title, sources, dest, clash, created, message, total, recovered"
    private val STEP_COLS = "job, idx, kind, src, dest, temp, size, src_mod, hash, dest_mod, stage, error, link, extra"

    @Synchronized override fun insertJob(job: JobRecord, steps: List<StepRecord>): Long {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val id = db.insertOrThrow("jobs", null, jobValues(job))
            for (s in steps) db.insertOrThrow("steps", null, stepValues(s.copy(jobId = id)))
            db.setTransactionSuccessful()
            return id
        } finally { db.endTransaction() }
    }

    @Synchronized override fun putJob(job: JobRecord) { writableDatabase.update("jobs", jobValues(job), "id=?", arrayOf(job.id.toString())) }

    @Synchronized override fun putStep(step: StepRecord) {
        writableDatabase.update("steps", stepValues(step), "job=? AND idx=?", arrayOf(step.jobId.toString(), step.index.toString()))
    }

    @Synchronized override fun job(id: Long): JobRecord? =
        readableDatabase.rawQuery("SELECT $JOB_COLS FROM jobs WHERE id=?", arrayOf(id.toString())).use { if (it.moveToFirst()) job(it) else null }

    @Synchronized override fun steps(jobId: Long): List<StepRecord> =
        readableDatabase.rawQuery("SELECT $STEP_COLS FROM steps WHERE job=? ORDER BY idx", arrayOf(jobId.toString())).use { c ->
            val out = ArrayList<StepRecord>(c.count); while (c.moveToNext()) out += step(c); out
        }

    @Synchronized override fun jobs(): List<JobRecord> =
        readableDatabase.rawQuery("SELECT $JOB_COLS FROM jobs ORDER BY id DESC", null).use { c -> val out = ArrayList<JobRecord>(); while (c.moveToNext()) out += job(c); out }

    @Synchronized override fun deleteJob(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try { db.delete("steps", "job=?", arrayOf(id.toString())); db.delete("jobs", "id=?", arrayOf(id.toString())); db.setTransactionSuccessful() }
        finally { db.endTransaction() }
    }

    /** Closed jobs older than the newest 50 are forgotten. */
    @Synchronized fun prune() {
        val closed = jobs().filter { it.state == JobState.CLOSED }
        closed.drop(50).forEach { deleteJob(it.id) }
    }

    // ------------------------------------------------------------------ recents and bookmarks

    data class Saved(val ref: String, val name: String, val time: Long)

    @Synchronized fun addRecent(ref: String, name: String) {
        val db = writableDatabase
        db.insertWithOnConflict("recents", null, ContentValues().apply { put("ref", ref); put("name", name); put("opened", System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_REPLACE)
        db.execSQL("DELETE FROM recents WHERE ref NOT IN (SELECT ref FROM recents ORDER BY opened DESC LIMIT 100)")
    }

    @Synchronized fun recents(): List<Saved> = list("SELECT ref, name, opened FROM recents ORDER BY opened DESC")
    @Synchronized fun removeRecent(ref: String) { writableDatabase.delete("recents", "ref=?", arrayOf(ref)) }
    @Synchronized fun clearRecents() { writableDatabase.delete("recents", null, null) }

    @Synchronized fun bookmarks(): List<Saved> = list("SELECT ref, name, added FROM bookmarks ORDER BY name COLLATE NOCASE")
    @Synchronized fun isBookmarked(ref: String): Boolean = readableDatabase.rawQuery("SELECT 1 FROM bookmarks WHERE ref=?", arrayOf(ref)).use { it.moveToFirst() }
    @Synchronized fun setBookmark(ref: String, name: String, on: Boolean) {
        if (on) writableDatabase.insertWithOnConflict("bookmarks", null, ContentValues().apply { put("ref", ref); put("name", name); put("added", System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_REPLACE)
        else writableDatabase.delete("bookmarks", "ref=?", arrayOf(ref))
    }

    private fun list(sql: String): List<Saved> = readableDatabase.rawQuery(sql, null).use { c ->
        val out = ArrayList<Saved>(); while (c.moveToNext()) out += Saved(c.getString(0), c.getString(1), c.getLong(2)); out
    }

    companion object { const val NAME = "files.db" }
}
