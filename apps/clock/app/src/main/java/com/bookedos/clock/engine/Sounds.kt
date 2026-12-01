// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings as SysSettings
import java.io.File

/**
 * The alarm sounds, read straight off the image rather than through the media provider.
 *
 * Two reasons. The provider is not reliably up before the first unlock after a restart, and that is
 * exactly when a morning alarm has to ring. And this app ships in the same image as the sounds, so the
 * files are as fixed as the app is: a path is a stable name for one.
 */
object Sounds {

    data class Sound(val path: String, val title: String)

    private val DIRS = listOf("/product/media/audio/alarms", "/system/product/media/audio/alarms",
        "/system/media/audio/alarms", "/system_ext/media/audio/alarms")

    /** Every alarm sound on the device, by title, each once (/product and /system/product are the same files). */
    fun all(): List<Sound> = DIRS.asSequence()
        .mapNotNull { File(it).listFiles()?.toList() }
        .flatten()
        .filter { it.isFile && it.extension.lowercase() in setOf("ogg", "mp3", "wav", "flac", "m4a") }
        .map { Sound(it.absolutePath, titleOf(it.name)) }
        .distinctBy { it.title }
        .sortedBy { it.title.lowercase() }
        .toList()

    /** "Alarm_Beep_01.ogg" reads "Alarm Beep 01". */
    fun titleOf(fileName: String): String = fileName.substringBeforeLast('.').replace('_', ' ').trim()

    /**
     * The device's own alarm sound, as a file. The system keeps it as a media-provider address with the title in
     * it ("content://media/internal/audio/media/204?title=Cesium"); the title finds the file.
     */
    fun deviceDefault(ctx: Context): Sound? {
        val list = all()
        val uri = try { SysSettings.System.getString(ctx.contentResolver, SysSettings.System.ALARM_ALERT) } catch (_: Exception) { null }
        val title = uri?.let { runCatching { Uri.parse(it).getQueryParameter("title") }.getOrNull() }
        return list.firstOrNull { it.title.equals(title, ignoreCase = true) }
            ?: list.firstOrNull { it.title.equals("Alarm Classic", ignoreCase = true) }   // ro.config.alarm_alert on this image
            ?: list.firstOrNull()
    }

    /** What [path] plays: that file if it is still there, else the device's sound. Null only on an image with no alarm sounds. */
    fun resolve(ctx: Context, path: String): Sound? =
        path.takeIf { it.isNotEmpty() && File(it).isFile }?.let { Sound(it, titleOf(File(it).name)) } ?: deviceDefault(ctx)

    /** How an alarm's sound reads in the editor: its title, or "Device sound (Cesium)" when it follows the device. */
    fun label(ctx: Context, path: String): String =
        if (path.isEmpty() || !File(path).isFile) "Device sound" + (deviceDefault(ctx)?.let { " (${it.title})" } ?: "")
        else titleOf(File(path).name)
}

/**
 * Plays an alarm: looping, on the alarm stream (so it sounds through Do Not Disturb and at the alarm volume),
 * rising from quiet to full over [RAMP_MS] when asked.
 *
 * If the file will not play, a tone the platform synthesises takes over, so a broken or missing sound is
 * never a silent alarm.
 */
class AlarmPlayer(private val ctx: Context) {

    private val main = Handler(Looper.getMainLooper())
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var focus: AudioFocusRequest? = null
    private var rampStart = 0L
    private var gradual = false

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    val playing: Boolean get() = player != null || tone != null

    /** Play [path]. Looping until [stop] for a ring; once through for a preview, then [onDone]. */
    fun start(path: String, gradual: Boolean, loop: Boolean = true, onDone: (() -> Unit)? = null) {
        stop()
        this.gradual = gradual
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener { }.build()
            .also { audio?.requestAudioFocus(it) }
        val sound = Sounds.resolve(ctx, path)
        val mp = try {
            MediaPlayer().apply {
                setAudioAttributes(attrs)
                setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK)
                setDataSource(sound?.path ?: error("no alarm sounds on this image"))
                isLooping = loop
                prepare()
            }
        } catch (_: Exception) { null }
        if (mp == null) { if (loop) startTone() else { stop(); onDone?.invoke() }; return }
        player = mp
        mp.setOnErrorListener { _, _, _ -> main.post { if (player === mp) { release(); if (loop) startTone() else { stop(); onDone?.invoke() } } }; true }
        if (!loop) mp.setOnCompletionListener { main.post { if (player === mp) { stop(); onDone?.invoke() } } }
        rampStart = System.currentTimeMillis()
        applyVolume()
        mp.start()
        if (gradual) main.postDelayed(ramp, RAMP_STEP_MS)
    }

    private val ramp = object : Runnable {
        override fun run() {
            if (player == null) return
            applyVolume()
            if (System.currentTimeMillis() - rampStart < RAMP_MS) main.postDelayed(this, RAMP_STEP_MS)
        }
    }

    private fun applyVolume() {
        val v = if (!gradual) 1f else rampVolume(System.currentTimeMillis() - rampStart)
        try { player?.setVolume(v, v) } catch (_: Exception) {}
    }

    private fun startTone() {
        tone = try { ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME) } catch (_: Exception) { null }
        beep.run()
    }

    private val beep = object : Runnable {
        override fun run() {
            val t = tone ?: return
            try { t.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1500) } catch (_: Exception) {}
            main.postDelayed(this, 2500)
        }
    }

    private fun release() {
        player?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        player = null
    }

    fun stop() {
        main.removeCallbacks(ramp); main.removeCallbacks(beep)
        release()
        tone?.let { try { it.stopTone() } catch (_: Exception) {}; it.release() }
        tone = null
        focus?.let { audio?.abandonAudioFocusRequest(it) }
        focus = null
    }

    companion object {
        const val RAMP_MS = 30_000L
        private const val RAMP_STEP_MS = 1_000L

        /** Loudness over the ramp: a tenth at the start, rising on a square curve (ears hear volume logarithmically) to full. */
        fun rampVolume(elapsedMs: Long): Float {
            val f = (elapsedMs.toFloat() / RAMP_MS).coerceIn(0f, 1f)
            return 0.1f + 0.9f * f * f
        }
    }
}
