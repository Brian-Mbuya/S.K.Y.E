package com.jarvis.app.brain

import android.util.Log
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.JarvisDatabase
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** The vocabulary of the event store. A string, not an enum, so a newer build's events still read. */
object EventType {
    const val LOCATION_CHANGED = "LocationChanged"
    const val WIFI_CHANGED = "WifiChanged"
    const val PLACE_CHANGED = "PlaceChanged"
    const val SCREEN_ON = "ScreenOn"
    const val SCREEN_OFF = "ScreenOff"
    const val APP_OPENED = "AppOpened"
    const val NOTIFICATION_RECEIVED = "NotificationReceived"
    const val NOTIFICATION_OPENED = "NotificationOpened"
    const val NOTIFICATION_DISMISSED = "NotificationDismissed"
    const val REMINDER_SHOWN = "ReminderShown"
    const val REMINDER_SNOOZED = "ReminderSnoozed"
    const val REMINDER_DISMISSED = "ReminderDismissed"
    const val REMINDER_COMPLETED = "ReminderCompleted"
    const val REMINDER_MISSED = "ReminderMissed"
    const val REMINDER_CREATED = "ReminderCreated"
    const val REMINDER_CANCELLED = "ReminderCancelled"
    const val TASK_CREATED = "TaskCreated"
    const val TASK_COMPLETED = "TaskCompleted"
    const val TASK_SKIPPED = "TaskSkipped"
    const val TASK_MISSED = "TaskMissed"
    const val CLASS_STATE = "ClassState"
    const val CLASS_APPROACHING = "ClassApproaching"
    const val LEFT_PLACE = "LeftPlace"
    const val ARRIVED_PLACE = "ArrivedPlace"
    const val BATTERY_LOW = "BatteryLow"
    const val CHARGING_STARTED = "ChargingStarted"
    const val CHARGING_STOPPED = "ChargingStopped"
    const val MONEY_TRANSACTION = "MoneyTransaction"
    const val BUDGET_BAND = "BudgetBand"
    const val GYM_STARTED = "GymStarted"
    const val GYM_EXERCISE = "GymExercise"
    const val GYM_COMPLETED = "GymCompleted"
    const val WATCH_CONNECTED = "WatchConnected"
    const val WATCH_DATA = "WatchDataReceived"
    const val INTERVENTION_SHOWN = "InterventionShown"
    const val INTERVENTION_RESPONSE = "UserInterventionResponse"
    const val JARVIS_SPOKE = "JarvisSpoke"
    const val PLACE_CANDIDATE = "PlaceCandidate"
    const val PLACE_NAMED = "PlaceNamed"
    const val SCHEDULE_CHANGE = "ScheduleChange"
    const val CHORE_DONE = "ChoreDone"
    const val BRIEF_SHOWN = "BriefShown"
    const val RHYTHM_ADJUST = "RhythmAdjust"

    // The fused-read loop (2026-09-22): candidates carry confidence; a suppressed
    // intervention is an outcome ("made irrelevant by context"); predictions and
    // their verdicts feed the accuracy log.
    const val SLEEP_CANDIDATE = "SleepCandidate"
    const val WAKE_CANDIDATE = "WakeCandidate"
    const val INTERVENTION_SUPPRESSED = "InterventionSuppressed"

    /** The policy held an intervention for a better moment; it is still owed (refId is the intervention). */
    const val INTERVENTION_DEFERRED = "InterventionDeferred"

    /**
     * A non-class, non-budget intervention changed state (the gym block, the brief,
     * a proposed change). These were logged as [CLASS_STATE] until 2026-09-24, which
     * put gym outcomes into the class tally.
     */
    const val INTERVENTION_STATE = "InterventionState"
    const val PREDICTION_CREATED = "PredictionCreated"
    const val PREDICTION_CONFIRMED = "PredictionConfirmed"
    const val PREDICTION_WRONG = "PredictionWrong"
    /** A kind of prediction was wrong three times running and was reviewed (refId = the kind; 2026-10-09). */
    const val PREDICTION_REVIEWED = "PredictionReviewed"
    /** He took or turned down one of the day's offers (refId = its kind; the hour band and kind of day, M3). */
    const val SUGGESTION_DECIDED = "SuggestionDecided"
    /** He dropped a calendar occurrence from his day, or put it back (refId = its key; 2026-10-19). */
    const val EVENT_DROPPED = "EventDropped"
    /** A button on the watch did something: dismissed an alarm, asked what is next. */
    const val WATCH_ACTION = "WatchAction"

    /** Someone in a class group said a class of his is on ("4pm class iko"); refId is the class occurrence. */
    const val CLASS_CONFIRMED = "ClassConfirmed"

    /** Someone said a class's room or time is not settled yet ("venue TBA"): it rides on the class's card. */
    const val CLASS_UNSETTLED = "ClassUnsettled"

    /** A message was read and given a kind (refId is the message id). */
    const val MESSAGE_READ = "MessageRead"

