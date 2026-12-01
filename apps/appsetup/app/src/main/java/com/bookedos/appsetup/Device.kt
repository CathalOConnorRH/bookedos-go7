// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.appsetup

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.VersionedPackage
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import com.bookedos.appsetup.core.Catalog
import com.bookedos.appsetup.core.OnDevice
import com.bookedos.appsetup.core.Pkg
import com.bookedos.appsetup.core.Release
import com.bookedos.appsetup.core.sha256
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The package manager, the network and the disk, as this app uses them. Every function blocks: call off the main thread. */
object Device {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** What is installed of each package in the catalog, and whether it carries the pinned key (or one rotated from it). */
    fun state(ctx: Context): Map<String, OnDevice> {
        val pm = ctx.packageManager
        return Catalog.ALL.mapNotNull { p ->
            try {
                val info = pm.getPackageInfo(p.id, 0)
                p.id to OnDevice(info.longVersionCode, info.versionName ?: "", pm.hasSigningCertificate(p.id, hex(p.key), PackageManager.CERT_INPUT_SHA256))
            } catch (_: PackageManager.NameNotFoundException) { null }
        }.toMap()
    }

    /** True when Android records this app as the one that installed [id] last (the evidence used after a crash). */
    fun installedByUs(ctx: Context, id: String): Boolean =
        try { ctx.packageManager.getInstallSourceInfo(id).initiatingPackageName == ctx.packageName } catch (_: Exception) { false }

