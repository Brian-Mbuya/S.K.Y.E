package com.jarvis.app.voice

import android.Manifest
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.MainActivity
import com.jarvis.app.R
import com.jarvis.app.capture.CaptureViewModel
import com.jarvis.app.notifications.NotificationChannels
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Jarvis, hands free (2026-10-11). He says "Jarvis"; Jarvis answers "Sir?", hears what he asks through the
 * phone's own recogniser, runs it down the same road as anything typed (commands, edits, notes, the brain on
 * the Dell), and says the answer back in the British voice. What the brain proposes is asked aloud — "Shall
 * I?" — and done only on his "yes". Listening runs while the screen is on or the phone charges; with the
 * screen off on battery the mic is let go. On in Settings ("Listen for 'Jarvis'"); needs the microphone.
 */
class VoiceService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ear: WakeWord.Ear? = null
    private var busy = false
    private var conversation: CaptureViewModel? = null

    private val power =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = sync()
        }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // "Stop listening" on the notification is his off switch, as the one in Settings is.
        if (intent?.action == ACTION_OFF) setEnabled(this, false)
        if (intent?.action == ACTION_STOP || intent?.action == ACTION_OFF || !enabled(this) || !micGranted(this)) {
            stopEverything()
            return START_NOT_STICKY
        }
        val shown =
            runCatching {
                if (Build.VERSION.SDK_INT >= 30) startForeground(ID, notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(ID, notification(this))
            }
        if (shown.isFailure) {
            // Android lets the mic be held only from a moment he is using the phone; HOME tries again then.
            Log.i(TAG, "listening deferred: ${shown.exceptionOrNull()?.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            ContextCompat.registerReceiver(
                this,
                power,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_POWER_CONNECTED)
                    addAction(Intent.ACTION_POWER_DISCONNECTED)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        sync()
        return START_NOT_STICKY
    }

    /** Hold the mic when he could be talking to the phone; let it go otherwise. */
    private fun sync() {
        if (busy) return
        if (shouldListen(this)) listen() else quiet()
    }

    private fun listen() {
        if (ear != null) return
        WakeWord.load(this) { model ->
            scope.launch {
                if (model == null || ear != null || busy || !running) return@launch
                val e = WakeWord.Ear(model) { scope.launch { woke() } }
                if (e.start()) ear = e
            }
        }
    }

    private fun quiet() {
        ear?.stop()
        ear = null
    }

    /** His name was said: answer, hear him, do it, say what was done. */
    private suspend fun woke() {
        if (busy) return
        busy = true
        quiet()
        val app = applicationContext as JarvisApp
        try {
            say("Sir?")
            val words = hear() ?: return say("I didn't catch that, sir.")
            Log.i(TAG, "heard ${words.length} chars")
            val talk = conversation ?: CaptureViewModel(app.container).also { conversation = it }
            talk.dismissAnswer()
            talk.onTextChange(words)
            talk.commit(app)
            val told =
                withTimeoutOrNull(45_000) {
                    talk.state.first { !it.thinking && (it.saved != null || it.answer != null) }
                } ?: return say("I'm afraid I couldn't do anything with that, sir.")
            say(told.answer ?: told.saved ?: return)
            if (told.confirmToken != null) {
                val yes = Answer.yesNo(hear())
                when (yes) {
                    true -> {
                        talk.confirm()
                        val done = withTimeoutOrNull(15_000) { talk.state.first { it.confirmToken == null && it.answer != null } }
                        say(done?.answer ?: "Done, sir.")
                    }
                    false -> {
                        talk.dismissAnswer()
                        say("Very good, sir. Leaving it.")
                    }
                    null -> say("I'll leave it on the screen for you, sir.")
                }
            }
        } finally {
            waitQuiet()
            busy = false
            sync()
        }
    }

    private suspend fun say(text: String) {
        com.jarvis.app.speech.Voice.say(this, com.jarvis.app.ai.Voice.speakable(text))
        waitQuiet()
    }

    /** Until the voice has finished: the recogniser must not hear Jarvis instead of him. */
    private suspend fun waitQuiet() {
        delay(350)
        withTimeoutOrNull(30_000) { while (com.jarvis.app.speech.Voice.speaking()) delay(150) }
        delay(150)
    }

    /** One utterance through the phone's recogniser (offline when it can); null when nothing was heard. */
    private suspend fun hear(): String? {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return null
        return withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine { k ->
                val sr = SpeechRecognizer.createSpeechRecognizer(this@VoiceService)
                fun finish(words: String?) {
                    runCatching { sr.destroy() }
                    if (k.isActive) k.resume(words?.trim()?.takeIf { it.isNotEmpty() })
                }
                sr.setRecognitionListener(
                    object : RecognitionListener {
                        override fun onResults(results: Bundle?) = finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull())

                        override fun onError(error: Int) = finish(null)

                        override fun onReadyForSpeech(params: Bundle?) = Unit

                        override fun onBeginningOfSpeech() = Unit

                        override fun onRmsChanged(rmsdB: Float) = Unit

                        override fun onBufferReceived(buffer: ByteArray?) = Unit

                        override fun onEndOfSpeech() = Unit

                        override fun onPartialResults(partialResults: Bundle?) = Unit

                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                    }
                )
                k.invokeOnCancellation { runCatching { sr.destroy() } }
                sr.startListening(com.jarvis.app.ai.Voice.listen())
            }
        }
    }

    private fun stopEverything() {
        quiet()
        if (running) runCatching { unregisterReceiver(power) }
        running = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        quiet()
        if (running) runCatching { unregisterReceiver(power) }
        running = false
        scope.cancel()
        super.onDestroy()
    }

    /** "Yes" and "no" as he says them; null when it is neither. */
    object Answer {
        private val YES = Regex("""\b(yes|yeah|yep|yup|sure|please|do it|go ahead|okay|ok|affirmative|absolutely|of course|confirm)\b""")
        private val NO = Regex("""\b(no|nope|don't|do not|cancel|never ?mind|leave it|stop|not now)\b""")

        fun yesNo(words: String?): Boolean? {
            val w = words?.lowercase(Locale.ROOT)?.trim() ?: return null
            return when {
                NO.containsMatchIn(w) -> false
                YES.containsMatchIn(w) -> true
                else -> null
            }
        }
    }

    companion object {
        private const val TAG = "jarvis.voice"
        private const val ID = 4207
        private const val PREFS = "jarvis_voice"
        const val ACTION_STOP = "com.jarvis.app.voice.STOP"
        const val ACTION_OFF = "com.jarvis.app.voice.OFF"

        @Volatile var running = false
            private set

        fun enabled(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("wake", false)

        fun setEnabled(context: Context, on: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("wake", on).apply()
            sync(context)
        }

        fun micGranted(context: Context): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        /** Screen on, or on the charger: someone could be talking to it. */
        fun shouldListen(context: Context): Boolean {
            val screen = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == true
            val charging = (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)?.isCharging == true
            return screen || charging
        }

        /** Start or stop to match the setting; called whenever HOME comes to the front (the mic may only be taken then). */
        fun sync(context: Context) {
            val intent = Intent(context, VoiceService::class.java)
            if (enabled(context) && micGranted(context)) {
                if (!running) runCatching { ContextCompat.startForegroundService(context, intent) }.onFailure { Log.i(TAG, "listening start deferred: ${it.message}") }
            } else if (running) {
                runCatching { context.startService(intent.setAction(ACTION_STOP)) }
            }
        }

        private fun notification(context: Context): android.app.Notification {
            NotificationChannels.ensure(context)
            val open = PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(context, ID + 1, Intent(context, VoiceService::class.java).setAction(ACTION_OFF), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(context, NotificationChannels.HUD)
                .setSmallIcon(R.drawable.ic_stat_jarvis)
                .setContentTitle("Listening for “Jarvis”")
                .setContentText("On the phone only: nothing heard leaves it")
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .setSilent(true)
                .setShowWhen(false)
                .setColor(0xFFFF7A1A.toInt())
                .setContentIntent(open)
                .addAction(0, "Stop listening", stop)
                .build()
        }
    }
}
