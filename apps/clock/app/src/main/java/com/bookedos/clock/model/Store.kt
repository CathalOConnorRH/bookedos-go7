// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.model

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.DayOfWeek
import java.time.temporal.WeekFields
import java.util.Locale

data class Settings(
    val snoozeMin: Int = 10,
    /** How long an alarm rings before it gives up and is reported missed. 0 is never. */
    val silenceMin: Int = 10,
    /** Start quiet and rise to full volume over the first 30 seconds. */
    val gradual: Boolean = true,
    /** The sound new alarms get; "" is the device's alarm sound. */
    val defaultSound: String = "",
    val weekStart: DayOfWeek = WeekFields.of(Locale.getDefault()).firstDayOfWeek,
    /** What the page buttons do while an alarm rings: [BUTTONS_SNOOZE], [BUTTONS_STOP] or [BUTTONS_NOTHING]. */
    val buttons: Int = BUTTONS_SNOOZE,
    /** How long before an alarm its notice appears in the shade, with Skip. 0 is never (a snoozed alarm still shows). */
    val upcomingMin: Int = 60,
) {
    fun toJson(): JSONObject = JSONObject().put("snoozeMin", snoozeMin).put("silenceMin", silenceMin)
        .put("gradual", gradual).put("defaultSound", defaultSound).put("weekStart", weekStart.value)
        .put("buttons", buttons).put("upcomingMin", upcomingMin)

    companion object {
        val SNOOZE_CHOICES = listOf(5, 10, 15, 20, 30)
        val SILENCE_CHOICES = listOf(5, 10, 15, 30, 0)
        val UPCOMING_CHOICES = listOf(30, 60, 120, 0)
        const val BUTTONS_SNOOZE = 0
        const val BUTTONS_STOP = 1
        const val BUTTONS_NOTHING = 2

        fun fromJson(o: JSONObject?): Settings {
            if (o == null) return Settings()
            val d = Settings()
            return Settings(
                o.optInt("snoozeMin", d.snoozeMin).coerceIn(1, 60),
                o.optInt("silenceMin", d.silenceMin).coerceIn(0, 60),
                o.optBoolean("gradual", d.gradual),
                o.optString("defaultSound", d.defaultSound),
                o.optInt("weekStart", d.weekStart.value).let { if (it in 1..7) DayOfWeek.of(it) else d.weekStart },
                o.optInt("buttons", d.buttons).coerceIn(0, 2),
                o.optInt("upcomingMin", d.upcomingMin).coerceIn(0, 240),
            )
        }
    }
}

/** What is ringing right now: alarms by id, and the timer (id [TIMER_ID]). Kept so a crash or a restart mid-ring is noticed. */
data class Ringing(val ids: List<Long> = emptyList(), val since: Long = 0L) {
    fun toJson(): JSONObject = JSONObject().put("ids", JSONArray(ids)).put("since", since)
    companion object {
        const val TIMER_ID = -1L
        fun fromJson(o: JSONObject?): Ringing {
            if (o == null) return Ringing()
            val a = o.optJSONArray("ids") ?: JSONArray()
            return Ringing(List(a.length()) { a.getLong(it) }, o.optLong("since", 0L))
        }
    }
}

/**
 * Everything the app keeps, in one small JSON file in device-protected storage.
 *
 * Device-protected, not the usual credential-protected storage, because an alarm has to ring on the
 * morning after a restart, before anyone has entered the PIN, and credential storage stays locked
 * until then. Nothing here is private enough to need the lock: times, days, labels, city names.
 *
 * Written whole through an AtomicFile on every change, so a crash mid-write leaves the last good
 * copy. Every change goes through [edit] on the main thread or under the lock, and every screen that
 * shows this data listens with [observe] and redraws from it.
 */
class Store private constructor(private val file: AtomicFile) {

    var alarms: List<Alarm> = emptyList(); private set
    var timer = TimerState(); private set
    var stopwatch = StopwatchState(); private set
    var cities: List<String> = emptyList(); private set
    var settings = Settings(); private set
    var ringing = Ringing(); private set
    private var nextId = 1L

