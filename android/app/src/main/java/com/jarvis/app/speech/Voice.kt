package com.jarvis.app.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Jarvis's voice (2026-09-25: "make him more like fictional Jarvis" — before the
 * GPU). The phone's own text-to-speech: offline, on the phone, in a British voice
 * when the phone has one. It says only what [com.jarvis.app.brain.Briefing]
 * wrote — templates, no model — and only at three moments: the morning brief
 * when he turns the wake alarm off, a status report when he asks, and alerts
 * in his earbuds. Never in class. On unless he turns it off.
 *
 * Voice *input* and a wake word stay v4 (CLAUDE.md); this is Jarvis talking,
 * not listening.
 */
object Voice {
    private const val TAG = "jarvis.voice"
    private const val PREFS = "jarvis_voice"

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false

    /**
     * How a line ended (2026-10-19, Brian's pack, brief 02: "set spoken only after onDone"): queued, being said, said
     * (the engine's onDone), failed (no engine, speak refused, onError), or dropped unsaid because its moment passed.
     */
    enum class State { QUEUED, SPEAKING, SPOKEN, FAILED, DROPPED }

    /** One line waiting: its words, when it goes stale, and who wants to know how it ended. */
    private class Line(val text: String, val until: Long, val onState: ((State, String?) -> Unit)?)

    /** Lines waiting, each with the moment after which it is stale and dropped unsaid (Brief v2, voice polish). */
    private val pending = ArrayDeque<Line>()
    private var speaking = false

    /** Lines being said, by utterance id, for their onDone / onError. */
    private val saying = HashMap<String, (State, String?) -> Unit>()

    private fun tell(cb: ((State, String?) -> Unit)?, state: State, why: String? = null) {
        if (cb != null) runCatching { cb(state, why) }
    }

    /** Which engine and voice speak, for Settings; null before the first line. */
    fun engineLine(): String? =
        tts?.let { t -> runCatching { listOfNotNull(t.defaultEngine, t.voice?.name, t.voice?.locale?.toString()).joinToString(" · ") }.getOrNull() }

    /** How long a line may wait to be said before its moment has passed. */
    const val FRESH_MS = 2 * 60_000L

    /**
     * Stripped for now (2026-10-22, Brian: "lets strip out the voice for now, its annoying … find a way to show it like the
     * need you pop up"): nothing speaks, whatever the old switch says; the briefs are a sheet on HOME instead. Off before
     * that unless he turned it on (2026-10-11).
     */
    const val STRIPPED = true

    fun enabled(context: Context): Boolean = !STRIPPED && context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on2", false)

