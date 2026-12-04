package com.jarvis.app.notifications

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.MainActivity
import com.jarvis.app.R
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.Intervention
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.brain.Urgency
import com.jarvis.app.sensors.SensorWorker
import kotlinx.coroutines.flow.first

/**
 * Renders an [Intervention] as a notification (§5, §7) — the same title
 * and body the screen shows, because both come from the one object. The
 * urgency picks the channel: ordinary things chime once; a "leave now" or
 * "running late" goes through the urgent channel and heads up. No
 * full-screen page here: that is for alarms, and a class is not an alarm.
 */
object InterventionNotifier {
    private const val TAG = "jarvis.interventions"
    private const val ID_BASE = 0x4900

    fun notificationId(id: String): Int = ID_BASE + (id.hashCode() and 0xFFFF)

    /** [quiet]: he is in class — the phone shows it without a sound; the wrist carries the buzz. */
    fun show(context: Context, intervention: Intervention, quiet: Boolean = false) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationChannels.ensure(context)
        val open =
            PendingIntent.getActivity(
                context,
                intervention.id.hashCode(),
                Intent(context, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val loud = !quiet && (intervention.urgency == Urgency.HIGH || intervention.urgency == Urgency.URGENT)
        // One meaning per buzz ([com.jarvis.app.brain.Buzz]): leave now, know this, done for you. Class keeps the wrist.
        val buzz = com.jarvis.app.brain.Buzz.of(intervention, java.time.ZonedDateTime.now())
        val channel =
            when {
                quiet -> NotificationChannels.IN_CLASS
                buzz == com.jarvis.app.brain.Buzz.GO -> NotificationChannels.GO
                loud -> NotificationChannels.URGENT
                buzz == com.jarvis.app.brain.Buzz.DONE -> NotificationChannels.DONE
                else -> NotificationChannels.HEADS_UP
            }
        val builder =
            NotificationCompat.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_jarvis)
                .setContentTitle(intervention.title)
                .setContentText(intervention.body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(intervention.body))
                .setPriority(if (loud) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
                .setCategory(if (loud) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(false)
                .setAutoCancel(true)
                .setOngoing(intervention.urgency == Urgency.URGENT)
                .setContentIntent(open)
                .setDeleteIntent(respond(context, intervention.id, InterventionAction.DISMISS))
        intervention.actions.take(3).forEach { action -> builder.addAction(0, action.label, respond(context, intervention.id, action)) }
        runCatching { NotificationManagerCompat.from(context).notify(notificationId(intervention.id), builder.build()) }
            .onFailure { Log.w(TAG, "notify refused for ${intervention.id}", it) }
    }

    fun cancel(context: Context, id: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(notificationId(id)) }
    }

    private fun respond(context: Context, id: String, action: InterventionAction): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            ("intervention:$id:${action.response}").hashCode(),
            Intent(context, InterventionReceiver::class.java).apply {
                this.action = InterventionReceiver.ACTION_RESPOND
                data = Uri.parse("jarvis://intervention/$id/${action.response}")
                putExtra(InterventionReceiver.EXTRA_ID, id)
                putExtra(InterventionReceiver.EXTRA_RESPONSE, action.response)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}

/**
 * "I'm going", "Skip", "Done", a swipe: his answer, recorded on the
 * intervention and in the event store, and the state recomputed at once so
 * the screen and the notification agree the moment he says it.
 */
class InterventionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_RESPOND) return
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val response = intent.getStringExtra(EXTRA_RESPONSE) ?: return
        InterventionNotifier.cancel(context, id)
        val app = context.applicationContext as JarvisApp
        goAsyncBounded(TAG) { respond(app, id, response) }
    }

    companion object {
        private const val TAG = "jarvis.interventions"
        const val ACTION_RESPOND = "com.jarvis.app.action.INTERVENTION_RESPOND"
        const val EXTRA_ID = "id"
        const val EXTRA_RESPONSE = "response"

        /** The one place an answer is written, from the notification or the screen. */
        suspend fun respond(app: JarvisApp, id: String, response: String, snapshot: com.jarvis.app.brain.DayOptimizer.Suggestion? = null) {
            val db = app.container.database
            val now = System.currentTimeMillis()
            // Body and money acting (2026-11-15, LifeSignals): the cap or the earlier bed Skye worked out is kept for today,
            // and the next build plans by it — the pace bands, wind-down and the day's offers all move.
            if (response == InterventionAction.CAP_TODAY.response || response == InterventionAction.EARLY_BED.response) {
                val today = java.time.LocalDate.now()
                val life = runCatching { app.container.context.build().life }.getOrNull()
                if (response == InterventionAction.CAP_TODAY.response) {
                    life?.dayCapKes?.let {
                        com.jarvis.app.brain.LifeActions.setCap(app, today, it)
                        EventLog.record(db, EventType.SKYE_ACTED, "cap:$today", mapOf("line" to com.jarvis.app.brain.SkyeLog.capped(it), "from" to com.jarvis.app.brain.SkyeLog.FROM_MONEY), outcome = "acted", at = now)
                    }
                } else {
                    life?.bedTonight?.let {
                        com.jarvis.app.brain.LifeActions.setBed(app, today, it)
                        EventLog.record(db, EventType.SKYE_ACTED, "bed:$today", mapOf("line" to com.jarvis.app.brain.SkyeLog.bedEarlier(it), "from" to com.jarvis.app.brain.SkyeLog.FROM_BODY), outcome = "acted", at = now)
                    }
                }
                EventLog.record(db, EventType.REC_FEEDBACK, id, mapOf("action" to response, "why" to life?.why.orEmpty().joinToString("; ")), outcome = response, at = now)
                runCatching { db.interventionDao().respond(id, response, now) }
                InterventionNotifier.cancel(app, id)
                SensorWorker.enqueue(app)
                return
            }
            // A timetable change: Accept bends the timetable for that day; Ignore forgets it.
            if (id.startsWith("adjust:")) {
                val parts = id.split(":")
                val field = parts.getOrNull(1)
                val value = parts.drop(2).joinToString(":")
                if (field != null) {
                    if (response == InterventionAction.ADJUST.response) {
                        val current = app.container.sensors.routine.first()
                        val next = com.jarvis.app.brain.RhythmAnalytics.apply(current, field, value)
                        app.container.sensors.setRoutineJson(next.toJson())
                        EventLog.record(db, EventType.RHYTHM_ADJUST, id, mapOf("field" to field, "value" to value), outcome = "adjusted", at = now)
                    } else {
                        app.container.sensors.keepAdjust(field)
                        EventLog.record(db, EventType.RHYTHM_ADJUST, id, mapOf("field" to field), outcome = "kept", at = now)
                    }
                }
                InterventionNotifier.cancel(app, id)
                SensorWorker.enqueue(app)
                return
            }
            // Why he is home (HomeWhy): kept, so the day bends to it and the next guess learns from it.
            if (id.startsWith("home-why:")) {
                com.jarvis.app.brain.HomeWhy.Reason.of(response)?.let { reason ->
                    val nowZ = java.time.ZonedDateTime.now()
                    val slots = com.jarvis.app.brain.Announced.load(db, nowZ.toLocalDate(), now)
                    com.jarvis.app.brain.HomeWhy.record(app, reason, nowZ, com.jarvis.app.brain.OfferLearning.dayType(nowZ.toLocalDate(), slots))
                    EventLog.record(db, EventType.RHYTHM_ADJUST, id, mapOf("home_why" to reason.name), outcome = reason.action.response, at = now)
                }
                runCatching { db.interventionDao().respond(id, response, now) }
                InterventionNotifier.cancel(app, id)
                SensorWorker.enqueue(app)
                return
            }
            // "Is COSC 428 on today?" answered No class (roadmap M2): his own cancellation of that day's class, from the
            // card or the notification alike, which TODAY and HOME then show struck through with Undo.
            if (id.startsWith("class:") && response == InterventionAction.CLASS_OFF.response) {
                val parts = id.removePrefix("class:").split(':')
                val unit = parts.getOrNull(0)
                val date = parts.getOrNull(1)
                if (unit != null && date != null) {
                    val rowId =
                        db.scheduleChangeDao().put(
                            com.jarvis.app.data.local.ScheduleChangeRow(
                                unit = unit, kind = com.jarvis.app.brain.ScheduleChange.Kind.CANCELLED.name, date = date, time = null, venue = null,
                                source = "You", excerpt = "You said it is off.", confidence = 1.0, status = com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED,
                                createdAt = now, decidedAt = now,
                            ),
                        )
                    com.jarvis.app.brain.ClassChangeIntake.settle(db, rowId, now)
                    EventLog.record(db, EventType.SCHEDULE_CHANGE, "change:$rowId", mapOf("unit" to unit, "kind" to "CANCELLED", "date" to date, "via" to "him", "why" to "asked"), outcome = "accepted", at = now)
                }
                runCatching { db.interventionDao().respond(id, response, now) }
                InterventionNotifier.cancel(app, id)
                SensorWorker.enqueue(app)
                return
            }
            // A use for the free time: Take it puts it in his day (with a ring at its start), Not now drops it for today.
            if (id.startsWith("suggest:")) {
                val sid = id.removePrefix("suggest:")
                val ctx = runCatching { app.container.context.build() }.getOrNull()
                // The offer as he saw it when a fresh build no longer has it (audit 2 N11: the slot passed or the day was
                // replanned, and his Take was recorded as a decline, teaching Skye to stop offering it).
                val s = ctx?.suggestions?.firstOrNull { it.id == sid } ?: snapshot?.takeIf { it.id == sid }
                if (s == null && response == InterventionAction.ACCEPT.response) {
                    runCatching { db.interventionDao().respond(id, response, now) }
                    InterventionNotifier.cancel(app, id)
                    return
                }
                val day = s?.start?.toLocalDate() ?: java.time.LocalDate.now()
                // Every answer is evidence for next time (M3): the kind, the hour band, the kind of day.
                val kind = s?.kind ?: sid.substringBefore(':')
                val hour = s?.start?.hour ?: java.time.LocalTime.now().hour
                val dayType = com.jarvis.app.brain.OfferLearning.dayType(day, ctx?.slots.orEmpty())
                val decision = if (response == InterventionAction.ACCEPT.response && s != null) com.jarvis.app.brain.OfferLearning.TAKEN else com.jarvis.app.brain.OfferLearning.DECLINED
                EventLog.record(db, EventType.SUGGESTION_DECIDED, kind, com.jarvis.app.brain.OfferLearning.logged(kind, hour, dayType, decision, s?.title ?: sid), outcome = decision, at = now)
                if (response == InterventionAction.ACCEPT.response && s != null) {
                    com.jarvis.app.brain.DayOptimizer.take(app, s)
                    if (s.start.isAfter(java.time.ZonedDateTime.now().plusMinutes(5))) {
                        runCatching { LocalReminders.add(app.container, app, s.title + (s.place?.let { " · ${it.lowercase().replace('_', ' ')}" } ?: ""), s.start) }
                    }
                    EventLog.record(db, EventType.RHYTHM_ADJUST, id, mapOf("took" to s.title, "start" to s.start.toLocalTime().toString()), outcome = "taken", at = now)
                } else {
                    com.jarvis.app.brain.DayOptimizer.decline(app, sid, day)
                    EventLog.record(db, EventType.RHYTHM_ADJUST, id, mapOf("declined" to sid), outcome = "declined", at = now)
                }
                runCatching { db.interventionDao().respond(id, response, now) }
                InterventionNotifier.cancel(app, id)
                SensorWorker.enqueue(app)
                return
            }
            // "Applied — undo": Undo takes the change back and costs that person their trust; Keep is a yes.
            if (id.startsWith("applied:")) {
                val rowId = id.removePrefix("applied:").toLongOrNull()
                if (rowId != null) {
                    if (response == InterventionAction.UNDO.response) {
                        runCatching { db.scheduleChangeDao().decide(rowId, com.jarvis.app.data.local.ScheduleChangeRow.IGNORED, now) }
                        EventLog.record(db, EventType.SCHEDULE_CHANGE, "change:$rowId", mapOf("status" to "undone"), outcome = "undone", at = now)
                    }
                    com.jarvis.app.brain.Trust.forget(app, rowId)
                }
                runCatching { db.interventionDao().respond(id, response, now) }
                InterventionNotifier.cancel(app, id)
                SensorWorker.enqueue(app)
                return
            }
            if (id.startsWith("change:")) {
                val rowId = id.removePrefix("change:").toLongOrNull()
                if (rowId != null) {
                    val status = if (response == InterventionAction.ACCEPT.response) com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED else com.jarvis.app.data.local.ScheduleChangeRow.IGNORED
                    runCatching { db.scheduleChangeDao().decide(rowId, status, now) }
                    // A model's reading behind this card: his answer is its label (dual brain M4).
                    runCatching { app.container.labels.decided(rowId, status == com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED, now) }
                    // Accepted: an earlier word it contradicts is superseded, so the day bends one way.
                    if (status == com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED) com.jarvis.app.brain.ClassChangeIntake.settle(db, rowId, now)
                    // One event heard under several names: his answer to one is his answer to all.
                    com.jarvis.app.brain.ClassChangeIntake.closeTwins(db, rowId, now)
                    EventLog.record(db, EventType.SCHEDULE_CHANGE, id, mapOf("status" to status), outcome = status, at = now)
                }
                InterventionNotifier.cancel(app, id)
                SensorWorker.enqueue(app)
                return
            }
            // A planned slot he let pass (FollowThrough, 2026-11-16): his reason frees, keeps or drops the task.
            if (id.startsWith(com.jarvis.app.brain.FollowThrough.PREFIX)) {
                runCatching { com.jarvis.app.brain.DayTick.answer(app.container, app, id, response) }
                InterventionNotifier.cancel(app, id)
                SensorWorker.enqueue(app)
                return
            }
            // "Did you do it?": Done ticks the task (on the Dell too) or the habit; Not yet moves a task's due a day on.
            if (id.startsWith(com.jarvis.app.brain.CheckIns.PREFIX)) {
                com.jarvis.app.brain.CheckIns.answer(app, id)
                val rest = id.removePrefix(com.jarvis.app.brain.CheckIns.PREFIX)
                if (rest.startsWith("task:")) {
                    val title = rest.removePrefix("task:").substringBeforeLast(':')
                    if (response == InterventionAction.DONE.response) {
                        runCatching {
                            db.taskDao().pending().firstOrNull { it.title == title }?.let { t ->
                                db.taskDao().setStatus(t.id, "done")
                                app.container.outbox.queueTaskComplete(t.id)
                            }
                        }
                        com.jarvis.app.brain.CheckIns.clearDue(app, title)
                        EventLog.record(db, EventType.TASK_COMPLETED, title, mapOf("via" to "check-in"), outcome = "completed", at = now)
                    } else {
                        com.jarvis.app.brain.CheckIns.dueTasks(app)[title]?.let { com.jarvis.app.brain.CheckIns.setDue(app, title, it + 24 * 60 * 60_000L) }
                    }
                } else if (response == InterventionAction.DONE.response) {
                    EventLog.record(db, EventType.CHORE_DONE, rest.substringBeforeLast(':'), mapOf("via" to "check-in"), outcome = "done", at = now)
                }
            }
            // The watch gone quiet: Accept redials it.
            if (id.startsWith("body:watch-off:") && response == InterventionAction.ACCEPT.response) {
                runCatching { app.container.watch.relink() }
            }
            // An errand: Done ticks it; Not now keeps it quiet for a while.
            if (id.startsWith("errand:")) {
                val errandId = id.removePrefix("errand:")
                if (response == InterventionAction.DONE.response) runCatching { db.errandDao().done(errandId, now) } else runCatching { db.errandDao().nudged(errandId, now) }
            }
            runCatching { db.interventionDao().respond(id, response, now) }
            EventLog.record(db, EventType.INTERVENTION_RESPONSE, id, mapOf("response" to response), outcome = response, at = now)
            InterventionNotifier.cancel(app, id)
            // A swipe is not a decision about the class; anything else changes its state now.
            if (response != InterventionAction.DISMISS.response) SensorWorker.enqueue(app)
        }
    }
}
