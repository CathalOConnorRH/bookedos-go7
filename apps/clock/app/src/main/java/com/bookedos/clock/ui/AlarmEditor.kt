// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.clock.ui

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.bookedos.clock.engine.Scheduler
import com.bookedos.clock.engine.Sounds
import com.bookedos.clock.model.Alarm
import com.bookedos.clock.model.Days
import com.bookedos.clock.model.TimeEntry

/**
 * Setting an alarm: the time, the days it repeats, what it is called and what it sounds like.
 *
 * The time is typed on the keyboard's number pad (2026-09-23: keyboard entry, not a pick-the-hour grid and
 * not number buttons drawn on the screen). The hour and the minutes are two fields; 6 4 5 is 6:45, and [TimeEntry]
 * moves from the hour to the minutes by itself (the keyboard's Next does too, and Done puts it away). A tap on the
 * hour or the minutes retypes just that. A new alarm opens with the hour ready to type. Never a dial or a spinning
 * wheel, which are drawn a frame at a time as they move and smear on this panel.
 */
class AlarmEditor(private val host: MainActivity, private val original: Alarm?) :
    Design.Sheet(host, if (original == null) "New alarm" else "Edit alarm", { host.closeSheet() }), MainActivity.Refreshable {

    private val ctx = host
    private val is24 = Format.is24(ctx)
    private val entry = TimeEntry(original?.hour ?: 7, original?.minute ?: 0, is24)
    private val hour get() = entry.hour
    private val minute get() = entry.minute
    private var days = original?.days ?: 0
    private var sound = original?.sound ?: host.store.settings.defaultSound
    private var deleteArmed = false

    private val hourBox = timeField(isHour = true)
    private val minuteBox = timeField(isHour = false)
    private val am = meridiemBox("AM")
    private val pm = meridiemBox("PM")
    private val dayRow = Design.horizontal(ctx).apply { setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 20f), 0) }
    private val daySummary = Design.text(ctx, "", 15f).apply { setPadding(Design.dp(ctx, 20f), Design.dp(ctx, 12f), Design.dp(ctx, 20f), 0) }
    private val soundValue = Design.text(ctx, "", 15f)
    private val labelField = EditText(ctx).apply {
        setText(original?.label ?: "")
        // An outlined box that reads as a place to type (2026-11-17: "There's a thing that says label and it does
        // nothing": a bare "None" under a "Label" heading looked like a value, not a field).
        hint = "Add a name"
        setHintTextColor(Design.INK)
        setTextColor(Design.INK)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18f)
        typeface = Design.REGULAR
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_DONE
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = Design.dp(ctx, 10f).toFloat(); setColor(Design.PAPER); setStroke(Design.dp(ctx, 1.5f), Design.INK)
        }
        minHeight = Design.dp(ctx, 52f)
        setPadding(Design.dp(ctx, 14f), Design.dp(ctx, 10f), Design.dp(ctx, 14f), Design.dp(ctx, 10f))
        setOnEditorActionListener { _, _, _ -> host.hideKeyboard(); true }
        // a tap always brings the keyboard, even when the field already had the focus
        setOnClickListener { requestFocus(); ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(this, 0) }
    }

    init {
        body.addView(Design.horizontal(ctx).apply {
            gravity = Gravity.CENTER
            setPadding(0, Design.dp(ctx, 24f), 0, 0)
            addView(hourBox)
            addView(Design.digits(ctx, ":", 64f).apply { setPadding(Design.dp(ctx, 4f), 0, Design.dp(ctx, 4f), Design.dp(ctx, 6f)) })
            addView(minuteBox)
            if (!is24) addView(Design.vertical(ctx).apply {
                setPadding(Design.dp(ctx, 14f), 0, 0, 0)
                addView(am); addView(pm.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = Design.dp(ctx, 8f) })
            })
        })
        am.setOnClickListener { entry.setPm(false); render() }
        pm.setOnClickListener { entry.setPm(true); render() }

        body.addView(Design.sectionLabel(ctx, "Repeat"))
        body.addView(dayRow)
        body.addView(daySummary)

        body.addView(Design.sectionLabel(ctx, "Name"))
        body.addView(Design.vertical(ctx).apply {
            setPadding(Design.dp(ctx, 20f), 0, Design.dp(ctx, 20f), 0)
            addView(labelField, Design.matchWrap())
        })

        body.addView(Design.sectionLabel(ctx, "Sound"))
        body.addView(Design.row(ctx, "Plays", "", Design.horizontal(ctx).apply {
            addView(soundValue)
            addView(Design.icon(ctx, Design.Icon.CHEVRON_RIGHT, 20f).apply { (layoutParams as LinearLayout.LayoutParams).leftMargin = Design.dp(ctx, 6f) })
        }) { host.openSheet(SoundSheet(host, sound) { picked -> sound = picked; render() }) })
        body.addView(Design.gap(ctx, 24f))

        val save = Design.pill(ctx, "Save", true, Design.Icon.CHECK) { save() }
        if (original != null) {
            lateinit var del: LinearLayout
            del = Design.pill(ctx, "Delete", false, Design.Icon.DELETE) {
                // Asked on the button itself, not in a dialog: the first tap arms it, the second deletes.
                if (!deleteArmed) {
                    deleteArmed = true
                    (del.getChildAt(1) as TextView).text = "Tap to delete"
                } else { Scheduler.delete(ctx, original.id); host.closeSheet() }
            }
            footer(del, save)
        } else footer(save)
        render()
        // A new alarm starts with its time: the hour field has the focus and the number pad is up. Editing one does
        // not, so changing its days or label is not covered by a keyboard nobody asked for.
        if (original == null) hourBox.post {
            hourBox.requestFocus()
            ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(hourBox, 0)
        }
    }

    override fun refresh() = render()

    /** One of the two time fields. Typed digits go through [TimeEntry], so 1 3 on the hour is 1 o'clock with the 3 in the minutes. */
    private fun timeField(isHour: Boolean) = Design.NumberField(ctx, 64f, 116f, if (isHour) "Hour" else "Minutes", last = !isHour).apply {
        onDigits = { digits ->
            if ((entry.field == TimeEntry.Field.HOUR) != isHour) { if (isHour) entry.tapHour() else entry.tapMinute() }
            digits.forEach { entry.digit(it - '0') }
            post { render() }
        }
        onDelete = { entry.backspace(); post { render() } }
        onPicked = { if (isHour) entry.tapHour() else entry.tapMinute() }
        onFocus = { render() }
        onAction = { if (isHour) { entry.colon(); render() } else host.hideKeyboard() }
    }

    private fun meridiemBox(s: String): TextView = Design.text(ctx, s, 17f, 700).apply {
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(Design.dp(ctx, 64f), Design.dp(ctx, 42f))
        isClickable = true
    }

    private fun render() {
        // while typing, the focus (and so the keyboard's target) follows the entry from the hour to the minutes and back
        val typing = hourBox.hasFocus() || minuteBox.hasFocus()
        if (typing) (if (entry.field == TimeEntry.Field.HOUR) hourBox else minuteBox).follow()
        hourBox.show(entry.hourText(), typing && entry.field == TimeEntry.Field.HOUR)
        minuteBox.show(entry.minuteText(), typing && entry.field == TimeEntry.Field.MINUTE)
        paintChosen(am, hour < 12, 10f)
        paintChosen(pm, hour >= 12, 10f)
        renderDays()
        soundValue.text = Sounds.label(ctx, sound)
    }

    private fun paintChosen(v: TextView, on: Boolean, radiusDp: Float) {
        v.background = if (on) Design.rounded(ctx, Design.INK, null, radiusDp) else Design.rounded(ctx, Design.PAPER, Design.INK, radiusDp, 1.5f)
        v.setTextColor(if (on) Design.PAPER else Design.INK)
    }

    private fun renderDays() {
        dayRow.removeAllViews()
        Days.week(host.store.settings.weekStart).forEachIndexed { i, d ->
            val on = Days.has(days, d)
            dayRow.addView(Design.text(ctx, Days.letter(d), 17f, 700, if (on) Design.PAPER else Design.INK).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, Design.dp(ctx, 50f), 1f).apply { if (i > 0) leftMargin = Design.dp(ctx, 8f) }
                background = Design.rounded(ctx, if (on) Design.INK else Design.PAPER, Design.INK, 25f, 1.5f)
                contentDescription = Days.short(d)
                isClickable = true
                setOnClickListener { days = Days.toggle(days, d); renderDays() }
            })
        }
        daySummary.text = if (days == 0) "Once: rings at the next ${Format.time(ctx, hour, minute)}, then turns off"
            else "Repeats: " + Days.summary(days, host.store.settings.weekStart)
    }

    private fun save() {
        val label = labelField.text.toString().trim()
        val base = original ?: host.store.newAlarm(hour, minute)
        // Saving turns the alarm on and drops any snooze: what was just set is what rings next. A skip from its notice
        // stays only while the time and days are as they were, since it names one of their occurrences. Read from the
        // store now, not from when the editor opened: a Skip or Undo tapped in the shade meanwhile is the latest word.
        val current = original?.let { host.store.alarm(it.id) }
        val sameTimes = current != null && current.hour == hour && current.minute == minute && current.days == days
        Scheduler.save(ctx, base.copy(hour = hour, minute = minute, days = days, label = label, sound = sound,
            enabled = true, snoozedUntil = 0L, skipDay = if (sameTimes) current!!.skipDay else 0L))
        host.closeSheet()
    }
}
