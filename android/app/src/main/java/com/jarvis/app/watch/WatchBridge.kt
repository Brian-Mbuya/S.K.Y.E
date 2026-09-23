package com.jarvis.app.watch

import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.notifications.AlarmService
import com.jarvis.app.ui.Commitment
import com.jarvis.app.ui.Headlines
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What the wrist says, in words that fit it (pure: pinned on the JVM).
 *
 * The music screen has two lines, forty characters each; a notification is a
 * glance. Both are read off the same [JarvisContext] as the home screen, so the
 * watch can never disagree with the phone.
 */
object WatchLine {
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    /** (track, artist) for the music screen: the next thing, and what it asks of him. */
    fun status(ctx: JarvisContext): Pair<String, String> {
        ctx.classIntervention?.takeIf { it.speaks }?.let { iv ->
            return iv.title.take(40) to listOfNotNull(iv.eventId, iv.startsAt?.format(CLOCK), iv.destination).joinToString(" · ").take(40)
        }
        val card = card(ctx) ?: return "Nothing planned" to "JARVIS"
        val track = listOf(card.title, card.whenText).filter { it.isNotBlank() }.joinToString(" · ").take(40)
        val leave = ctx.nextClass?.takeIf { card.kind == Commitment.Kind.CLASS && it.code == card.title }?.leaveAt?.takeIf { it.isAfter(ctx.now) }
        val artist =
            when {
                leave != null -> "JARVIS · leave ${leave.format(CLOCK)}"
                card.meta.isNotBlank() && card.kind != Commitment.Kind.REMINDER -> "JARVIS · ${card.meta}"
                else -> "JARVIS"
            }
        return track to artist.take(40)
    }

    /**
     * (title, text) for the live line in the shade and on the lock screen: the
     * alert when one is speaking, else the next thing and what it asks of him.
     */
    fun hud(ctx: JarvisContext): Pair<String, String> {
        ctx.classIntervention?.takeIf { it.speaks }?.let { iv -> return iv.title to iv.body }
        val card = card(ctx) ?: return "Nothing planned" to "Jarvis is keeping an eye on the time, the place and the groups."
        val title = listOf(card.title, card.whenText).filter { it.isNotBlank() }.joinToString(" · ")
        val leave = ctx.nextClass?.takeIf { card.kind == Commitment.Kind.CLASS && it.code == card.title }?.leaveAt?.takeIf { it.isAfter(ctx.now) }
        val text =
            listOfNotNull(
                leave?.let { "leave ${it.format(CLOCK)}" },
                card.meta.takeIf { it.isNotBlank() && card.kind != Commitment.Kind.REMINDER },
                card.consequence.takeIf { it.isNotBlank() && leave == null },
            ).joinToString(" · ")
        return title to text.ifBlank { "Nothing else asked of you." }
    }

    /** "What's next?" — the answer to the find-my-phone button, one breath long. */
    fun whatsNext(ctx: JarvisContext): String {
        val card = card(ctx) ?: return "Nothing planned. Tell Jarvis on the phone."
        val head = if (card.live) "Now: ${card.title}, ${card.whenText}." else "Next: ${card.title} ${card.whenText}."
        return listOf(head, card.meta.takeIf { it.isNotBlank() && card.kind == Commitment.Kind.CLASS }?.let { "$it." }, card.consequence.takeIf { it.isNotBlank() })
            .filterNotNull()
            .joinToString(" ")
            .take(150)
    }

    private fun card(ctx: JarvisContext) =
        runCatching {
            val commitments = Headlines.upcoming(ctx.slots, ctx.reminders, ctx.deadlines, ctx.now, ctx.routine, ctx.place, ctx.changes, ctx.plan)
            Headlines.nextUp(commitments, ctx.now, ctx.place, ctx.nextClass?.leaveAt)
        }.getOrNull()?.takeIf { it.kind != null || it.live }
}

