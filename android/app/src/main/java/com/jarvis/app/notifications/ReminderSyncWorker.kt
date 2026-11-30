package com.jarvis.app.notifications

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedCourse
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ReminderEventEntity
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

/**
 * Pulls the reminder window and re-arms the alarms.
 *
 * Runs periodically and whenever connectivity returns. The window is 14 days,
 * so a phone that goes a week without reaching the server still has alarms for
 * every class in that week — which is the point.
 */
class ReminderSyncWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as JarvisApp
        val container = app.container
        return try {
            val token = container.settings.token.first()
            if (token.isBlank()) {
                Log.i(ReminderScheduler.TAG, "no token yet; skipping reminder sync")
                return Result.success()
            }
            val api = container.api(container.settings.baseUrl.first())
            val window = api.reminderWindow("Bearer $token", HORIZON_DAYS)

            val rows =
                window.events.map { event ->
                    ReminderEventEntity(
                        id = event.id,
                        alarmId = event.alarmId,
                        kind = event.kind,
                        channel = event.channel,
                        fireAt = Instant.parse(event.fireAt).toEpochMilli(),
                        title = event.title,
                        body = event.body,
                        exact = event.exact,
                        deepLink = event.deepLink,
                    )
                }

            // Cache the semester too, so Today answers offline.
            val academic = container.database.academicDao()
            val courses =
                api.courses("Bearer $token").map {
                    CachedCourse(it.id, it.code, it.title, it.semester, it.lecturer)
                }
            // An empty or reset Dell is not news that his week is empty (2026-10-27: the reinstalled Dell came back with
            // no database, and the next sync would have wiped the phone's timetable, CATs and class alarms). A full
            // cache is never replaced by an empty answer; the Dell is seeded instead.
            if (com.jarvis.app.data.sync.EmptyDell.keepLocal(courses.size, academic.courses().size + academic.slots().size)) {
                Log.w(ReminderScheduler.TAG, "the Dell has no courses but the phone does; keeping the phone's copy")
                return Result.success()
            }
            academic
                .replaceAll(
                    courses = courses,
                    slots =
                        api.timetable("Bearer $token").map {
                            CachedSlot(
                                id = it.id,
                                courseId = it.courseId,
                                courseCode = it.courseCode,
                                courseTitle = it.courseTitle,
                                weekday = it.weekday,
                                startTime = it.startTime.take(5),
                                endTime = it.endTime.take(5),
                                venue = it.venue,
                                tz = it.tz,
                            )
                        }.let { dell -> if (com.jarvis.app.data.sync.EmptyDell.keepLocal(dell.size, academic.slots().size)) academic.slots() else dell },
                    // Each kind on its own (audit 2 N12; the assessment's "a failed sync doesn't discard the user's data"): a
                    // Dell re-seeded with the timetable but not yet the CATs keeps the phone's CATs.
                    assessments =
                        api.assessments("Bearer $token").map {
                            CachedAssessment(
                                id = it.id,
                                courseCode = it.courseCode,
                                kind = it.kind,
                                title = it.title,
                                assessmentDate = it.assessmentDate,
                                dueTime = it.dueTime,
                                weight = it.weight,
                            )
                        }.let { dell ->
                            if (com.jarvis.app.data.sync.EmptyDell.keepLocal(dell.size, academic.assessments().size)) return@let academic.assessments()
                            // The phone's own copies of CATs still on their way to the Dell stay (audit 2 N6).
                            val queued = runCatching { container.outbox.queuedAssessmentIds() }.getOrDefault(emptySet())
                            dell + academic.assessments().filter { it.id in queued }
                        },
                )

            val dao = container.database.reminderDao()
            // A Dell that has lost its reminders (a reset) does not cancel the alarms it had made: they stay until it has some.
            val dellMade = dao.all().filter { it.kind == "reminder" && !it.id.startsWith(com.jarvis.app.data.local.ReminderDao.LOCAL_PREFIX) }
            val kept = if (com.jarvis.app.data.sync.EmptyDell.keepLocal(rows.count { it.kind == "reminder" }, dellMade.size)) rows + dellMade.filter { d -> rows.none { it.id == d.id } } else rows
            val removed = dao.replaceWindow(kept, window.events.mapNotNull { it.clientEventId }.toSet())
            NotificationChannels.ensure(applicationContext)
            val armed = ReminderScheduler(applicationContext).rebuild(dao, cancelled = removed)
            Log.i(ReminderScheduler.TAG, "sync: ${rows.size} cached, $armed armed")
            // Copies of one reminder, and lines the old parser broke, go here and on the Dell (2026-10-09).
            for (extra in ReminderDedupe.extras(dao.all())) {
                runCatching { LocalReminders.remove(container, applicationContext, extra) }
                Log.i(ReminderScheduler.TAG, "removed a copy: ${extra.id}")
            }
            // The Dell's window brings back its ring for a class moved on the phone (2026-12-01: "COSC 472 at 07:00" came
            // back on every sync after the class moved to 10:30): take it down again in the same breath, before it can ring.
            runCatching { MovedClassRings.reconcile(applicationContext as com.jarvis.app.JarvisApp) }
            Result.success()
        } catch (e: Exception) {
            // The cache and its alarms are untouched on failure — an unreachable
            // server must never cost the user reminders they already have.
            Log.w(ReminderScheduler.TAG, "reminder sync failed; keeping cached window", e)
            Result.retry()
        }
    }

    companion object {
        const val HORIZON_DAYS = 14
        private const val PERIODIC = "jarvis-reminder-sync"
        private const val ONE_SHOT = "jarvis-reminder-sync-now"

        private val constraints =
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Periodic refresh; also re-runs when connectivity returns. */
        fun schedulePeriodic(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<ReminderSyncWorker>(6, TimeUnit.HOURS)
                    .setConstraints(constraints)
                    .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** Sync now — on app open, after editing the timetable, and after boot. */
        fun enqueue(context: Context) {
            val request =
                OneTimeWorkRequestBuilder<ReminderSyncWorker>()
                    .setConstraints(constraints)
                    .build()
            WorkManager.getInstance(context)
                // Appended, not replaced (2026-09-29): REPLACE cancelled the sync already running
                // ("reminder sync failed … Job was cancelled" at every start); the next one follows it.
                .enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