    private val listeners = mutableListOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun alarm(id: Long): Alarm? = alarms.firstOrNull { it.id == id }

    /** A new alarm with the next free id; not stored until [put]. */
    @Synchronized fun newAlarm(hour: Int, minute: Int): Alarm =
        Alarm(nextId++, hour, minute, sound = settings.defaultSound).also { save() }

    @Synchronized fun put(a: Alarm) {
        alarms = if (alarms.any { it.id == a.id }) alarms.map { if (it.id == a.id) a else it } else alarms + a
        if (a.id >= nextId) nextId = a.id + 1
        save()
    }

    @Synchronized fun remove(id: Long) { alarms = alarms.filterNot { it.id == id }; save() }
    @Synchronized fun setTimer(t: TimerState) { timer = t; save() }
    @Synchronized fun setStopwatch(s: StopwatchState) { stopwatch = s; save() }
    @Synchronized fun setCities(c: List<String>) { cities = c.distinct(); save() }
    @Synchronized fun setSettings(s: Settings) { settings = s; save() }
    @Synchronized fun setRinging(r: Ringing) { ringing = r; save() }

    /** Redraw when anything changes. Runs on the main thread. */
    fun observe(l: () -> Unit) { synchronized(listeners) { listeners += l } }
    fun forget(l: () -> Unit) { synchronized(listeners) { listeners -= l } }

    private fun save() {
        // Version 2 (2026-11-15): the timer and the stopwatch keep the since-boot clock and the boot id (model/Timing.kt).
        // Alarms, cities, settings and the ring are as in version 1, and a version 1 file loads as it is.
        val o = JSONObject()
            .put("version", 2).put("nextId", nextId)
            .put("alarms", JSONArray(alarms.map { it.toJson() }))
            .put("timer", timer.toJson()).put("stopwatch", stopwatch.toJson())
            .put("cities", JSONArray(cities)).put("settings", settings.toJson())
            .put("ringing", ringing.toJson())
        // A write that fails (a full disk of books) is logged and the state kept in memory: nothing that calls this may
        // be stopped by it, least of all a ringing alarm. The next successful write saves everything.
        var out: java.io.FileOutputStream? = null
        try {
            out = file.startWrite()
            out.write(o.toString().toByteArray()); file.finishWrite(out)
        } catch (e: Exception) {
            out?.let { file.failWrite(it) }
            android.util.Log.e("BookedClock", "could not save the clock state", e)
        }
        val ls = synchronized(listeners) { listeners.toList() }
        if (ls.isNotEmpty()) main.post { ls.forEach { it() } }
    }

    private fun load() {
        val o = try { JSONObject(String(file.readFully())) } catch (_: Exception) { return }
        val a = o.optJSONArray("alarms") ?: JSONArray()
        alarms = List(a.length()) { Alarm.fromJson(a.getJSONObject(it)) }
        nextId = maxOf(o.optLong("nextId", 1L), (alarms.maxOfOrNull { it.id } ?: 0L) + 1)
        timer = TimerState.fromJson(o.optJSONObject("timer"))
        stopwatch = StopwatchState.fromJson(o.optJSONObject("stopwatch"))
        val c = o.optJSONArray("cities") ?: JSONArray()
        cities = List(c.length()) { c.getString(it) }
        settings = Settings.fromJson(o.optJSONObject("settings"))
        ringing = Ringing.fromJson(o.optJSONObject("ringing"))
    }

    companion object {
        @Volatile private var instance: Store? = null

        fun get(ctx: Context): Store = instance ?: synchronized(this) {
            instance ?: run {
                val de = ctx.applicationContext.let { it.createDeviceProtectedStorageContext() ?: it }
                Store(AtomicFile(File(de.filesDir, "clock.json"))).also { it.load(); instance = it }
            }
        }

        /** For the tests: a store on a file of their choosing, and forgetting the shared one. */
        fun forTest(f: File): Store = Store(AtomicFile(f)).also { it.load(); instance = it }
        fun reset() { instance = null }
    }
}