    /** Null when the network can reach the internet; otherwise what to do about it. */
    fun netProblem(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val n = cm.activeNetwork ?: return "Connect to Wi-Fi first, then try again."
        val c = cm.getNetworkCapabilities(n) ?: return "Connect to Wi-Fi first, then try again."
        if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL))
            return "This Wi-Fi needs you to sign in. Open Wi-Fi in Settings, sign in, then try again."
        if (!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            return "Wi-Fi is connected but not online. Check the network, then try again."
        return null
    }

    /** Null when [need] bytes fit with room to spare; otherwise how much to free. */
    fun spaceProblem(dir: File, need: Long): String? {
        dir.mkdirs()
        val free = StatFs(dir.path).availableBytes
        val want = need + need / 2 + 200_000_000L
        return if (free >= want) null else "Free up ${(want - free + 999_999) / 1_000_000} MB, then try again."
    }

    private fun open(url: String, method: String = "GET", from: Long = 0): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000; readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "BookedOS-AppSetup/1")
            if (from > 0) setRequestProperty("Range", "bytes=$from-")
        }

    fun fetch(url: String, limit: Int = 4_000_000): ByteArray {
        val c = open(url)
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { i ->
                val buf = ByteArray(32 * 1024)
                while (true) { val n = i.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > limit) throw IOException("too large") }
            }
            return out.toByteArray()
        } finally { c.disconnect() }
    }

    /** The file's size, 0 when the server does not say, null when it does not have the file. */
    fun size(url: String): Long? {
        val c = open(url, "HEAD")
        try { return if (c.responseCode == 200) maxOf(0, c.contentLengthLong) else null } finally { c.disconnect() }
    }

    /**
     * Downloads [url] into [dest], continuing a part file left by an earlier try. [progress] gets (bytes, total);
     * [stop] is asked between reads.
     */
    fun download(url: String, dest: File, progress: (Long, Long) -> Unit, stop: () -> Boolean) {
        val part = File(dest.path + ".part")
        var have = if (part.exists()) part.length() else 0
        val c = open(url, from = have)
        try {
            val code = c.responseCode
            if (code == 416) { part.renameTo(dest); return }            // the part file is already whole
            if (code != 200 && code != 206) throw IOException("HTTP $code")
            if (code == 200) have = 0                                     // the server sent it all again
            val total = if (code == 206) have + c.contentLengthLong else c.contentLengthLong
            java.io.FileOutputStream(part, have > 0).use { out ->
                c.inputStream.use { i ->
                    val buf = ByteArray(64 * 1024)
                    progress(have, total)
                    while (true) {
                        if (stop()) throw StoppedException()
                        val n = i.read(buf); if (n < 0) break
                        out.write(buf, 0, n); have += n
                        progress(have, total)
                    }
                    out.fd.sync()
                }
            }
            if (total > 0 && have != total) throw IOException("the download ended early")
            if (!part.renameTo(dest)) throw IOException("could not keep the download")
        } finally { c.disconnect() }
    }

    /**
     * Downloads a file of known [size] in [parts] byte ranges at once, each continuing its own part file, then joins
     * them into [dest]. microG's server holds each connection to about 2.3 MB/s (measured 2026-11-16 on the owner's
     * network); four connections reached about 8 MB/s. If the server does not honour a range, it falls back to one
     * connection ([download]).
     */
    fun downloadParallel(url: String, dest: File, size: Long, progress: (Long, Long) -> Unit, stop: () -> Boolean, parts: Int = 4) {
        if (size < 8_000_000) return download(url, dest, progress, stop)
        File(dest.path + ".part").delete()       // a single-connection part from an older run
        val step = (size + parts - 1) / parts
        val ranges = (0 until parts).map { i -> (i * step) to minOf(size, (i + 1) * step) - 1 }
        val files = ranges.indices.map { File("${dest.path}.part$it") }
        val have = java.util.concurrent.atomic.AtomicLongArray(parts).also { a -> files.forEachIndexed { i, f -> a.set(i, if (f.exists()) f.length() else 0) } }
        fun total() = (0 until parts).sumOf { have.get(it) }
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Exception>()
        val noRanges = java.util.concurrent.atomic.AtomicBoolean(false)
        val lock = Any()
        progress(total(), size)
        val threads = ranges.mapIndexed { i, (from, to) ->
            Thread({
                try {
                    val want = to - from + 1
                    if (have.get(i) > want) { files[i].delete(); have.set(i, 0) }
                    if (have.get(i) == want) return@Thread
                    val c = open(url).apply { setRequestProperty("Range", "bytes=${from + have.get(i)}-$to") }
                    try {
                        if (c.responseCode == 200) { noRanges.set(true); return@Thread }
                        if (c.responseCode != 206) throw IOException("HTTP ${c.responseCode}")
                        java.io.FileOutputStream(files[i], true).use { out ->
                            c.inputStream.use { inp ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    if (stop() || errors.isNotEmpty() || noRanges.get()) return@Thread
                                    val n = inp.read(buf); if (n < 0) break
                                    out.write(buf, 0, n); have.addAndGet(i, n.toLong())
                                    synchronized(lock) { progress(total(), size) }
                                }
                                out.fd.sync()
                            }
                        }
                        if (have.get(i) != want) throw IOException("the download ended early")
                    } finally { c.disconnect() }
                } catch (e: Exception) { errors += e }
            }, "appsetup-part$i").apply { isDaemon = true; start() }
        }
        threads.forEach { it.join() }
        if (stop()) throw StoppedException()
        if (noRanges.get()) { files.forEach { it.delete() }; return download(url, dest, progress, stop) }
        errors.peek()?.let { throw it }
        // all parts whole: joined into one file, then renamed into place
        val joined = File(dest.path + ".joined")
        java.io.FileOutputStream(joined).use { out -> files.forEach { f -> f.inputStream().use { it.copyTo(out, 256 * 1024) } }; out.fd.sync() }
        if (joined.length() != size) { joined.delete(); files.forEach { it.delete() }; throw IOException("the parts did not add up") }
        if (!joined.renameTo(dest)) throw IOException("could not keep the download")
        files.forEach { it.delete() }
    }

    class StoppedException : Exception("stopped")

    /** Null when [f] is exactly [r]: the published hash when there is one, then the package, version and key. */
    fun verify(ctx: Context, f: File, r: Release): String? {
        if (r.sha256 != null && (f.length() != r.size || sha256(f) != r.sha256)) return "the file did not match its publisher's list"
        val info = ctx.packageManager.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return "the file is not an app"
        if (info.packageName != r.pkg.id) return "the file is a different app"
        if (info.longVersionCode != r.versionCode) return "the file is a different version"
        val si = info.signingInfo ?: return "the app is not signed"
        val certs = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        if (certs.none { sha256(it.toByteArray()) == r.pkg.key }) return "the app is not signed by its publisher"
        return null
    }

    private const val ACTION = "com.bookedos.appsetup.SESSION_RESULT"

    /** Runs one package installer call and waits for its answer; asks the person only if Android requires it. */
    private fun session(ctx: Context, start: (android.content.IntentSender) -> Unit): String? {
        val latch = CountDownLatch(1)
        var error: String? = "no answer from the package installer"
        val token = System.nanoTime().toString()
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getStringExtra("token") != token) return
                when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        @Suppress("DEPRECATION") (i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let {
                            c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                    PackageInstaller.STATUS_SUCCESS -> { error = null; latch.countDown() }
                    else -> { error = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $s"; latch.countDown() }
                }
            }
        }
        ctx.registerReceiver(r, IntentFilter(ACTION), Context.RECEIVER_NOT_EXPORTED)
        try {
            val pi = PendingIntent.getBroadcast(ctx, token.hashCode(), Intent(ACTION).setPackage(ctx.packageName).putExtra("token", token),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            start(pi.intentSender)
            if (!latch.await(15, TimeUnit.MINUTES)) return "the package installer did not answer"
            return error
        } finally { ctx.unregisterReceiver(r) }
    }

    /** Installs [f] as an ordinary app (no update ownership asked for: the stores may update it later). */
    fun install(ctx: Context, f: File, p: Pkg): String? = session(ctx) { sender ->
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(p.id)
            setSize(f.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        try {
            pi.openSession(id).use { s ->
                s.openWrite("base.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                s.commit(sender)
            }
        } catch (e: Exception) {
            // a session that was never committed keeps its staged copy until abandoned
            runCatching { pi.abandonSession(id) }
            throw e
        }
    }

    /** Abandons this app's sessions left uncommitted by a run that died (each holds a staged copy of an APK). */
    fun abandonStale(ctx: Context) {
        val pi = ctx.packageManager.packageInstaller
        for (s in pi.mySessions) if (!s.isCommitted) runCatching { pi.abandonSession(s.sessionId) }
    }

    fun uninstall(ctx: Context, p: Pkg): String? = session(ctx) { sender ->
        ctx.packageManager.packageInstaller.uninstall(VersionedPackage(p.id, PackageManager.VERSION_CODE_HIGHEST), sender)
    }
}
