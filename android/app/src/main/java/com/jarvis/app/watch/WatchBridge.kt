package com.jarvis.app.watch

import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.notifications.AlarmService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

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

    @Volatile private var lastFindPhoneAt: Long? = null

    /**
     * A button on the wrist, as a Jarvis command: what it means is decided by
     * [WatchControls] from the moment (an alarm ringing, music playing, the
     * intervention on show); this only carries it out and logs it.
     */
    private suspend fun handle(event: Moyoung.Reply) {
        val db = app.container.database
        val ringing = AlarmService.ringing.value
        val now = System.currentTimeMillis()
        val moment = ControlMoment(ringing, musicPlaying(), lastContext?.let { WatchControls.live(it.interventions) }, lastFindPhoneAt, now, card = com.jarvis.app.study.WristCards.live(app, now) != null)
        if (event == Moyoung.Reply.FindPhone) lastFindPhoneAt = now
        val button = (event as? Moyoung.Reply.PhoneOperation)?.operation?.name ?: event::class.simpleName
        when (val command = WatchControls.map(event, moment)) {
            WatchCommand.DismissAlarm -> {
                AlarmService.stop(app)
                EventLog.record(db, EventType.WATCH_ACTION, ringing, mapOf("button" to button, "did" to "dismiss"))
            }
            WatchCommand.SnoozeAlarm -> {
                AlarmService.snooze(app)
                EventLog.record(db, EventType.WATCH_ACTION, ringing, mapOf("button" to button, "did" to "snooze"))
            }
            is WatchCommand.Answer -> {
                // The one place an answer is written — the same as a tap on the notification.
                com.jarvis.app.notifications.InterventionReceiver.respond(app, command.interventionId, command.response)
                EventLog.record(db, EventType.WATCH_ACTION, command.interventionId, mapOf("button" to button, "did" to command.response))
                watch.tell("Jarvis", if (command.response == "snoozed") "Not now — noted." else "Got it.")
            }
            WatchCommand.WhatsNext -> answer(button ?: "next")
            WatchCommand.RingPhone -> {
                lastFindPhoneAt = null
                AlarmService.ring(app, FIND_PHONE_ID, "Here", "The watch asked for the phone.", AlarmService.MODE_FIND)
                EventLog.record(db, EventType.WATCH_ACTION, FIND_PHONE_ID, mapOf("button" to button, "did" to "ring_phone"))
            }
            is WatchCommand.Media -> {
                media(command.key)
                EventLog.record(db, EventType.WATCH_ACTION, "media", mapOf("button" to button, "did" to command.key.name.lowercase()))
            }
            WatchCommand.RefreshStatus -> lastContext?.let { pushStatus(it, force = true) }
            is WatchCommand.Unsupported -> EventLog.record(db, EventType.WATCH_ACTION, "unsupported", mapOf("button" to button, "did" to "unsupported", "what" to command.what))
            WatchCommand.Ignore -> Unit
            WatchCommand.CardReveal -> {
                com.jarvis.app.study.WristCards.reveal(app)
                EventLog.record(db, EventType.WATCH_ACTION, "card", mapOf("button" to button, "did" to "card_reveal"))
            }
            is WatchCommand.CardMark -> com.jarvis.app.study.WristCards.mark(app, command.correct)
        }
    }

    /** A real media key for whatever is playing, or the music volume. */
    private fun media(key: MediaKey) {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        fun press(code: Int) {
            runCatching {
                audio.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
                audio.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
            }
        }
        when (key) {
            MediaKey.PLAY_PAUSE -> press(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            MediaKey.NEXT -> press(android.view.KeyEvent.KEYCODE_MEDIA_NEXT)
            MediaKey.PREVIOUS -> press(android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            MediaKey.VOLUME_UP -> runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0) }
            MediaKey.VOLUME_DOWN -> runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0) }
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

    /**
     * An alert went out (2026-09-25): the wrist buzzes and says it — the buzz is the
     * one command verified on his watch, and he always wears it. Ordinary
     * nothing-to-do lines are said without the buzz.
     */
    fun onIntervention(title: String, body: String, buzz: Boolean) {
        if (!watch.configured()) return
        watch.tell(title, body)
        if (buzz) watch.buzz()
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
        const val FIND_PHONE_ID = "find-phone"
    }
}