    /** The P4 said a message was not a task (2026-11-04). */
    const val TASK_DECLINED = "TaskDeclined"

    /** He renamed a task a message made: how the P4 learns to name (2026-11-04). */
    const val TASK_RENAMED = "TaskRenamed"

    /** A message could not be read (refId is the message id; context: the app, the stage, the error class). */
    const val MESSAGE_FAILED = "MessageFailed"

    // Self-healing (brain/Watchdog.kt): refId is the RecoveryAction, context names the check.
    const val RECOVERY_ATTEMPTED = "RecoveryAttempted"
    const val RECOVERY_VERIFIED = "RecoveryVerified"
    const val RECOVERY_FAILED = "RecoveryFailed"
    /** Told him: it needs him, or the attempts did not fix it (refId is the check). */
    const val RECOVERY_ESCALATED = "RecoveryEscalated"
    /** An escalated problem is gone, whatever fixed it. */
    const val RECOVERY_CLEARED = "RecoveryCleared"

    /** A typed (or, later, a model's) command was carried out; refId is its name, never its words. */
    const val COMMAND_RUN = "CommandRun"

    /** The Dell refused a queued write for good (a 4xx that is not about signing in): refId is its type, the code in context. */
    const val OUTBOX_DROPPED = "OutboxDropped"
    /** A recurring block judged against what was observed, once, when its day was done (§5.5). */
    const val BLOCK_JUDGED = "BlockJudged"
    /** One of the phone's settings, set on his word, with what it was and what it is now (PhoneSettings, 2026-10-28). */
    const val SETTING_CHANGED = "SettingChanged"
    /** His answer to a recommendation on a Comms Line: snoozed or not useful (spec §8, rec_feedback). */
    const val REC_FEEDBACK = "RecFeedback"

    /** Something Skye did by herself, with the sentence she says about it ([SkyeLog], 2026-11-16). */
    const val SKYE_ACTED = "SkyeActed"

    /** He told Skye what he is doing ("gym", "gaming", "cooking"), from the bar ([com.jarvis.app.ai.BarHead], 2026-11-19). */
    const val SAID_DOING = "SaidDoing"

    /** He took one of her acts back: the plainest label, "that was wrong". */
    const val SKYE_UNDONE = "SkyeUndone"

    /** The one ledger's hourly self-check found something new, or found the old places agreeing ([ThingsShadow]). */
    const val LEDGER_CHECK = "LedgerCheck"
}

/**
 * Reads the small JSON snapshot an [EventRow] carries. One reader for every
 * engine that learns from the log, so a malformed row is skipped the same way
 * everywhere. Pure.
 */
object EventFields {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    fun obj(row: EventRow): JsonObject? = row.context?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    fun string(row: EventRow, key: String): String? = (obj(row)?.get(key) as? JsonPrimitive)?.contentOrNull

    fun double(row: EventRow, key: String): Double? = (obj(row)?.get(key) as? JsonPrimitive)?.doubleOrNull

    fun long(row: EventRow, key: String): Long? = (obj(row)?.get(key) as? JsonPrimitive)?.longOrNull
}

/**
 * The central event store (pre-LLM upgrade §8). Every thing that happens
 * — to the phone, to a reminder, to a task, to him — is one row with a
 * timestamp, a type, what it was about, a small context snapshot and, once
 * known, an outcome. The engines learn from it; a model, later, reads it.
 *
 * Writes never throw: a failed log line must not stop the alarm it was
 * describing.
 */
object EventLog {
    private const val TAG = "jarvis.events"
    private const val KEEP_DAYS = 120L

    suspend fun record(
        db: JarvisDatabase,
        type: String,
        refId: String? = null,
        context: Map<String, Any?> = emptyMap(),
        outcome: String? = null,
        at: Long = System.currentTimeMillis(),
    ) {
        runCatching {
            db.eventDao().put(EventRow(at = at, type = type, refId = refId, context = json(context).takeIf { context.isNotEmpty() }, outcome = outcome))
        }.onFailure {
            Log.w(TAG, "could not record $type", it)
            refused.addLast(System.currentTimeMillis())
            while (refused.size > 100) refused.pollFirst()
        }
    }

    /** When writes were refused, oldest first — the watchdog's database check (§20). */
    private val refused = java.util.concurrent.ConcurrentLinkedDeque<Long>()

    /** How many writes the database refused since [sinceMs]. */
    fun refusedSince(sinceMs: Long): Int = refused.count { it >= sinceMs }

    suspend fun prune(db: JarvisDatabase, now: Long = System.currentTimeMillis()) {
        runCatching { db.eventDao().prune(now - KEEP_DAYS * 86_400_000L) }
    }

    /** A flat map as a JSON object; nulls are dropped. */
    fun json(values: Map<String, Any?>): String =
        JsonObject(
            values.filterValues { it != null }.mapValues { (_, v) ->
                when (v) {
                    is Number -> JsonPrimitive(v)
                    is Boolean -> JsonPrimitive(v)
                    else -> JsonPrimitive(v.toString())
                }
            }
        ).toString()
}
