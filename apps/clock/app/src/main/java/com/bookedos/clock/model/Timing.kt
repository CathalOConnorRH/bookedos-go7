// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * One reading of the three clocks the timer and the stopwatch keep to (plan section 8, R2): [wall] the wall clock in
 * epoch ms, [elapsed] the since-boot clock (SystemClock.elapsedRealtime, never set, counts sleep), [boot] which boot it
 * is (Settings.Global.BOOT_COUNT). Within one boot every interval is measured on [elapsed]; the wall clock only names
 * moments ("Ends 1:01 PM") and is the one thing that carries over a restart.
 */
data class Now(val wall: Long, val elapsed: Long, val boot: Int) {
    companion object {
        /** Stored before boot ids were kept (the file of 2026-11-15 and older): never the same boot as now. */
        const val UNKNOWN_BOOT = -1
    }
}

/** What settling a stored state against [Now] found. */
enum class Settled { NONE, MOVED, EXPIRED, RESTORED, INTERRUPTED }

/**
 * The countdown timer, R2's four states:
 * - idle: [durationMs] is the length Start runs;
 * - running: [endAt] (wall deadline), [endElapsed] (since-boot deadline) and [bootId]; the time left is measured on the
 *   since-boot clock while the boot is the same, and from the wall deadline after a restart;
 * - paused: [remainingMs];
 * - finished: [finishedAt], "Time is up" until someone acknowledges it ([expired] when it ran out while the device was off,
 *   which is shown and never rung).
 *
 * [startElapsed] is the since-boot clock when it was last started or resumed: a reading below it means another boot even
 * when the boot count cannot be read. [restored] marks a timer that was running before a restart and runs on.
 * [customMs] is the last length started that is not one of [PRESETS_MIN]; it takes the place of 3 min in the grid.
 */
