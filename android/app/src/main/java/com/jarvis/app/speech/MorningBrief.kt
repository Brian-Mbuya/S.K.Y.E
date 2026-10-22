package com.jarvis.app.speech

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.R
import com.jarvis.app.notifications.NotificationChannels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The morning brief, recorded by what he heard (2026-10-19, Brian's pack, brief 02). Until now the day was marked
 * "briefed" before a word was said, so a speech engine that failed after that left a morning briefed and silent. Now:
 *
 *  - once per awake day ([com.jarvis.app.brain.DayReference]), after he turns the wake alarm off, never instead of it;
 *  - the day is done only when the engine says the line was spoken (onDone); a failure is written down with its reason,
 *    the brief is posted as text instead, and one more try is allowed that day;
 *  - voice off is `skipped_voice_off`, in class it is text only — nothing pretends it spoke;
 *  - if the day cannot be read, a short safe line is said instead of nothing.
 *
 * The words are the phone's own ([com.jarvis.app.brain.Briefing.morning]): no Dell, no model on the way.
 */
object MorningBrief {
    const val TRIES = 2
    const val QUEUED = "queued"
    const val SPEAKING = "speaking"
    const val SPOKEN = "spoken"
    const val FAILED = "failed"
    const val SKIPPED_VOICE_OFF = "skipped_voice_off"
    const val TEXT_IN_CLASS = "text only (in a quiet place)"

    const val FALLBACK = "Good morning. I couldn't load your full briefing. Open Skye to check today's plan."

    private const val PREFS = "jarvis_voice"
    private const val NOTE_ID = 0x5b1e

    data class Last(val day: String, val state: String, val at: Long, val why: String?)

    fun last(context: Context): Last? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = p.getString("brief_day", null) ?: return null
        return Last(day, p.getString("brief_state", "") ?: "", p.getLong("brief_at", 0L), p.getString("brief_why", null))
    }

    private fun record(context: Context, day: String, state: String, why: String? = null) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("brief_day", day).putString("brief_state", state).putLong("brief_at", System.currentTimeMillis()).putString("brief_why", why).apply()
    }

    /** After the wake alarm is turned off. Returns at once; the speaking happens on its own. */
    fun deliver(app: JarvisApp) {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = com.jarvis.app.brain.DayReference.now(app).today.toString()
        if (!Voice.enabled(app)) return record(app, day, SKIPPED_VOICE_OFF)
        if (p.getString("briefed_on", null) == day) return
        val tries = p.getInt("tries:$day", 0)
        if (tries >= TRIES) return
        p.edit().putInt("tries:$day", tries + 1).apply()
        CoroutineScope(Dispatchers.IO).launch {
            // The greeting and the time from code; the rest in J.A.R.V.I.S.'s words when the phone's model wrote them for
            // exactly today's facts and the check passed them (roadmap M6), else the template.
            val brief =
                runCatching {
                    val ctx = app.container.context.build()
                    val facts = com.jarvis.app.brain.Briefing.morningBody(ctx)
                    com.jarvis.app.brain.Briefing.assemble(ctx, com.jarvis.app.ai.BriefWriter.written(app, ctx.now.toLocalDate(), facts) ?: facts)
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: FALLBACK
            // The news that could change his day (2026-10-20), after his own day.
            val text = listOfNotNull(brief, com.jarvis.app.ai.WorldNow.briefLine(com.jarvis.app.ai.WorldNow.news(app))).joinToString(" ")
            if (runCatching { com.jarvis.app.notifications.ClassMode.quietNow(app) }.getOrDefault(false)) {
                record(app, day, TEXT_IN_CLASS)
                asText(app, text)
                return@launch
            }
            record(app, day, QUEUED)
            Voice.say(app, text, freshMs = 3 * 60_000L) { state, why ->
                when (state) {
                    Voice.State.QUEUED -> Unit
                    Voice.State.SPEAKING -> record(app, day, SPEAKING)
                    Voice.State.SPOKEN -> {
                        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("briefed_on", day).apply()
                        record(app, day, SPOKEN)
                    }
                    Voice.State.FAILED, Voice.State.DROPPED -> {
                        record(app, day, FAILED, why)
                        asText(app, text)
                    }
                }
            }
        }
    }

    /** The brief as a notification, when it could not be said (or should not be, in class). */
    fun asText(context: Context, text: String) {
        runCatching {
            NotificationChannels.ensure(context)
            val n =
                NotificationCompat.Builder(context, NotificationChannels.JARVIS)
                    .setSmallIcon(R.drawable.ic_stat_jarvis)
                    .setContentTitle("Good morning")
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .build()
            NotificationManagerCompat.from(context).notify(NOTE_ID, n)
        }
    }
}
