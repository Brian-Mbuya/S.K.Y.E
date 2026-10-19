package com.jarvis.app.notifications

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.R
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * The thing that actually rings (v5, 2026-09-20: "I want it to be my alarm
 * clock").
 *
 * Until now the ringtone lived in [AlarmActivity], which meant the sound was
 * only as reliable as the OS's willingness to show that page — and with the
 * screen on, or the full-screen grant withdrawn, it is not willing. A clock
 * app does not work that way. So the sound lives here, in a foreground
 * service that an exact alarm is allowed to start from the background:
 *
 *  - a partial wake lock, so the CPU stays up while it rings;
 *  - the alarm stream raised to a floor, because an alarm at volume zero is
 *    not an alarm, and put back afterwards;
 *  - the ringtone he chose on loop, with vibration;
 *  - the notification with the full-screen page, which the OS shows over the
 *    lock screen and turns the screen on for;
 *  - and a limit: ten minutes, then it snoozes itself, three times, then it
 *    stops — a phone that rings until the battery dies is not what he asked
 *    for either.
 *
 * The page is only the buttons. Dismiss and Snooze arrive here as intents.
 */
class AlarmService : Service() {
    private var player: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var previousVolume: Int? = null
    private val handler = Handler(Looper.getMainLooper())
    private var current: Intent? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RING -> ring(intent)
            // He answered: the unanswered count starts over.
            ACTION_SNOOZE -> {
                // Finding the phone is not a reminder: it is simply silenced, and not logged as one.
                if (current?.getStringExtra(EXTRA_MODE) == MODE_FIND) {
                    stop()
                } else {
                    current?.getStringExtra(ReminderScheduler.EXTRA_ID)?.let { answered(it); log(EventType.REMINDER_SNOOZED, it, emptyMap(), "snoozed"); AlarmTrail.note(this, it, AlarmTrail.SNOOZED) }
                    snooze()
                }
            }
            ACTION_STOP -> {
                val mode = current?.getStringExtra(EXTRA_MODE)
                if (mode != MODE_FIND) {
                    current?.getStringExtra(ReminderScheduler.EXTRA_ID)?.let { answered(it); log(EventType.REMINDER_DISMISSED, it, emptyMap(), "dismissed"); AlarmTrail.note(this, it, AlarmTrail.DISMISSED) }
                }
                stop()
                // Up, and the alarm off: the day ahead, said once a morning (2026-09-25).
                if (mode == MODE_WAKE) morningBrief()
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun ring(intent: Intent) {
        val id = intent.getStringExtra(ReminderScheduler.EXTRA_ID).orEmpty()
        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_ALARM
        val rawTitle = intent.getStringExtra(ReminderScheduler.EXTRA_TITLE).orEmpty().ifBlank { "Reminder" }
        val body = intent.getStringExtra(ReminderScheduler.EXTRA_BODY).orEmpty()
        // An online class's Meet link rides in the words (the Dell keeps only the
        // text): the page shows the words, and Join opens the link.
        val link = com.jarvis.app.brain.Links.find(rawTitle, body)
        val title = com.jarvis.app.brain.Links.strip(rawTitle)
        silence()
        current = intent
        _ringing.value = id

        val notification = notification(id, mode, title, body.takeUnless { link != null && it.contains(link) } ?: title, link)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            // Refused as a foreground service — still post the page and ring
            // for as long as the process lasts. Better a short alarm than none.
            Log.w(TAG, "startForeground refused", e)
            runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification) }
        }

        wakeLock =
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:alarm")
                ?.also { runCatching { it.acquire((RING_MINUTES + 1) * 60_000L) } }
        raiseVolume()
        startSound()
        vibrate(longArrayOf(0, 700, 500), repeat = 0)

        // The page, in case the OS lets us: it will not with the screen on and
        // unlocked (a heads-up notification shows instead), and that is fine —
        // the sound is already playing.
        runCatching { startActivity(AlarmActivity.pageIntent(this, id, mode, title, body, link)) }
        // The alarm's second voice: the wrist buzzes and says which — a phone in a
        // bag still reaches him, and the watch's play button dismisses it.
        if (mode != MODE_FIND) runCatching { (applicationContext as? JarvisApp)?.container?.wrist?.onAlarmRinging(com.jarvis.app.brain.Links.strip(title), body) }

        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ timeout(id, mode) }, if (mode == MODE_FIND) FIND_RING_MS else RING_MINUTES * 60_000L)
        Log.i(TAG, "ringing $id ($mode)")
        // Finding the phone is not a reminder: it stays out of the reminder answer rate.
        if (mode != MODE_FIND) log(EventType.REMINDER_SHOWN, id, mapOf("mode" to mode, "title" to title))
        if (mode != MODE_FIND) AlarmTrail.note(this, id, AlarmTrail.RANG, if (mode == MODE_WAKE) "wake alarm" else "")
    }

    private fun morningBrief() {
        val app = applicationContext as? JarvisApp ?: return
        if (!com.jarvis.app.speech.Voice.enabled(app)) return
        val prefs = app.getSharedPreferences("jarvis_voice", Context.MODE_PRIVATE)
        val today = java.time.LocalDate.now().toString()
        if (prefs.getString("briefed_on", null) == today) return
        prefs.edit().putString("briefed_on", today).apply()
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { com.jarvis.app.brain.Briefing.morning(app.container.context.build()) }
                .onSuccess { com.jarvis.app.speech.Voice.say(app, it) }
                .onFailure { Log.w(TAG, "no morning brief", it) }
        }
    }

    private fun log(type: String, id: String, context: Map<String, Any?>, outcome: String? = null) {
        val app = applicationContext as? JarvisApp ?: return
        CoroutineScope(Dispatchers.IO).launch { EventLog.record(app.container.database, type, id, context, outcome) }
    }

    /** Ten minutes is enough: snooze an alarm and ring again, up to three times; then stop. */
    private fun timeout(id: String, mode: String) {
        if (mode == MODE_FIND) {
            stop()
            return
        }
        val count = (autoSnoozes[id] ?: 0) + 1
        autoSnoozes[id] = count
        if (mode == MODE_ALARM && count <= MAX_AUTO_SNOOZES) {
            Log.i(TAG, "$id unanswered for $RING_MINUTES min; auto-snooze $count/$MAX_AUTO_SNOOZES")
            snooze()
        } else {
            Log.i(TAG, "$id unanswered; giving up")
            log(EventType.REMINDER_MISSED, id, mapOf("autoSnoozes" to count - 1), "missed")
            AlarmTrail.note(this, id, AlarmTrail.MISSED, "rang ${count - 1} times unanswered")
            stop()
        }
    }

    private fun snooze() {
        val id = current?.getStringExtra(ReminderScheduler.EXTRA_ID)
        stop()
        if (id.isNullOrBlank()) return
        val app = applicationContext as? JarvisApp ?: return
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { app.container.database.reminderDao().byId(id)?.let { ReminderScheduler(app).snooze(it) } }
                .onFailure { Log.w(TAG, "snooze failed for $id", it) }
        }
    }

    private fun stop() {
        silence()
        handler.removeCallbacksAndMessages(null)
        current = null
        _ringing.value = null
        runCatching { NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID) }
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    private fun silence() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator()?.cancel() }
        restoreVolume()
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    private fun audio(): AudioAttributes =
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    /** The ringtone he chose in Settings, else the phone's alarm sound, on loop. */
    private fun startSound() {
        val app = applicationContext as? JarvisApp
        val chosen = app?.let { runBlocking { runCatching { it.container.sensors.alarmRingtone.first() }.getOrNull() } }
        val candidates =
            listOfNotNull(
                chosen?.let { Uri.parse(it) },
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
            )
        for (uri in candidates) {
            val ok =
                runCatching {
                    player =
                        MediaPlayer().apply {
                            setAudioAttributes(audio())
                            setDataSource(this@AlarmService, uri)
                            isLooping = true
                            prepare()
                            start()
                        }
                }.isSuccess
            if (ok) return
            runCatching { player?.release() }
            player = null
        }
        // Nothing would play — the chime, looped, is louder than silence.
        runCatching {
            player = MediaPlayer.create(this, R.raw.jarvis_chime).apply {
                setAudioAttributes(audio())
                isLooping = true
                start()
            }
        }
    }

    /** An alarm at volume zero is not an alarm: lift the alarm stream to a floor while it rings. */
    private fun raiseVolume() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val now = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            val floor = (max * VOLUME_FLOOR).toInt().coerceAtLeast(1)
            if (now < floor) {
                previousVolume = now
                audio.setStreamVolume(AudioManager.STREAM_ALARM, floor, 0)
            }
        }
    }

    private fun restoreVolume() {
        val before = previousVolume ?: return
        previousVolume = null
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, before, 0) }
    }

    private fun vibrate(pattern: LongArray, repeat: Int) {
        runCatching { vibrator()?.vibrate(VibrationEffect.createWaveform(pattern, repeat)) }
    }

    private fun vibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    private fun notification(id: String, mode: String, title: String, body: String, link: String? = null): android.app.Notification {
        NotificationChannels.ensure(this)
        val page =
            PendingIntent.getActivity(
                this,
                ("alarm-page:$id").hashCode(),
                AlarmActivity.pageIntent(this, id, mode, title, body, link),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val builder =
            NotificationCompat.Builder(this, NotificationChannels.ALARMS)
                .setSmallIcon(R.drawable.ic_stat_jarvis)
                .setContentTitle(title)
                .setContentText(body.ifBlank { if (mode == MODE_WAKE) "Skye" else "Reminder" })
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setContentIntent(page)
                .setFullScreenIntent(page, true)
                .addAction(0, if (mode == MODE_WAKE) "I'm up" else "Dismiss", service(this, ACTION_STOP, id))
        if (mode == MODE_ALARM) builder.addAction(0, "Snooze ${ReminderScheduler.SNOOZE_MINUTES} min", service(this, ACTION_SNOOZE, id))
        link?.let { url ->
            // Join: stop the ringing and open the meeting.
            val join =
                PendingIntent.getActivity(
                    this,
                    ("alarm-join:$id").hashCode(),
                    Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            builder.addAction(0, "Join", join)
            builder.setContentText(url.removePrefix("https://"))
        }
        return builder.build()
    }

    override fun onDestroy() {
        silence()
        handler.removeCallbacksAndMessages(null)
        if (_ringing.value != null) _ringing.value = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "JarvisAlarm"
        const val ACTION_RING = "com.jarvis.app.alarm.RING"
        const val ACTION_STOP = "com.jarvis.app.alarm.STOP"
        const val ACTION_SNOOZE = "com.jarvis.app.alarm.SNOOZE"
        const val EXTRA_MODE = "mode"
        const val MODE_ALARM = "alarm"
        const val MODE_WAKE = "wake"
        /** The watch asked to find the phone: a minute of sound, no reminder bookkeeping. */
        const val MODE_FIND = "find"
        private const val FIND_RING_MS = 60_000L
        const val NOTIFICATION_ID = 0x414C
        const val RING_MINUTES = 10L
        const val MAX_AUTO_SNOOZES = 3
        private const val VOLUME_FLOOR = 0.75

        /** How many times each alarm has snoozed itself unanswered, for the life of the process. */
        private val autoSnoozes = mutableMapOf<String, Int>()

        private val _ringing = MutableStateFlow<String?>(null)

        /** The id ringing right now, or null — the page closes itself when this clears. */
        val ringing: StateFlow<String?> = _ringing

        /** Start ringing. Called from an exact alarm's receiver, which is allowed to start us. */
        fun ring(context: Context, id: String, title: String, body: String, mode: String = MODE_ALARM) {
            val intent =
                Intent(context, AlarmService::class.java).apply {
                    action = ACTION_RING
                    putExtra(ReminderScheduler.EXTRA_ID, id)
                    putExtra(ReminderScheduler.EXTRA_TITLE, title)
                    putExtra(ReminderScheduler.EXTRA_BODY, body)
                    putExtra(EXTRA_MODE, mode)
                }
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.w(TAG, "could not start the alarm service", it) }
        }

        fun stop(context: Context) {
            runCatching { context.startService(Intent(context, AlarmService::class.java).apply { action = ACTION_STOP }) }
        }

        fun snooze(context: Context) {
            runCatching { context.startService(Intent(context, AlarmService::class.java).apply { action = ACTION_SNOOZE }) }
        }

        /** A dismiss was answered: the auto-snooze count starts over next time. */
        fun answered(id: String) {
            autoSnoozes.remove(id)
        }

        private fun service(context: Context, action: String, id: String): PendingIntent =
            PendingIntent.getService(
                context,
                ("$action:$id").hashCode(),
                Intent(context, AlarmService::class.java).apply { this.action = action },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
