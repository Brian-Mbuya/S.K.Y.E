package com.jarvis.app.control

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import java.time.DayOfWeek
import java.time.LocalTime

/**
 * His wake alarms in the phone's own Clock app (2026-10-15, Brian: "it was my phone alarm that woke me up … can't we
 * connect Jarvis to the alarm for alarm creation coz his obviously isn't that effective"). Skye asks the Clock app to set,
 * and to turn off, the alarm itself (AlarmClock intents, no UI), labelled so it can find its own again. The Clock app is
 * what rings: the system's alarm, which survives Doze, a restart and Skye being killed.
 */
object ClockAlarms {
    const val LABEL = "Skye"

    /** Calendar's day numbers for the Clock app's repeat days. */
    fun calendarDays(days: Set<DayOfWeek>): ArrayList<Int> = ArrayList(days.map { (it.value % 7) + 1 }.sorted())

    fun setIntent(at: LocalTime, days: Set<DayOfWeek> = emptySet(), label: String = LABEL): Intent =
        Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, at.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, at.minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .apply { if (days.isNotEmpty()) putExtra(AlarmClock.EXTRA_DAYS, calendarDays(days)) }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Set the alarm in the Clock app; false when the phone has no Clock app that takes it. */
    fun set(context: Context, at: LocalTime, days: Set<DayOfWeek> = emptySet()): Boolean =
        runCatching { context.startActivity(setIntent(at, days)) }.isSuccess

    /** Turn off his alarm at [at] (or Skye's, by its label) in the Clock app. */
    fun dismiss(context: Context, at: LocalTime?): Boolean =
        runCatching {
            val i = Intent(AlarmClock.ACTION_DISMISS_ALARM).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (at != null) {
                i.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
                    .putExtra(AlarmClock.EXTRA_HOUR, at.hour)
                    .putExtra(AlarmClock.EXTRA_MINUTES, at.minute)
                    .putExtra(AlarmClock.EXTRA_IS_PM, at.hour >= 12)
            } else {
                i.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_LABEL).putExtra(AlarmClock.EXTRA_MESSAGE, LABEL)
            }
            context.startActivity(i)
        }.isSuccess

    /** The Clock app's own list of alarms. */
    fun show(context: Context): Boolean = runCatching { context.startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
}
