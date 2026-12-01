// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.adblock

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import com.bookedos.adblock.core.DnsPacket
import java.io.FileDescriptor
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The on-device DNS filter: the ESP32 AdBlocker app's away blocking (AwayVpnService), for this device on its own, with
 * no home blocker to hand lookups to. Only DNS enters the tunnel (one route, to a made-up DNS address); every other
 * packet takes the normal path. A blocked name gets the firmware's answer (A: 0.0.0.0, other types: empty); the rest
 * is asked of the network's own DNS servers, then 1.1.1.1 and 8.8.8.8.
 *
 * Not covered, and the app says so: Private DNS set to a named server (Android encrypts lookups to it and bypasses this
 * address: shown as Limited, never replaced with plain lookups), apps and browsers with their own encrypted DNS, and
 * DNS over TCP to the tunnel address (no TCP stack here; truncated answers are rare at MTU 1500).
 * Battery: the tunnel thread sleeps in poll until a lookup arrives; workers time out when idle.
 */
class FilterService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var stopWrite: FileDescriptor? = null
    private var pool: ThreadPoolExecutor? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private val writeLock = Any()
    @Volatile private var network: Network? = null
    @Volatile private var upstreams: List<InetAddress> = emptyList()
    @Volatile private var fetcher: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Blocker.init(this)
        if (intent?.action == ACTION_STOP) { shutdown(); stopSelf(); return START_NOT_STICKY }
        if (tun == null && !start()) { stopSelf(); return START_NOT_STICKY }
        Blocker.changed()
        return START_STICKY
    }

    private fun start(): Boolean {
        if (prepare(this) != null) { Blocker.wanted = false; Blocker.offWhy = "Android needs your OK first: turn it on again."; return false }
        val fd = try {
            Builder().setSession("Blocker").addAddress(TUN_ADDR, 32).addDnsServer(DNS_ADDR).addRoute(DNS_ADDR, 32)
                .addDisallowedApplication(packageName).allowFamily(OsConstants.AF_INET6).setBlocking(false).setMtu(1500)
                .setConfigureIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                .setMetered(false).establish()
        } catch (e: Exception) { Log.e(TAG, "establish failed", e); null }
        if (fd == null) { Blocker.wanted = false; Blocker.offWhy = "Android did not let the blocker start. Try again."; return false }
        tun = fd
        Blocker.running = true
        watchNetwork()
        // an empty list blocks nothing: fetch one now on whatever network there is (the daily job may wait for Wi-Fi)
        if (Blocker.downloadedSize == 0 && Blocker.chosenSources.isNotEmpty()) fetchUntilListed()
        pool = ThreadPoolExecutor(4, 16, 30, TimeUnit.SECONDS, ArrayBlockingQueue(128), ThreadPoolExecutor.DiscardPolicy()).apply { allowCoreThreadTimeOut(true) }
        val pipe = Os.pipe(); stopWrite = pipe[1]
        Thread({ readLoop(fd, pipe[0]) }, "dns-tun").apply { isDaemon = true; start() }
        Log.i(TAG, "filter on: ${Blocker.list.size} names")
        return true
    }

    /** Tracks the real networks only (never this tunnel) and uses the one the device would prefer. */
    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) = refresh(cm)
            // fires on every signal-strength change, so act only when the network's validity flips
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
                val ok = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (validated.put(n, ok) != ok) refresh(cm)
            }
            override fun onLinkPropertiesChanged(n: Network, lp: LinkProperties) = refresh(cm)
            override fun onLost(n: Network) { validated.remove(n); lostNets += n; refresh(cm) }
        }
        callback = cb; cm.registerNetworkCallback(req, cb)
    }

    private val validated = java.util.concurrent.ConcurrentHashMap<Network, Boolean>()
    private val lostNets = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Network, Boolean>())

    private fun refresh(cm: ConnectivityManager) {
        @Suppress("DEPRECATION") val best = cm.allNetworks.filter { it !in lostNets }.mapNotNull { n ->
            val c = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
            if (!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
            val wired = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            val ok = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            Pair(n, (if (ok) 2 else 0) + (if (wired) 1 else 0))
        }.maxByOrNull { it.second }?.first
        network = best
        val lp = best?.let { cm.getLinkProperties(it) }
        upstreams = lp?.dnsServers?.filter { it.hostAddress != DNS_ADDR } ?: emptyList()
        // strict Private DNS (a named server): Android encrypts lookups to that server and bypasses our DNS address.
        // Respect it (never send plain lookups instead); the page shows it as Limited.
        val named = if (lp?.isPrivateDnsActive == true) lp.privateDnsServerName else null
        if (named != Blocker.privateDns) { Blocker.privateDns = named; Blocker.changed() }
    }

    /** Any failure here ends with the tunnel closed, which hands the device back its normal DNS. */
    private fun readLoop(fd: ParcelFileDescriptor, stopRead: FileDescriptor) {
        val buf = ByteArray(32767)
        val polls = arrayOf(StructPollfd().apply { this.fd = fd.fileDescriptor; events = OsConstants.POLLIN.toShort() },
            StructPollfd().apply { this.fd = stopRead; events = OsConstants.POLLIN.toShort() })
        try {
            while (true) {
                try { Os.poll(polls, -1) } catch (e: ErrnoException) { if (e.errno == OsConstants.EINTR) continue else throw e }
                if (polls[1].revents.toInt() != 0) break
                if (polls[0].revents.toInt() and OsConstants.POLLIN == 0) continue
                val n = try { Os.read(fd.fileDescriptor, buf, 0, buf.size) } catch (e: ErrnoException) { if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) continue else throw e }
                if (n <= 0) continue
                val packet = buf.copyOf(n)
                val q = DnsPacket.parse(packet, n) ?: continue
                pool?.execute { runCatching { answer(fd, packet, q) }.onFailure { Log.w(TAG, "query failed: $it") } }
            }
        } catch (e: Exception) {
            Log.e(TAG, "tunnel ended", e)
            shutdown(); stopSelf()
        } finally { runCatching { Os.close(stopRead) } }
    }

    private fun answer(fd: ParcelFileDescriptor, p: ByteArray, q: DnsPacket.Query) {
        val query = p.copyOfRange(q.dnsOffset, q.dnsOffset + q.dnsLength)
        val reply = if (Blocker.pausedUntil > System.currentTimeMillis()) {
            ask(query) ?: DnsPacket.failReply(p, q)   // paused by you: unchecked until the pause ends (the page says so)
        } else if (Blocker.list.contains(q.name)) {
            Blocker.recordBlocked(q.name); DnsPacket.blockedReply(p, q)
        } else {
            Blocker.recordAllowed(q.name); ask(query) ?: DnsPacket.failReply(p, q)
        }
        val out = DnsPacket.wrap(q, reply)
        synchronized(writeLock) { Os.write(fd.fileDescriptor, out, 0, out.size) }
    }

    private fun ask(query: ByteArray): ByteArray? {
        for (s in upstreams + FALLBACK) try {
            DatagramSocket().use { sock ->
                protect(sock); network?.bindSocket(sock); sock.soTimeout = 2500
                sock.send(DatagramPacket(query, query.size, s, 53))
                val b = ByteArray(4096); val r = DatagramPacket(b, b.size); sock.receive(r)
                if (r.length >= 12 && b[0] == query[0] && b[1] == query[1]) return b.copyOf(r.length)
            }
        } catch (e: Exception) { Log.d(TAG, "upstream $s: $e") }
        return null
    }

    /** No list yet: fetch one now, again after 15 s, 30 s ... up to every 15 min, while the filter runs. */
    private fun fetchUntilListed() {
        if (fetcher?.isAlive == true) return
        fetcher = Thread({
            var wait = 15_000L
            while (tun != null && Blocker.downloadedSize == 0 && Blocker.chosenSources.isNotEmpty()) {
                if (!Blocker.syncing) runCatching { Blocker.sync() }
                if (Blocker.downloadedSize > 0) break
                try { Thread.sleep(wait) } catch (_: InterruptedException) { return@Thread }
                wait = minOf(wait * 2, 15 * 60_000L)
            }
        }, "list-fetch").apply { isDaemon = true; start() }
    }

    private fun shutdown() {
        callback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }; callback = null
        stopWrite?.let { runCatching { Os.close(it) } }; stopWrite = null
        pool?.shutdownNow(); pool = null
        fetcher?.interrupt(); fetcher = null
        runCatching { tun?.close() }; tun = null
        Blocker.running = false; Blocker.privateDns = null
        Blocker.save(); Blocker.changed()
    }

    /** Another VPN took over: only one can run at a time. The page says so; no notification. */
    override fun onRevoke() {
        Blocker.wanted = false
        Blocker.offWhy = "Another VPN took over. Only one VPN can run at a time."
        shutdown(); stopSelf()
    }

    override fun onDestroy() { shutdown(); super.onDestroy() }

    companion object {
        private const val TAG = "AdBlockFilter"
        private const val TUN_ADDR = "10.215.173.1"; private const val DNS_ADDR = "10.215.173.2"
        private const val ACTION_STOP = "com.bookedos.adblock.STOP"
        private val FALLBACK: List<InetAddress> by lazy { listOf(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)), InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) }
        fun start(ctx: Context) { runCatching { ctx.startService(Intent(ctx, FilterService::class.java)) }.onFailure { Log.w(TAG, "start refused: $it") } }
        fun stop(ctx: Context) { runCatching { ctx.startService(Intent(ctx, FilterService::class.java).setAction(ACTION_STOP)) } }
    }
}
