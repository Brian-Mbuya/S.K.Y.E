package com.jarvis.app.capture

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.GymSession
import com.jarvis.app.data.local.WorkoutRow
import com.jarvis.app.launcher.AppCatalog
import com.jarvis.app.notifications.AlarmService
import com.jarvis.app.notifications.InterventionReceiver
import com.jarvis.app.notifications.LocalReminders
import com.jarvis.app.watch.WatchControls
import com.jarvis.app.watch.WatchLine
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first

/**
 * Carries out a [Command] (2026-09-24, §19, §25) — the deterministic action
 * layer every instruction goes through, typed today, a model's tomorrow.
 * Returns the line to show, or null to hand the words to the capture parser
 * (a reminder, a deadline, a task; or an "open" that named no app).
 *
 * Every command here is safe on its own: nothing sends a message, spends
 * money, or deletes anything but a timer he set. Each run is logged with its
 * name and tier, never its words.
 */
object CommandRunner {
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    suspend fun run(context: Context, command: Command): String? {
        val app = context.applicationContext as? JarvisApp ?: return null
        val container = app.container
        val result: String? =
            when (command) {
                is Command.Capture -> null
                Command.WhatsNext -> WatchLine.whatsNext(container.context.build())
                // Where things stand, said out loud when he lets Jarvis speak — and shown either way.
                Command.Status ->
                    com.jarvis.app.brain.Briefing.status(container.context.build()).also {
                        if (com.jarvis.app.speech.Voice.enabled(app)) com.jarvis.app.speech.Voice.say(app, it)
                    }
                Command.Snooze -> {
                    val ringing = AlarmService.ringing.value
                    val live = WatchControls.live(container.context.build().interventions)
                    when {
                        ringing != null -> { AlarmService.snooze(app); "Snoozed." }
                        live?.snoozable == true -> { InterventionReceiver.respond(app, live.id, "snoozed"); "Not now — noted." }
                        else -> "Nothing to snooze."
                    }
                }
                Command.Done -> {
                    val live = WatchControls.live(container.context.build().interventions)
                    val primary = live?.primary
                    if (live != null && primary != null) {
                        InterventionReceiver.respond(app, live.id, primary)
                        if (primary == "going") "On your way — Jarvis will stop nagging." else "Done."
                    } else {
                        "Nothing is waiting on an answer."
                    }
                }
                is Command.Timer -> {
                    val at = ZonedDateTime.now().plusMinutes(command.minutes.toLong())
                    LocalReminders.add(container, context, "Timer — ${command.minutes} min", at)
                    "Timer set — rings at ${at.format(CLOCK)}."
                }
                is Command.Gym -> gym(container, command.start)
                is Command.OpenApp -> {
                    val apps = runCatching { AppCatalog.load(context, 1) }.getOrDefault(emptyList())
                    val label = Commands.bestMatch(command.query, apps.map { it.label })
                    val entry = apps.firstOrNull { it.label == label }
                    if (entry == null) null else { AppCatalog.launch(context, entry); "Opening ${entry.label}." }
                }
                is Command.Navigate -> navigate(context, container, command.place)
                Command.FindWatch ->
                    if (container.watch.linked) { container.watch.buzz(); "Buzzing the watch." }
                    else "The watch is not linked right now — Jarvis is redialling it."
                is Command.Media -> {
                    val code =
                        when (command.key) {
                            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                            else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                        }
                    val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    audio?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                    audio?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                    "Done."
                }
            }
        if (command !is Command.Capture) {
            EventLog.record(
                container.database, EventType.COMMAND_RUN, Commands.toJson(command)["command"]?.toString()?.trim('"'),
                mapOf("tier" to command.tier.name, "result" to if (result == null) "fell_through" else "done"),
            )
        }
        return result
    }

    /** Today's session, started or finished by word — the same row the gym card ticks. */
    private suspend fun gym(container: com.jarvis.app.di.AppContainer, start: Boolean): String {
        val db = container.database
        val now = ZonedDateTime.now()
        val date = now.toLocalDate()
        val nowMs = now.toInstant().toEpochMilli()
        val existing = db.workoutDao().byDate(date.toString())
        val workout = container.context.build(now).workout
        return if (start) {
            if (existing?.startedAt != null) return "Already under way since ${java.time.Instant.ofEpochMilli(existing.startedAt).atZone(now.zone).format(CLOCK)}."
            val row =
                workout?.let { GymSession.record(existing, date, it, emptySet(), emptySet(), nowMs) }
                    ?: WorkoutRow(date.toString(), "Workout", 0, "", "", nowMs, null)
            db.workoutDao().put(row)
            EventLog.record(db, EventType.GYM_STARTED, date.toString(), mapOf("workout" to row.name, "via" to "command"), at = nowMs)
            "Gym session started — ${row.name}."
        } else {
            val row = existing?.takeIf { it.startedAt != null } ?: return "No session started today."
            db.workoutDao().put(row.copy(endedAt = row.endedAt ?: nowMs))
            EventLog.record(db, EventType.GYM_COMPLETED, date.toString(), mapOf("workout" to row.name, "via" to "command"), at = nowMs)
            "Gym session ended — ${((nowMs - row.startedAt!!) / 60_000L)} min."
        }
    }

    /** Directions to a place he named on the map; never a guess at an address. */
    private suspend fun navigate(context: Context, container: com.jarvis.app.di.AppContainer, place: String): String {
        val spots = runCatching { container.sensors.spots.first() }.getOrDefault(emptyList())
        val byName = spots.associateBy { it.label }
        val label = Commands.bestMatch(place, spots.map { it.label }) ?: Commands.bestMatch(place, spots.map { it.place.lowercase() })?.let { p -> spots.first { it.place.lowercase() == p }.label }
        val spot = label?.let { byName[it] } ?: return "I don't know where “$place” is yet — name it on the map in Settings → Places."
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${spot.lat},${spot.lon}&mode=w")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:${spot.lat},${spot.lon}?q=${spot.lat},${spot.lon}(${Uri.encode(spot.label)})")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { context.startActivity(nav) }.isSuccess || runCatching { context.startActivity(geo) }.isSuccess
        return if (opened) "Directions to ${spot.label}." else "No maps app to open."
    }
}
