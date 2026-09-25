package com.jarvis.app.brain

import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.sensors.SensorWorker
import java.time.LocalDate

/**
 * A message arrived: does it change the timetable? Runs [ClassChanges] over
 * the notification's title and text against the units the phone knows,
 * keeps the proposal (once per unit, kind and day), and asks the worker to
 * turn it into the card and the notification with Accept / Ignore. The
 * message text is read here and not kept; only the one sentence that said
 * so is stored, as the excerpt on the card.
 */
object ClassChangeIntake {
    private const val TAG = "jarvis.changes"

    suspend fun handle(app: JarvisApp, title: String, text: String, today: LocalDate = LocalDate.now()): ScheduleChange? {
        val db = app.container.database
        val timetable = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        if (timetable.isEmpty()) return null
        val accepted = runCatching { db.scheduleChangeDao().accepted(today.toString()) }.getOrDefault(emptyList())
        val slots = ClassChanges.withExtras(timetable, accepted, today)
        val change = ClassChanges.detect(title, text, slots, today) ?: return null
        return propose(app, change)
    }

    /**
     * Keep [change] as a proposal — once per unit, kind, day and what it says — and let the
     * worker raise its card. A change worked out elsewhere (a listing read line
     * by line) comes in here too, so every proposal is one kind of row.
     */
    suspend fun propose(app: JarvisApp, change: ScheduleChange): ScheduleChange? {
        val db = app.container.database
        val dao = db.scheduleChangeDao()
        // The same news twice is one card; a second, different word the same day
        // ("BSR 403" … then "venue will be SGT1") is news, not a duplicate.
        val same = dao.allSame(change.unit, change.kind.name, change.date.toString())
        if (same.any { it.venue == change.venue && it.time == change.time?.toString() }) {
            Log.i(TAG, "already have ${change.kind} for ${change.unit} on ${change.date}")
            return change
        }
        val now = System.currentTimeMillis()
        val id =
            dao.put(
                ScheduleChangeRow(
                    unit = change.unit,
                    kind = change.kind.name,
                    date = change.date.toString(),
                    time = change.time?.toString(),
                    venue = change.venue,
                    source = change.source,
                    excerpt = change.excerpt,
                    confidence = change.confidence,
                    status = ScheduleChangeRow.PROPOSED,
                    createdAt = now,
                    decidedAt = null,
                )
            )
        EventLog.record(db, EventType.SCHEDULE_CHANGE, "change:$id", mapOf("unit" to change.unit, "kind" to change.kind.name, "date" to change.date.toString(), "confidence" to change.confidence), at = now)
        Log.i(TAG, "proposed ${change.kind} for ${change.unit} on ${change.date} from ${change.source}")
        SensorWorker.enqueue(app)
        return change
    }
}
