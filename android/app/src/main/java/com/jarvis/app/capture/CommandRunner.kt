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
import com.jarvis.app.reasoning.JarvisTools
import com.jarvis.app.reasoning.Origin
import com.jarvis.app.reasoning.ToolCall
import com.jarvis.app.reasoning.ToolResult
import com.jarvis.app.watch.WatchControls
import com.jarvis.app.watch.WatchLine
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first

/**
 * Carries out a [Command] (2026-09-24, §19, §25): what the phone does for each of the
 * closed commands. Since the pre-LLM hardening (2026-09-25) every command reaches here
 * through the executor ([com.jarvis.app.reasoning.DeterministicExecutor]), which decides
 * whether it may run, keeps a repeat from running twice, and logs every attempt. Here the
 * command is done, and what happened is reported as it was: done, nothing to do, or
 * could not.
 *
 * Every command here is safe on its own: nothing sends a message, spends money, or
 * deletes anything but a timer he set.
 */
object CommandRunner {
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    /**
     * The line to show for [command], through the executor as his own act, or null to hand
     * the words to the capture parser (a reminder, a deadline, a task; or an "open" that
     * named no app).
     */
    suspend fun run(context: Context, command: Command): String? {
        val app = context.applicationContext as? JarvisApp ?: return null
        val call = JarvisTools.of(command) ?: return null
        val result = app.container.executor.execute(call, Origin.USER)
        return if (result.status == ToolResult.Status.NOT_A_TOOL) null else result.message
    }

