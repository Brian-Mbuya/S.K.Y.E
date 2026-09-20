package com.jarvis.app.notifications

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.R
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisTheme
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * The page that takes the screen (v5, 2026-09-20).
 *
 * Two things earn it. A **reminder** he typed rings like an alarm clock —
 * over the lock screen, the ringtone he chose on loop, vibration, until he
 * says Dismiss or Snooze. An **urgent nudge** — a phone about to die — takes
 * the screen with the chime and one button. Nothing here reads the network.
 */
class AlarmActivity : ComponentActivity() {
    private var player: MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_ALARM
        val id = intent.getStringExtra(ReminderScheduler.EXTRA_ID).orEmpty()
        val title = intent.getStringExtra(ReminderScheduler.EXTRA_TITLE).orEmpty().ifBlank { "Reminder" }
        val body = intent.getStringExtra(ReminderScheduler.EXTRA_BODY).orEmpty()
        val alarm = mode == MODE_ALARM || mode == MODE_WAKE

        // Over the lock screen, screen on, like the clock app.
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (alarm) ring() else chime()

        setContent {
            JarvisTheme {
                Box(Modifier.fillMaxSize().background(JarvisColors.Background), contentAlignment = Alignment.Center) {
                    Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(JarvisColors.Accent))
                        Spacer(Modifier.height(14.dp))
                        Text(
                            (if (mode == MODE_ALARM) "REMINDER · " else "JARVIS · ") + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            letterSpacing = 2.sp,
                            color = JarvisColors.TextFaint,
                        )
                        Spacer(Modifier.height(22.dp))
                        Text(
                            title,
                            fontFamily = FontFamily.Serif,
                            fontSize = 34.sp,
                            lineHeight = 40.sp,
                            color = JarvisColors.Text,
                            textAlign = TextAlign.Center,
                        )
                        if (body.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text(body, fontSize = 15.sp, lineHeight = 21.sp, color = JarvisColors.TextMuted, textAlign = TextAlign.Center)
                        }
                        Spacer(Modifier.height(48.dp))
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (mode == MODE_WAKE) {
                                BigButton("I'm up", accent = true) { stop(null); finish() }
                            } else if (alarm) {
                                BigButton("Dismiss", accent = true) { stop(id); finish() }
                                BigButton("Snooze ${ReminderScheduler.SNOOZE_MINUTES} min", accent = false) {
                                    stop(id)
                                    snooze(id)
                                    finish()
                                }
                            } else {
                                BigButton("OK", accent = true) { stop(null); finish() }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun audio(): AudioAttributes =
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    /** The ringtone he chose in Settings, else the phone's alarm sound, on loop. */
    private fun ring() {
        val app = applicationContext as? JarvisApp
        val chosen = app?.let { runBlocking { runCatching { it.container.sensors.alarmRingtone.first() }.getOrNull() } }
        val uri = chosen?.let { Uri.parse(it) } ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        runCatching {
            player =
                MediaPlayer().apply {
                    setAudioAttributes(audio())
                    setDataSource(this@AlarmActivity, uri)
                    isLooping = true
                    prepare()
                    start()
                }
        }
        vibrate(longArrayOf(0, 700, 500), repeat = 0)
    }

    /** The chime, once. */
    private fun chime() {
        runCatching {
            player =
                MediaPlayer.create(this, R.raw.jarvis_chime).apply {
                    setAudioAttributes(audio())
                    start()
                }
        }
        vibrate(longArrayOf(0, 120, 80, 120), repeat = -1)
    }

    private fun vibrate(pattern: LongArray, repeat: Int) {
        runCatching { vibrator()?.vibrate(VibrationEffect.createWaveform(pattern, repeat)) }
    }

    private fun vibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    private fun stop(reminderId: String?) {
        runCatching { player?.stop(); player?.release() }
        player = null
        runCatching { vibrator()?.cancel() }
        if (!reminderId.isNullOrBlank()) NotificationManagerCompat.from(this).cancel(reminderId.hashCode())
    }

    private fun snooze(id: String) {
        val app = applicationContext as? JarvisApp ?: return
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                app.container.database.reminderDao().byId(id)?.let { ReminderScheduler(app).snooze(it) }
            }
        }
    }

    override fun onDestroy() {
        runCatching { player?.release() }
        player = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val MODE_ALARM = "alarm"
        private const val MODE_NUDGE = "nudge"
        private const val MODE_WAKE = "wake"

        fun intent(context: Context, source: Intent): Intent =
            Intent(context, AlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION
                putExtra(EXTRA_MODE, MODE_ALARM)
                putExtra(ReminderScheduler.EXTRA_ID, source.getStringExtra(ReminderScheduler.EXTRA_ID))
                putExtra(ReminderScheduler.EXTRA_TITLE, source.getStringExtra(ReminderScheduler.EXTRA_TITLE))
                putExtra(ReminderScheduler.EXTRA_BODY, source.getStringExtra(ReminderScheduler.EXTRA_BODY))
            }

        /** The wake nag: rings with the chosen ringtone until he says he is up. */
        fun wakeIntent(context: Context, id: String, title: String, body: String): Intent =
            nudgeIntent(context, id, title, body).putExtra(EXTRA_MODE, MODE_WAKE)

        fun nudgeIntent(context: Context, id: String, title: String, body: String): Intent =
            Intent(context, AlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION
                data = Uri.parse("jarvis://nudge-page/$id")
                putExtra(EXTRA_MODE, MODE_NUDGE)
                putExtra(ReminderScheduler.EXTRA_TITLE, title)
                putExtra(ReminderScheduler.EXTRA_BODY, body)
            }
    }
}

@Composable
private fun BigButton(label: String, accent: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (accent) JarvisColors.Accent else JarvisColors.Surface3)
            .clickable { onClick() }
            .padding(vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = if (accent) JarvisColors.OnAccent else JarvisColors.Text)
    }
}