data class TimerState(
    val durationMs: Long = 5 * 60_000L,
    val endAt: Long = 0L,
    val remainingMs: Long = 0L,
    val label: String = "",
    val endElapsed: Long = 0L,
    val startElapsed: Long = 0L,
    val bootId: Int = Now.UNKNOWN_BOOT,
    val finishedAt: Long = 0L,
    val expired: Boolean = false,
    val restored: Boolean = false,
    val customMs: Long = 0L,
) {
    val running: Boolean get() = endAt > 0L
    val paused: Boolean get() = !running && remainingMs > 0L
    val finished: Boolean get() = !running && !paused && finishedAt > 0L
    val idle: Boolean get() = !running && !paused && !finished
    /** Running or paused: something is left to count. */
    val active: Boolean get() = running || paused

    fun sameBoot(now: Now): Boolean = bootId != Now.UNKNOWN_BOOT && bootId == now.boot && startElapsed <= now.elapsed

    /** Time left: on the since-boot clock within its boot, from the wall deadline otherwise (until it is settled). */
    fun left(now: Now): Long = when {
        running -> if (sameBoot(now)) (endElapsed - now.elapsed).coerceAtLeast(0L) else (endAt - now.wall).coerceAtLeast(0L)
        paused -> remainingMs
        finished -> 0L
        else -> durationMs
    }

    /** Time left by the wall deadline, for the notification's chip, which is reposted on wall-clock minutes. */
    fun left(nowMs: Long): Long = when {
        running -> (endAt - nowMs).coerceAtLeast(0L)
        paused -> remainingMs
        finished -> 0L
        else -> durationMs
    }

    /** Whole minutes left, rounded up: 3 min 22 s left is 4 (the chip's "<4m"), and the last minute is 1, never 0. */
    fun minutesLeft(nowMs: Long): Long = (left(nowMs) + 59_999L) / 60_000L

    /** When [minutesLeft] next drops while it runs, or null in its last minute (the ring comes next) and when it is not running. */
    fun nextMinute(nowMs: Long): Long? {
        if (!running || endAt - nowMs <= 60_000L) return null
        return endAt - (minutesLeft(nowMs) - 1L) * 60_000L
    }

    /** The six quick lengths: 1, 3, 5, 10, 15 and 30 min, with the last custom length in the place of 3 min. */
    fun presets(): List<Long> = PRESETS_MIN.map { it * 60_000L }.let { p -> if (customMs > 0L) p.toMutableList().also { it[1] = customMs } else p }

    // ------------------------------------------------------------------ moves (pure; the engine stores and schedules)

    private fun runFor(ms: Long, now: Now) = copy(endAt = now.wall + ms, endElapsed = now.elapsed + ms, startElapsed = now.elapsed,
        bootId = now.boot, remainingMs = 0L, finishedAt = 0L, expired = false, restored = false)

    fun started(ms: Long, now: Now, label: String = this.label): TimerState =
        TimerState(durationMs = ms, label = label, customMs = if (ms in PRESETS_MIN.map { it * 60_000L }) customMs else ms).runFor(ms, now)

    fun paused(now: Now): TimerState = if (!running) this
        else copy(endAt = 0L, endElapsed = 0L, startElapsed = 0L, remainingMs = left(now).coerceAtLeast(1L), restored = false)

    fun resumed(now: Now): TimerState = if (!paused) this else runFor(remainingMs, now)

    /** A minute more: onto the running countdown, onto what is left when paused, or a fresh minute when idle or finished. */
    fun plusMinute(now: Now): TimerState = when {
        running && sameBoot(now) -> copy(endAt = endAt + 60_000L, endElapsed = endElapsed + 60_000L)
        running -> runFor(left(now) + 60_000L, now)
        paused -> copy(remainingMs = remainingMs + 60_000L)
        else -> runFor(60_000L, now)
    }

    /** It rang: "Time is up" from [now] until acknowledged. */
    fun finishedNow(now: Now): TimerState = copy(endAt = 0L, endElapsed = 0L, startElapsed = 0L, remainingMs = 0L,
        finishedAt = now.wall, expired = false, restored = false)

    /** Reset, Cancel, or "Time is up" acknowledged: idle, keeping its length, label and custom length. */
    fun cleared(): TimerState = TimerState(durationMs = durationMs, label = label, customMs = customMs)

    /**
     * The stored state against [now] (R2). Same boot: the since-boot deadline stands and the wall deadline follows it, so
     * a clock change moves "Ends" and nothing else ([Settled.MOVED]). Another boot: a wall deadline already past is
     * [Settled.EXPIRED] (shown, not rung), one still ahead runs on from the wall deadline, marked [Settled.RESTORED].
     * Idle, paused and finished states need nothing.
     */
    fun settle(now: Now): Pair<TimerState, Settled> {
        if (!running) return this to Settled.NONE
        if (sameBoot(now)) {
            val wallEnd = now.wall + (endElapsed - now.elapsed)
            return if (kotlin.math.abs(wallEnd - endAt) >= 1_000L) copy(endAt = wallEnd) to Settled.MOVED else this to Settled.NONE
        }
        if (endAt <= now.wall) return copy(endAt = 0L, endElapsed = 0L, startElapsed = 0L, remainingMs = 0L,
            finishedAt = endAt, expired = true, restored = false) to Settled.EXPIRED
        return runFor(endAt - now.wall, now).copy(restored = true) to Settled.RESTORED
    }

    fun toJson(): JSONObject = JSONObject().put("durationMs", durationMs).put("endAt", endAt).put("remainingMs", remainingMs)
        .put("label", label).put("endElapsed", endElapsed).put("startElapsed", startElapsed).put("bootId", bootId)
        .put("finishedAt", finishedAt).put("expired", expired).put("restored", restored).put("customMs", customMs)

    companion object {
        val PRESETS_MIN = listOf(1L, 3L, 5L, 10L, 15L, 30L)

        /**
         * Also reads the file of 2026-11-15 and older ({durationMs, endAt, remainingMs, label, anchorWall, anchorElapsed}):
         * with no boot id, a running timer there is settled by its wall deadline, as after a restart (an update of this
         * system app is always followed by one).
         */
        fun fromJson(o: JSONObject?): TimerState = if (o == null) TimerState() else TimerState(
            durationMs = o.optLong("durationMs", 5 * 60_000L).coerceAtLeast(0L),
            endAt = o.optLong("endAt", 0L),
            remainingMs = o.optLong("remainingMs", 0L),
            label = o.optString("label", ""),
            endElapsed = o.optLong("endElapsed", 0L),
            startElapsed = o.optLong("startElapsed", 0L),
            bootId = if (o.has("bootId")) o.optInt("bootId", Now.UNKNOWN_BOOT) else Now.UNKNOWN_BOOT,
            finishedAt = o.optLong("finishedAt", 0L),
            expired = o.optBoolean("expired", false),
            restored = o.optBoolean("restored", false),
            customMs = o.optLong("customMs", 0L),
        )
    }
}

