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
