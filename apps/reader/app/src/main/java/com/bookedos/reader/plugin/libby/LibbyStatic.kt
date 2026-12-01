// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.plugin.libby

import android.content.Context
import android.util.Log
import android.webkit.WebResourceResponse
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Libby's reader's own program files (its scripts and stylesheets at bflat.read.libbyapp.com/_d/bifocal-<version>/), kept
 * by the app for opening a downloaded book without a connection. Nothing of a book comes this way: these are the same
 * public files for every book and every reader.
 *
 * Why (2026-10-31: a downloaded Libby book would not open without Wi-Fi): each loan's reader runs at its own
 * address and asks for these files from there, and Libby answers them "Vary: Origin", so the web view's cache keeps one
 * copy, for the loan opened last. The other downloaded loan then found no copy it could use, and with no connection its
 * reader never started ("Libby's reader did not open this book", traced: theme.js ERR_INTERNET_DISCONNECTED with the
 * file in the cache under the other loan's address).
 *
 * Online, a file the page asks for and the app has not kept is fetched once beside the page's own fetch; offline, a kept
 * file is answered for whichever loan asks. Only the two newest versions are kept.
 */
object LibbyStatic {
    private const val TAG = "LibbyStatic"
    private const val HOST = "bflat.read.libbyapp.com"
    private val PATH = Regex("^/_d/(bifocal-[A-Za-z0-9.\\-]+)/[A-Za-z0-9._/\\-]+\\.(js|css)$")
    private val fetching = ConcurrentHashMap.newKeySet<String>()
    private val worker = Executors.newSingleThreadExecutor()

    /** The version folder and the file for [url], or null for anything that is not one of the reader's program files. */
    fun keyOf(url: android.net.Uri): Pair<String, String>? {
        if (url.scheme != "https" || url.host != HOST || url.query != null) return null
        val path = url.path ?: return null
        if (".." in path) return null
        val m = PATH.matchEntire(path) ?: return null
        return m.groupValues[1] to path.removePrefix("/_d/${m.groupValues[1]}/")
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "libby-reader")

    private fun file(ctx: Context, key: Pair<String, String>) = File(File(dir(ctx), key.first), key.second)

    /** Online: keeps a copy of [url] if it is one of the reader's files and not kept yet. The page's own fetch goes on. */
    fun keep(ctx: Context, url: android.net.Uri) {
        val key = keyOf(url) ?: return
        val f = file(ctx, key)
        if (f.isFile || !fetching.add(url.toString())) return
        val app = ctx.applicationContext
        worker.execute {
            try {
                val c = URL(url.toString()).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                try {
                    if (c.responseCode != 200) return@execute
                    f.parentFile?.mkdirs()
                    val tmp = File(f.path + ".part")
                    c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                    if (!tmp.renameTo(f)) tmp.delete()
                    prune(app, key.first)
                } finally { c.disconnect() }
            } catch (e: Exception) {
                Log.i(TAG, "not kept: ${key.second} (${e.javaClass.simpleName})")
            } finally { fetching.remove(url.toString()) }
        }
    }

    /** Offline: the kept copy of [url] for the page, answered as Libby answers it, or null. */
    fun answer(ctx: Context, url: android.net.Uri, origin: String?): WebResourceResponse? {
        val key = keyOf(url) ?: return null
        val f = file(ctx, key)
        if (!f.isFile) return null
        val type = if (key.second.endsWith(".css")) "text/css" else "application/javascript"
        val headers = HashMap<String, String>()
        if (origin.isNullOrBlank()) headers["Access-Control-Allow-Origin"] = "*"
        else { headers["Access-Control-Allow-Origin"] = origin; headers["Access-Control-Allow-Credentials"] = "true"; headers["Vary"] = "Origin" }
        return try { WebResourceResponse(type, "utf-8", 200, "OK", headers, f.inputStream()) } catch (_: Exception) { null }
    }

    /** The two newest versions stay ([kept] is the newest just written); older ones go. */
    private fun prune(ctx: Context, kept: String) {
        val versions = dir(ctx).listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() } ?: return
        versions.filter { it.name != kept }.drop(1).forEach { it.deleteRecursively() }
    }
}