/**
 * Jarvis on the wrist without new firmware (2026-09-23).
 *
 * Brian: "the bottlenecks we hit … like not being able to put Jarvis as an OS
 * in the watch … look for ways to overcome them". The Watch 5 Max runs a
 * closed JieLi RTOS that nobody can flash safely today — but the screens and
 * buttons it already has will carry Jarvis, over the protocol Jarvis speaks:
 *
 *  - **the music screen is the status line** — track = the next thing
 *    ("COSC 435 · at 13:00"), artist = what it asks ("JARVIS · leave 12:48").
 *    Only written while no real music is playing, so it never stomps a song;
 *  - **its buttons are Jarvis's** — while a reminder rings, play/pause dismisses
 *    it and previous snoozes it; "next" answers what is next;
 *  - **find-my-phone answers** with what is next, on the wrist;
 *  - **the motor is the alarm's second voice** — when a reminder rings on the
 *    phone, the wrist buzzes and shows it, so a phone in a bag still reaches him.
 *
 * Every write goes through [BleWatchProvider]; nothing here decides what to
 * say — the words come from the same context as the screen ([WatchLine]).
 */
class WatchBridge(private val app: JarvisApp) {
    private val watch get() = app.container.watch
    @Volatile private var lastStatus: Pair<String, String>? = null
    @Volatile private var lastStatusAt = 0L
    @Volatile private var lastContext: JarvisContext? = null

    fun start(scope: CoroutineScope) {
        scope.launch { watch.events.collect { runCatching { handle(it) }.onFailure { e -> Log.w(TAG, "watch event failed", e) } } }
    }

    private suspend fun handle(event: Moyoung.Reply) {
        val db = app.container.database
        val ringing = AlarmService.ringing.value
        when (event) {
            is Moyoung.Reply.PhoneOperation -> {
                val op = event.operation
                if (ringing != null && op in setOf(Moyoung.Operation.PLAY_PAUSE, Moyoung.Operation.PLAY, Moyoung.Operation.PAUSE)) {
                    AlarmService.stop(app)
                    EventLog.record(db, EventType.WATCH_ACTION, ringing, mapOf("button" to op?.name, "did" to "dismiss"))
                } else if (ringing != null && op == Moyoung.Operation.PREVIOUS) {
                    AlarmService.snooze(app)
                    EventLog.record(db, EventType.WATCH_ACTION, ringing, mapOf("button" to op.name, "did" to "snooze"))
                } else if (op == Moyoung.Operation.NEXT) {
                    answer("next")
                }
            }
            Moyoung.Reply.FindPhone -> answer("find_phone")
            Moyoung.Reply.WeatherRequest -> lastContext?.let { pushStatus(it, force = true) }
            else -> Unit
        }
    }

    /** "What's next?" on the wrist, from a fresh read of the context. */
    private suspend fun answer(button: String) {
        val ctx = runCatching { app.container.context.build() }.getOrNull() ?: lastContext ?: return
        lastContext = ctx
        watch.tell("Jarvis", WatchLine.whatsNext(ctx))
        EventLog.record(app.container.database, EventType.WATCH_ACTION, button, mapOf("button" to button, "did" to "whats_next"))
    }

    /** Each worker tick: keep the music screen's status line current. */
    suspend fun onTick(ctx: JarvisContext) {
        lastContext = ctx
        if (!watch.linked || !app.container.sensors.wristStatusOn()) return
        pushStatus(ctx, force = false)
    }

    private fun pushStatus(ctx: JarvisContext, force: Boolean) {
        if (musicPlaying()) return
        val line = WatchLine.status(ctx)
        val now = System.currentTimeMillis()
        if (!force && line == lastStatus && now - lastStatusAt < STATUS_REFRESH_MS) return
        watch.status(line.first, line.second)
        lastStatus = line
        lastStatusAt = now
    }

    /** A reminder is ringing on the phone: the wrist buzzes and says which. */
    fun onAlarmRinging(title: String, body: String) {
        if (!watch.configured()) return
        watch.tell("Jarvis", listOf(title, body.takeIf { it.isNotBlank() && it != "Reminder" }).filterNotNull().joinToString(" — "))
        watch.buzz()
    }

    private fun musicPlaying(): Boolean =
        runCatching { (app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive }.getOrDefault(false)

    companion object {
        private const val TAG = "jarvis.watch.bridge"
        private const val STATUS_REFRESH_MS = 30 * 60_000L
    }
}
