package com.jarvis.app.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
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
    private val pending = ArrayDeque<String>()

    fun enabled(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", true)

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
        if (on) say(context, "At your service, sir.") else stop()
    }

    /** Say [text] — queued behind anything already being said. */
    fun say(context: Context, text: String) {
        if (text.isBlank()) return
        val app = context.applicationContext
        main.post {
            val engine = tts
            if (engine != null && ready) {
                engine.speak(text, TextToSpeech.QUEUE_ADD, null, "jarvis-${System.nanoTime()}")
                return@post
            }
            pending.addLast(text)
            if (engine != null) return@post
            tts =
                TextToSpeech(app) { status ->
                    val t = tts ?: return@TextToSpeech
                    ready = status == TextToSpeech.SUCCESS
                    if (!ready) {
                        Log.w(TAG, "no text-to-speech on this phone ($status)")
                        pending.clear()
                        runCatching { t.shutdown() }
                        tts = null
                        return@TextToSpeech
                    }
                    configure(t)
                    while (pending.isNotEmpty()) t.speak(pending.removeFirst(), TextToSpeech.QUEUE_ADD, null, "jarvis-${System.nanoTime()}")
                }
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
        main.post { runCatching { tts?.stop() } }
    }

    /** Is he being spoken to now, or about to be? (The wake word waits: Jarvis must not wake himself.) */
    fun speaking(): Boolean = pending.isNotEmpty() || runCatching { tts?.isSpeaking == true }.getOrDefault(false)

    /** British English, as the films have it — the best offline voice the phone has for it; its own language otherwise. */
    private fun configure(t: TextToSpeech) {
        runCatching {
            if (t.isLanguageAvailable(Locale.UK) >= TextToSpeech.LANG_AVAILABLE) t.language = Locale.UK
            t.voices
                ?.filter { it.locale.language == "en" && it.locale.country == "GB" && !it.isNetworkConnectionRequired }
                // A man's voice, as the films have it: Google's British male voices first (rjs, gbd, gbb), then quality.
                ?.maxWithOrNull(compareBy({ v -> listOf("rjs", "gbd", "gbb").indexOfFirst { v.name.contains(it) }.let { if (it < 0) -1 else 3 - it } }, { it.quality }))
                ?.let { t.voice = it }
        }
        t.setPitch(0.92f)
        t.setSpeechRate(1.0f)
        t.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    }

    /** Is what the phone plays going only to his ears — wired or Bluetooth earphones? */
    fun inEars(context: Context): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val ears =
            buildSet {
                add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
                add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
                add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
                add(AudioDeviceInfo.TYPE_USB_HEADSET)
                if (Build.VERSION.SDK_INT >= 31) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        return runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in ears } }.getOrDefault(false)
    }
}
