package com.jarvis.app.sensors

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Exact wake-ups for the moments the routine cares about (2026-09-20).
 *
 * WorkManager runs the sensor worker every fifteen minutes, give or take,
 * which is fine for a battery reading and useless for "it is bedtime". So
 * after every run the worker asks this for the next moment that matters —
 * wind-down, bedtime, the wake check, the next repeat of a nag that is
 * live, or a class's prepare / leave / start — and sets one exact alarm
 * that runs the worker again. One alarm, replaced each time; nothing
 * accumulates.
 */
object RoutineAlarms {
    private const val TAG = "jarvis.routine"
    private const val REQUEST = 0x52

    /** The next instant the worker should run for the routine's sake, or null. */
    fun next(s: Situation, decision: Decision, ticks: List<ZonedDateTime> = emptyList()): ZonedDateTime? {
        val now = s.now
        fun today(t: LocalTime): ZonedDateTime {
            val at = now.toLocalDate().atTime(t).atZone(now.zone)
            return if (at.isAfter(now)) at else at.plusDays(1)
        }
        val candidates = mutableListOf<ZonedDateTime>()
        // The timetable's moments: prepare, leave, expected arrival, the start.
        candidates += ticks
        RoutinePlanner.windDown(s.routine, s.bedtime)?.let { candidates += today(it) }
        s.bedtime?.let { candidates += today(it) }
        s.wake?.let { candidates += today(it.plusMinutes(LocalJarvis.WAKE_GRACE_MIN)) }
        // A nag that just fired, or was held by its own interval, comes back
        // on that interval while its condition holds.
        val repeat =
            when (decision.action) {
                "SLEEP_NOW" -> LocalJarvis.SLEEP_NAG_MIN
                "WAKE_UP" -> LocalJarvis.WAKE_NAG_MIN
                "CHARGE_NOW" -> if (decision.urgent) LocalJarvis.CHARGE_URGENT_NAG_MIN else LocalJarvis.CHARGE_NAG_MIN
                else -> null
            }
        repeat?.let { candidates += now.plusMinutes(it) }
        if (decision.action == LocalJarvis.DO_NOTHING && decision.suppressedBy == "repeat_cooldown") {
            candidates += now.plusMinutes(5)
        }
        s.battery?.let { b -> if (!b.charging && b.pct <= LocalJarvis.CHARGE_BELOW_PCT) candidates += now.plusMinutes(LocalJarvis.CHARGE_NAG_MIN) }
        return candidates.filter { it.isAfter(now.plusSeconds(30)) }.minOrNull()
    }

    fun schedule(context: Context, at: ZonedDateTime?) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pending =
            PendingIntent.getBroadcast(
                context,
                REQUEST,
                Intent(context, RoutineReceiver::class.java).apply { action = RoutineReceiver.ACTION_TICK },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        manager.cancel(pending)
        if (at == null) return
        val millis = at.toInstant().toEpochMilli()
        try {
            if (android.os.Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pending)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pending)
            }
            Log.i(TAG, "next routine check at $at")
        } catch (e: SecurityException) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pending)
        }
    }
}

/** The alarm fired: run the worker now. */
class RoutineReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TICK) return
        SensorWorker.enqueue(context.applicationContext)
        // An exact alarm is one of the moments Android lets an app hold a
        // foreground service again: re-take the watch link if it was dropped.
        runCatching { com.jarvis.app.watch.WatchLinkService.ensure(context.applicationContext) }
    }

    companion object {
        const val ACTION_TICK = "com.jarvis.app.action.ROUTINE_TICK"
    }
}
