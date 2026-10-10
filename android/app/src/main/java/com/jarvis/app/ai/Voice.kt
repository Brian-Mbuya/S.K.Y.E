package com.jarvis.app.ai

import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import java.util.Locale

/**
 * Ask out loud, hear the answer (2026-10-08, "our inspiration was fictional Jarvis"). Hearing is the
 * phone's own recogniser (Google's, offline when the language pack is there) through the system's
 * listening sheet, so Jarvis needs no microphone permission of its own; speaking is the phone's
 * text-to-speech. What is heard goes down the same path as what is typed — commands, edits, the
 * straight answers — and nothing a model writes is ever spoken.
 */
object Voice {
    /** The listening sheet: free speech, offline preferred, English as he types it. */
    fun listen(prompt: String = "Ask Jarvis"): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)

    /** The words heard, from the sheet's result; null when nothing was. */
    fun heard(data: Intent?): String? = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    /** What is said back: the answer without the list marks and arrows that only read well on screen. */
    fun speakable(text: String): String =
        text.lines()
            .map { it.trim().removePrefix("→").removePrefix("·").removePrefix("-").trim() }
            .filter { it.isNotEmpty() }
            .take(4)
            .joinToString(". ")
            .replace(Regex("""\bKSh\s?([\d,]+(?:\.\d+)?)"""), "$1 shillings")
            .replace("—", ",")
            .take(400)
}

/**
 * The phone's voice for his answers: the same British voice as everything else Jarvis says
 * ([com.jarvis.app.speech.Voice]) — until 2026-10-10 answers came in the phone's default voice.
 */
class Speaker(context: Context) {
    private val app = context.applicationContext

    fun say(text: String) {
        val words = Voice.speakable(text)
        if (words.isNotBlank()) com.jarvis.app.speech.Voice.say(app, words)
    }

    fun stop() = com.jarvis.app.speech.Voice.stop()
}