    /**
     * Back on, once (2026-10-19, Brian's pack, brief 02: he wants the morning voice again). Set one time on an install that
     * has never had it; after that the switch in Settings is his, and an update never flips it again.
     */
    fun turnOnOnce(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getBoolean("on_again_1019", false)) return
        p.edit().putBoolean("on2", true).putBoolean("on_again_1019", true).apply()
    }

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on2", on).apply()
        if (on) say(context, "At your service, sir.") else stop()
    }

    /**
     * Say [text] in its spoken form ([SayForm.of]: no symbol read out), queued behind anything already being said. A line
     * still waiting after [freshMs] is dropped unsaid: an alert for something already over is worse than silence.
     */
    fun say(context: Context, text: String, freshMs: Long = FRESH_MS, onState: ((State, String?) -> Unit)? = null) {
        val line = SayForm.of(text)
        if (line.isBlank()) return tell(onState, State.DROPPED, "nothing to say")
        val app = context.applicationContext
        val until = System.currentTimeMillis() + freshMs
        main.post {
            pending.addLast(Line(line, until, onState))
            tell(onState, State.QUEUED)
            val engine = tts
            if (engine != null) {
                if (ready && !speaking) next(engine)
                return@post
            }
            tts =
                TextToSpeech(app) { status ->
                    val t = tts ?: return@TextToSpeech
                    ready = status == TextToSpeech.SUCCESS
                    if (!ready) {
                        Log.w(TAG, "no text-to-speech on this phone ($status)")
                        pending.forEach { tell(it.onState, State.FAILED, "the phone's speech engine did not start ($status)") }
                        pending.clear()
                        runCatching { t.shutdown() }
                        tts = null
                        return@TextToSpeech
                    }
                    configure(t)
                    t.setOnUtteranceProgressListener(
                        object : android.speech.tts.UtteranceProgressListener() {
                            override fun onStart(id: String?) {
                                main.post { id?.let { saying[it] }?.let { tell(it, State.SPEAKING) } }
                            }

                            override fun onDone(id: String?) {
                                main.post { tell(id?.let { saying.remove(it) }, State.SPOKEN); speaking = false; tts?.let(::next) }
                            }

                            @Deprecated("Deprecated in Java")
                            override fun onError(id: String?) {
                                main.post { tell(id?.let { saying.remove(it) }, State.FAILED, "the speech engine reported an error"); speaking = false; tts?.let(::next) }
                            }

                            override fun onError(id: String?, errorCode: Int) {
                                main.post { tell(id?.let { saying.remove(it) }, State.FAILED, "the speech engine reported error $errorCode"); speaking = false; tts?.let(::next) }
                            }
                        },
                    )
                    next(t)
                }
        }
    }

    /** The next line still in its moment, one at a time; stale ones go unsaid. On the main thread. */
    private fun next(engine: TextToSpeech) {
        val now = System.currentTimeMillis()
        while (pending.isNotEmpty()) {
            val l = pending.removeFirst()
            if (now > l.until) {
                Log.i(TAG, "dropped a stale line (${(now - l.until) / 1000}s late)")
                tell(l.onState, State.DROPPED, "waited past its moment")
                continue
            }
            val id = "jarvis-${System.nanoTime()}"
            l.onState?.let { saying[id] = it }
            speaking = engine.speak(l.text, TextToSpeech.QUEUE_ADD, null, id) == TextToSpeech.SUCCESS
            if (speaking) return
            saying.remove(id)
            tell(l.onState, State.FAILED, "the speech engine refused the line")
        }
    }

    /** Where things stand, said now — a hold on the ring. */
    fun sayStatus(context: Context) {
        val app = context.applicationContext as? com.jarvis.app.JarvisApp ?: return
        if (!enabled(app)) return
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            runCatching { com.jarvis.app.brain.Briefing.status(app.container.context.build()) }.onSuccess { say(app, it) }
        }
    }

    fun stop() {
        main.post {
            pending.forEach { tell(it.onState, State.DROPPED, "stopped") }
            pending.clear()
            speaking = false
            runCatching { tts?.stop() }
        }
    }

    /** Google's speech engine, the one the voice picking and the lowered pitch were tuned for. */
    private const val GOOGLE_TTS = "com.google.android.tts"

    /**
     * British English, as the films have it. With Google's engine: its British male voices first (rjs is on his phone), at its
     * own pitch and a shade slower. With any other engine (a neural one he chose, Brief v2: "test the sherpa-onnx engine with a Piper voice"): its
     * own default voice, pitch untouched, since the Google tuning makes a neural voice worse.
     */
    private fun configure(t: TextToSpeech) {
        val google = runCatching { t.defaultEngine == GOOGLE_TTS }.getOrDefault(false)
        runCatching {
            if (t.isLanguageAvailable(Locale.UK) >= TextToSpeech.LANG_AVAILABLE) t.language = Locale.UK
            if (google) t.voices
                ?.filter { it.locale.language == "en" && it.locale.country == "GB" && !it.isNetworkConnectionRequired }
                // A man's voice, as the films have it: Google's British male voices first (rjs, gbd, gbb), then quality.
                ?.maxWithOrNull(compareBy({ v -> listOf("rjs", "gbd", "gbb").indexOfFirst { v.name.contains(it) }.let { if (it < 0) -1 else 3 - it } }, { it.quality }))
                ?.let { t.voice = it }
        }
        // The voice's own pitch, a shade slower (2026-10-22, Brian: "the voice is too robotic"): the lowered pitch was most
        // of the machine in it.
        t.setPitch(1.0f)
        t.setSpeechRate(if (google) 0.96f else 1.0f)
        t.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    }

    /**
     * Is what the phone plays going only to his ears? Earphones on, and nothing loud in the room taking the sound: a
     * Bluetooth device counts only when it says it is headphones (2026-10-14, Brief v2: any A2DP output used to count, so
     * a speaker or a car would have played a private alert out loud). [SayForm.private] decides.
     */
    fun inEars(context: Context): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val adapter = runCatching { (context.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter }.getOrNull()
        val outputs =
            runCatching {
                audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { d ->
                    val cls =
                        if (d.type in SayForm.BLUETOOTH && Build.VERSION.SDK_INT >= 28 && adapter != null) {
                            runCatching { adapter.getRemoteDevice(d.address).bluetoothClass?.deviceClass }.getOrNull()
                        } else null
                    d.type to cls
                }
            }.getOrDefault(emptyList())
        return SayForm.private(outputs)
    }
}