/**
 * The stopwatch (R2). Running: [startElapsed] (the since-boot clock when this run began), [accumulatedMs] (the time
 * before it), [bootId] and [checkpointMs], the reading last written down: at the start, at each lap, every minute
 * while it runs, when the app goes to the background and when the device shuts down. Stopped: [accumulatedMs].
 * [laps] are the totals at each lap, in ms from the since-boot clock (shown in whole seconds), at most [MAX_LAPS].
 *
 * After a restart a running stopwatch cannot know how long the device was off, so it stops at its checkpoint, marked
 * [interrupted]. It is never worked out from the new boot's clock or carried on by the wall clock.
 */
data class StopwatchState(
    val running: Boolean = false,
    val startElapsed: Long = 0L,
    val accumulatedMs: Long = 0L,
    val laps: List<Long> = emptyList(),
    val bootId: Int = Now.UNKNOWN_BOOT,
    val checkpointMs: Long = 0L,
    val interrupted: Boolean = false,
) {
    val zero: Boolean get() = !running && accumulatedMs == 0L && laps.isEmpty() && !interrupted
    val paused: Boolean get() = !running && !zero
    val full: Boolean get() = laps.size >= MAX_LAPS

    fun sameBoot(now: Now): Boolean = bootId != Now.UNKNOWN_BOOT && bootId == now.boot && startElapsed <= now.elapsed

    /** The reading. A run from another boot reads its checkpoint until it is settled. */
    fun total(now: Now): Long = when {
        running && sameBoot(now) -> accumulatedMs + (now.elapsed - startElapsed)
        running -> checkpointMs
        else -> accumulatedMs
    }

    fun started(now: Now): StopwatchState = StopwatchState(running = true, startElapsed = now.elapsed, bootId = now.boot)

    fun paused(now: Now): StopwatchState = if (!running) this
        else total(now).let { copy(running = false, startElapsed = 0L, accumulatedMs = it, checkpointMs = it) }

    fun resumed(now: Now): StopwatchState = if (running) this
        else copy(running = true, startElapsed = now.elapsed, bootId = now.boot, checkpointMs = accumulatedMs, interrupted = false)

    fun lapped(now: Now): StopwatchState = if (!running || full || !sameBoot(now)) this
        else total(now).let { copy(laps = laps + it, checkpointMs = it) }

    fun checkpointed(now: Now): StopwatchState = if (!running || !sameBoot(now)) this else copy(checkpointMs = total(now))

    /** Another boot: a running stopwatch stops at its checkpoint (or its last lap, if later), marked interrupted. */
    fun settle(now: Now): Pair<StopwatchState, Settled> =
        if (!running || sameBoot(now)) this to Settled.NONE
        else copy(running = false, startElapsed = 0L, accumulatedMs = maxOf(checkpointMs, laps.lastOrNull() ?: 0L),
            interrupted = true) to Settled.INTERRUPTED

    /** "startedAt" 0 keeps an older BookedClock (a rollback) reading this as stopped at [accumulatedMs]. */
    fun toJson(): JSONObject = JSONObject().put("running", running).put("startElapsed", startElapsed)
        .put("accumulatedMs", accumulatedMs).put("laps", JSONArray(laps)).put("bootId", bootId)
        .put("checkpointMs", checkpointMs).put("interrupted", interrupted).put("startedAt", 0L)

    companion object {
        const val MAX_LAPS = 1_000

        /**
         * Also reads the file of 2026-11-15 and older ({startedAt (wall ms), accumulatedMs, laps}). One running there has
         * no since-boot start and no checkpoint, so it comes back interrupted at the last time it wrote down: its last
         * lap or the time before its run, whichever is later. Never extended by the wall clock.
         */
        fun fromJson(o: JSONObject?): StopwatchState {
            if (o == null) return StopwatchState()
            val a = o.optJSONArray("laps") ?: JSONArray()
            val laps = List(minOf(a.length(), MAX_LAPS)) { a.getLong(it) }
            if (!o.has("running")) {
                val acc = o.optLong("accumulatedMs", 0L)
                return if (o.optLong("startedAt", 0L) > 0L) StopwatchState(accumulatedMs = maxOf(acc, laps.lastOrNull() ?: 0L),
                    laps = laps, checkpointMs = maxOf(acc, laps.lastOrNull() ?: 0L), interrupted = true)
                else StopwatchState(accumulatedMs = acc, laps = laps, checkpointMs = acc)
            }
            return StopwatchState(
                running = o.optBoolean("running", false),
                startElapsed = o.optLong("startElapsed", 0L),
                accumulatedMs = o.optLong("accumulatedMs", 0L),
                laps = laps,
                bootId = o.optInt("bootId", Now.UNKNOWN_BOOT),
                checkpointMs = o.optLong("checkpointMs", 0L),
                interrupted = o.optBoolean("interrupted", false),
            )
        }
    }
}
