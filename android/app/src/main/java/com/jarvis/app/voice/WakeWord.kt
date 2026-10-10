package com.jarvis.app.voice

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService

/**
 * "Jarvis" — heard on the phone, offline (2026-10-11, Brian: "app and voice control … like a good British
 * butler"). Vosk's small English model, held to a grammar of two phrases and "[unk]", so every other sound
 * is "unknown" and only his name for Jarvis wakes it. Nothing heard leaves the phone; nothing is kept.
 */
object WakeWord {
    private const val TAG = "jarvis.wake"
    const val GRAMMAR = """["jarvis", "hey jarvis", "okay jarvis", "[unk]"]"""

    /** Below this, a "jarvis" is a cough or "service" — said again, it is heard again. */
    const val MIN_CONF = 0.75

    /**
     * Did this utterance call him? Vosk's result with word confidences: "jarvis" heard surely enough,
     * as the utterance or the start of one ("jarvis what's next" is a call followed by words it can't read).
     */
    fun woke(json: String?, minConf: Double = MIN_CONF): Boolean {
        val o = runCatching { JSONObject(json ?: return false) }.getOrNull() ?: return false
        val words = o.optJSONArray("result") ?: return false
        for (i in 0 until words.length()) {
            val w = words.optJSONObject(i) ?: continue
            if (w.optString("word") == "jarvis" && w.optDouble("conf", 0.0) >= minConf) return i <= 2
        }
        return false
    }

    @Volatile private var model: Model? = null

    /** The model, unpacked from the APK into the app's files once (Vosk reads files, not assets). */
    fun load(context: Context, ready: (Model?) -> Unit) {
        model?.let { return ready(it) }
        StorageService.unpack(
            context.applicationContext,
            "model-en-us",
            "model",
            { m ->
                model = m
                ready(m)
            },
            { e ->
                Log.w(TAG, "wake model failed to unpack", e)
                ready(null)
            },
        )
    }

    /** One listening session: the mic held until [stop]; [onWake] once per call of his name. */
    class Ear(private val model: Model, private val onWake: () -> Unit) {
        private var service: SpeechService? = null
        private var recognizer: Recognizer? = null

        fun start(): Boolean =
            runCatching {
                val rec = Recognizer(model, 16000f, GRAMMAR).apply { setWords(true) }.also { recognizer = it }
                service =
                    SpeechService(rec, 16000f).also {
                        it.startListening(
                            object : RecognitionListener {
                                override fun onPartialResult(hypothesis: String?) = Unit

                                override fun onResult(hypothesis: String?) {
                                    if (woke(hypothesis)) onWake()
                                }

                                override fun onFinalResult(hypothesis: String?) {
                                    if (woke(hypothesis)) onWake()
                                }

                                override fun onError(exception: Exception?) {
                                    Log.w(TAG, "wake listening failed", exception)
                                }

                                override fun onTimeout() = Unit
                            }
                        )
                    }
                true
            }.onFailure { Log.w(TAG, "could not open the mic for the wake word", it) }.getOrDefault(false)

        /** Let go of the mic (the command is heard by the phone's recogniser, which needs it). */
        fun stop() {
            runCatching {
                service?.stop()
                service?.shutdown()
                recognizer?.close()
            }
            service = null
            recognizer = null
        }
    }
}
