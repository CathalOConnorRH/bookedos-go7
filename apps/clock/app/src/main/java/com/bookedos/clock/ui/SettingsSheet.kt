// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.media.AudioManager
import android.view.Gravity
import android.widget.LinearLayout
import com.bookedos.clock.R
import com.bookedos.clock.engine.AlarmPlayer
import com.bookedos.clock.engine.Scheduler
import com.bookedos.clock.engine.Sounds
import com.bookedos.clock.model.Settings
import java.time.DayOfWeek

/** The settings: how alarms ring, how loud, and how the week is laid out. Each change applies as it is made. */
class SettingsSheet(private val host: MainActivity) :
    Design.Sheet(host, "Settings", { host.closeSheet() }), MainActivity.Refreshable, MainActivity.Closable {

    private val ctx = host
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val player = AlarmPlayer(ctx)

    init { render() }

    override fun refresh() = render()
    override fun onClosed() = player.stop()

    private fun set(s: Settings) { host.store.setSettings(s); render() }

    private fun render() {
        body.removeAllViews()
        val s = host.store.settings

        body.addView(Design.sectionLabel(ctx, "Snooze for"))
        body.addView(padded(Design.segmented(ctx, Settings.SNOOZE_CHOICES.map { "$it min" }, Settings.SNOOZE_CHOICES.indexOf(s.snoozeMin)) {
            set(s.copy(snoozeMin = Settings.SNOOZE_CHOICES[it]))
        }))

        body.addView(Design.sectionLabel(ctx, "Stop ringing after"))
        body.addView(padded(Design.segmented(ctx, Settings.SILENCE_CHOICES.map { if (it == 0) "Never" else "$it min" },
            Settings.SILENCE_CHOICES.indexOf(s.silenceMin)) { set(s.copy(silenceMin = Settings.SILENCE_CHOICES[it])) }))
        body.addView(note("An alarm nobody answers stops then, and shows as missed."))

        body.addView(Design.sectionLabel(ctx, "Notice before an alarm"))
        body.addView(padded(Design.segmented(ctx, Settings.UPCOMING_CHOICES.map { when { it == 0 -> "Off"; it < 60 -> "$it min"; else -> "${it / 60} h" } },
            Settings.UPCOMING_CHOICES.indexOf(s.upcomingMin)) {
            set(s.copy(upcomingMin = Settings.UPCOMING_CHOICES[it]))
            Scheduler.syncNotices(ctx)
        }))
        body.addView(note("Shows the alarm in the notifications, with Skip. A snoozed alarm always shows there, with Dismiss."))

        body.addView(Design.sectionLabel(ctx, "Alarm volume"))
        body.addView(volumeRow())
        val toggle = Design.Toggle(ctx, s.gradual)
        body.addView(Design.row(ctx, "Start quietly", "Rises to full volume over 30 seconds", toggle) { set(s.copy(gradual = !s.gradual)) })

        body.addView(Design.sectionLabel(ctx, "Sound for new alarms"))
        body.addView(Design.row(ctx, Sounds.label(ctx, s.defaultSound), "", Design.icon(ctx, Design.Icon.CHEVRON_RIGHT, 20f)) {
            host.openSheet(SoundSheet(host, s.defaultSound) { picked -> host.store.setSettings(host.store.settings.copy(defaultSound = picked)) })
        })

        body.addView(Design.sectionLabel(ctx, "Page buttons while an alarm rings"))
        body.addView(padded(Design.segmented(ctx, listOf("Snooze", "Stop", "Nothing"), s.buttons) { set(s.copy(buttons = it)) }))

        body.addView(Design.sectionLabel(ctx, "Week starts on"))
        val starts = listOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.SATURDAY)
        body.addView(padded(Design.segmented(ctx, listOf("Sunday", "Monday", "Saturday"), starts.indexOf(s.weekStart)) {
            set(s.copy(weekStart = starts[it]))
        }))

        body.addView(Design.sectionLabel(ctx, "About"))
        body.addView(about())
        body.addView(Design.gap(ctx, 24f))
    }

    private fun padded(v: android.view.View): LinearLayout = Design.vertical(ctx).apply {
        setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 20f), 0)
        addView(v)
    }

    /** The app's name and version, who made it, and the credit the city list's licence asks for. */
    private fun about(): LinearLayout = Design.vertical(ctx).apply {
        setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 20f), Design.dp(ctx, 12f))
        val version = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        addView(Design.text(ctx, ctx.getString(R.string.app_name), 16f))
        for (s in listOf("Version $version", "A BookedOS Development app, made in 2026", "City names: GeoNames (CC BY 4.0)"))
            addView(Design.text(ctx, s, 13.5f).apply { setPadding(0, Design.dp(ctx, 5f), 0, 0) })
    }

    private fun note(s: String) = Design.text(ctx, s, 14f).apply {
        setPadding(Design.dp(ctx, 20f), Design.dp(ctx, 10f), Design.dp(ctx, 20f), 0)
        setLineSpacing(Design.dpf(ctx, 3f), 1f)
    }

    /** The alarm stream's own volume, the one the system keeps: − and + in steps, and a test that plays at it. */
    private fun volumeRow(): LinearLayout {
        val max = audio?.getStreamMaxVolume(AudioManager.STREAM_ALARM) ?: 7
        val min = audio?.getStreamMinVolume(AudioManager.STREAM_ALARM) ?: 1
        val now = audio?.getStreamVolume(AudioManager.STREAM_ALARM) ?: max
        fun step(d: Int) {
            val v = ((audio?.getStreamVolume(AudioManager.STREAM_ALARM) ?: now) + d).coerceIn(min, max)
            try { audio?.setStreamVolume(AudioManager.STREAM_ALARM, v, 0) } catch (_: Exception) {}
            render()
        }
        return Design.horizontal(ctx).apply {
            setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 20f), 0)
            addView(Design.iconButton(ctx, Design.Icon.MINUS, 22f, 52f) { step(-1) }.apply { background = Design.rounded(ctx, Design.PAPER, Design.INK, 26f, 1.5f) })
            addView(Design.text(ctx, if (now == 0) "Off" else "$now of $max", 17f, 500).apply { gravity = Gravity.CENTER; layoutParams = Design.weighted() })
            addView(Design.iconButton(ctx, Design.Icon.ADD, 22f, 52f) { step(+1) }.apply { background = Design.rounded(ctx, Design.PAPER, Design.INK, 26f, 1.5f) })
            addView(Design.pill(ctx, if (player.playing) "Stop" else "Test", false, Design.Icon.SOUND, 52f) {
                if (player.playing) player.stop() else player.start(host.store.settings.defaultSound, gradual = false, loop = false) { render() }
                render()
            }.apply { layoutParams = LinearLayout.LayoutParams(Design.dp(ctx, 132f), Design.dp(ctx, 52f)).apply { leftMargin = Design.dp(ctx, 14f) } })
        }
    }
}