    /** What the phone does for [command], and what came of it. */
    suspend fun perform(app: JarvisApp, command: Command): ToolResult {
        val context: Context = app
        val container = app.container
        fun done(message: String, undo: ToolCall? = null) = ToolResult(ToolResult.Status.DONE, message, undo)
        fun nothing(message: String) = ToolResult(ToolResult.Status.NO_OP, message)
        return when (command) {
            is Command.Capture -> ToolResult(ToolResult.Status.NOT_A_TOOL, "For the capture parser.")
            Command.WhatsNext -> done(WatchLine.whatsNext(container.context.build()))
            // Where things stand, shown (no voice, 2026-11-21).
            Command.Status -> done(com.jarvis.app.brain.Briefing.status(container.context.build()))
            Command.Snooze -> {
                val ringing = AlarmService.ringing.value
                val live = WatchControls.live(container.context.build().interventions)
                when {
                    ringing != null -> { AlarmService.snooze(app); done("Snoozed.") }
                    live?.snoozable == true -> { InterventionReceiver.respond(app, live.id, "snoozed"); done("Not now — noted.") }
                    else -> nothing("Nothing to snooze.")
                }
            }
            Command.Done -> {
                val live = WatchControls.live(container.context.build().interventions)
                val primary = live?.primary
                if (live != null && primary != null) {
                    InterventionReceiver.respond(app, live.id, primary)
                    done(if (primary == "going") "On your way — Skye will stop nagging." else "Done.")
                } else {
                    nothing("Nothing is waiting on an answer.")
                }
            }
            is Command.Timer -> {
                // The Clock app runs it (2026-11-21, Brian: the phone already does that): its own timer screen and sound.
                if (com.jarvis.app.control.PhoneApps.timer(context, command.minutes)) {
                    done("Timer started in your Clock app — ${command.minutes} min.")
                } else {
                    val at = ZonedDateTime.now().plusMinutes(command.minutes.toLong())
                    val row = LocalReminders.add(container, context, "Timer — ${command.minutes} min", at)
                    done("No Clock app took it; Skye reminds you at ${at.format(CLOCK)}.", undo = ToolCall("remove_reminder", mapOf("reminder_id" to row.id)))
                }
            }
            is Command.Gym -> gym(container, command.start)
            is Command.OpenApp -> {
                val apps = runCatching { AppCatalog.load(context, 1) }.getOrDefault(emptyList())
                val label = Commands.bestMatch(command.query, apps.map { it.label })
                val entry = apps.firstOrNull { it.label == label }
                // No app by that name: the words go to the capture parser, as they always did.
                // An app's name (one word, "open whatsapp") that is not on the phone is said so, not saved as a task
                // called "open whatsapp" (2026-10-12, the emulator's TODAY).
                if (entry == null && !command.query.trim().contains(' ')) ToolResult(ToolResult.Status.FAILED, "No app called “${command.query}” on this phone.")
                else if (entry == null) ToolResult(ToolResult.Status.NOT_A_TOOL, "No app called “${command.query}”.")
                else if (runCatching { AppCatalog.launch(context, entry) }.isSuccess) done("Opening ${entry.label}.")
                else ToolResult(ToolResult.Status.FAILED, "${entry.label} would not open.")
            }
            is Command.Navigate -> navigate(context, container, command.place)
            Command.FindWatch ->
                if (container.watch.linked) { container.watch.buzz(); done("Buzzing the watch.") }
                else ToolResult(ToolResult.Status.FAILED, "The watch is not linked right now — Skye is redialling it.")
            is Command.Media -> {
                val code =
                    when (command.key) {
                        "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                        "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                        "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                        else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    }
                val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return ToolResult(ToolResult.Status.FAILED, "No audio on this phone to control.")
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                done("Done.")
            }
            is Command.Phone -> {
                val hands = hands() ?: return off()
                if (hands.global(command.key)) done("Done.") else ToolResult(ToolResult.Status.FAILED, "The phone wouldn't do that.")
            }
            is Command.Setting -> {
                val what = com.jarvis.app.control.PhoneSettings.label(command.key, command.value)
                when (val o = com.jarvis.app.control.PhoneSettings.apply(app, command.key, command.value)) {
                    is com.jarvis.app.control.PhoneSettings.Outcome.Set -> {
                        EventLog.record(container.database, EventType.SETTING_CHANGED, command.key, mapOf("before" to o.before, "after" to o.after, "via" to "him"), outcome = "set")
                        done("Done — $what.")
                    }
                    is com.jarvis.app.control.PhoneSettings.Outcome.NeedsGrant ->
                        ToolResult(ToolResult.Status.FAILED, "Skye needs “${o.what}” for that. Its page is open: turn it on for Skye, then say it again.")
                    is com.jarvis.app.control.PhoneSettings.Outcome.DidNotTake -> {
                        EventLog.record(container.database, EventType.SETTING_CHANGED, command.key, mapOf("asked" to o.asked, "read" to o.read, "via" to "him"), outcome = "did_not_take")
                        ToolResult(ToolResult.Status.FAILED, "The phone didn't keep $what (it reads ${o.read ?: "nothing"}).")
                    }
                }
            }
            is Command.Tap -> {
                val hands = hands() ?: return off()
                hands.tap(command.label)?.let { done("Pressed “$it”.") } ?: nothing("Nothing on the screen says “${command.label}”.")
            }
            is Command.Type -> {
                val hands = hands() ?: return off()
                if (hands.type(command.text)) done("Typed.") else nothing("There's no box to type into on the screen.")
            }
            is Command.Scroll -> {
                val hands = hands() ?: return off()
                if (hands.scroll(command.down)) done("Scrolled.") else nothing("Nothing on the screen scrolls.")
            }
            Command.ReadScreen -> {
                val hands = hands() ?: return off()
                val (pkg, lines) = hands.read() ?: return nothing("I can't see the screen just now.")
                val name = runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                if (lines.isEmpty()) nothing("$name shows no words.") else done("On $name:\n" + lines.take(15).joinToString("\n"))
            }
            is Command.Reply -> {
                // Only ever reached through his yes ([JarvisTools.ALWAYS_ASK]): the chat was made exact when asked.
                val (chat, words) = com.jarvis.app.control.Replies.resolve(command.who, command.text) ?: return nothing("That chat's reply box has gone (the notification was cleared), sir.")
                if (com.jarvis.app.control.Replies.send(context, chat, words)) done("Sent to ${chat.name}.") else ToolResult(ToolResult.Status.FAILED, "${com.jarvis.app.control.Replies.appName(chat.app)} wouldn't take the reply.")
            }
        }
    }

    private fun hands(): com.jarvis.app.control.HandsService? = com.jarvis.app.control.HandsService.live()

    private fun off() = ToolResult(ToolResult.Status.FAILED, "My hands are off, sir: turn on Skye in the phone's Accessibility settings (Settings → App control).")

    /** Today's session, started or finished by word — the same row the gym card ticks. */
    private suspend fun gym(container: com.jarvis.app.di.AppContainer, start: Boolean): ToolResult {
        val db = container.database
        val now = ZonedDateTime.now()
        val date = now.toLocalDate()
        val nowMs = now.toInstant().toEpochMilli()
        val existing = db.workoutDao().byDate(date.toString())
        val workout = container.context.build(now).workout
        return if (start) {
            if (existing?.startedAt != null) return ToolResult(ToolResult.Status.NO_OP, "Already under way since ${java.time.Instant.ofEpochMilli(existing.startedAt).atZone(now.zone).format(CLOCK)}.")
            val row =
                workout?.let { GymSession.record(existing, date, it, emptySet(), emptySet(), nowMs) }
                    ?: WorkoutRow(date.toString(), "Workout", 0, "", "", nowMs, null)
            db.workoutDao().put(row)
            EventLog.record(db, EventType.GYM_STARTED, date.toString(), mapOf("workout" to row.name, "via" to "command"), at = nowMs)
            ToolResult(ToolResult.Status.DONE, "Gym session started — ${row.name}.")
        } else {
            val row = existing?.takeIf { it.startedAt != null } ?: return ToolResult(ToolResult.Status.NO_OP, "No session started today.")
            db.workoutDao().put(row.copy(endedAt = row.endedAt ?: nowMs))
            EventLog.record(db, EventType.GYM_COMPLETED, date.toString(), mapOf("workout" to row.name, "via" to "command"), at = nowMs)
            ToolResult(ToolResult.Status.DONE, "Gym session ended — ${((nowMs - row.startedAt!!) / 60_000L)} min.")
        }
    }

    /** Directions to a place he named on the map; never a guess at an address. */
    private suspend fun navigate(context: Context, container: com.jarvis.app.di.AppContainer, place: String): ToolResult {
        val spots = runCatching { container.sensors.spots.first() }.getOrDefault(emptyList())
        val byName = spots.associateBy { it.label }
        val label = Commands.bestMatch(place, spots.map { it.label }) ?: Commands.bestMatch(place, spots.map { it.place.lowercase() })?.let { p -> spots.first { it.place.lowercase() == p }.label }
        val spot = label?.let { byName[it] } ?: return ToolResult(ToolResult.Status.NO_OP, "I don't know where “$place” is yet — name it on the map in Settings → Places.")
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${spot.lat},${spot.lon}&mode=w")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:${spot.lat},${spot.lon}?q=${spot.lat},${spot.lon}(${Uri.encode(spot.label)})")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { context.startActivity(nav) }.isSuccess || runCatching { context.startActivity(geo) }.isSuccess
        return if (opened) ToolResult(ToolResult.Status.DONE, "Directions to ${spot.label}.") else ToolResult(ToolResult.Status.FAILED, "No maps app to open.")
    }
}
