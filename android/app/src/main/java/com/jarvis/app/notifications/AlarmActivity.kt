package com.jarvis.app.notifications

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisTheme
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * A reminder, ringing (v5, 2026-09-20).
 *
 * A reminder the owner typed is an alarm: it turns the screen on over the
 * lock screen, plays the alarm sound on loop, vibrates, and stops only when
 * he says so. Snooze is ten minutes. Nothing here reads the network.
 */
class AlarmActivity : ComponentActivity() {
    private var player: MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(ReminderScheduler.EXTRA_ID).orEmpty()
        val title = intent.getStringExtra(ReminderScheduler.EXTRA_TITLE).orEmpty().ifBlank { "Reminder" }
        val body = intent.getStringExtra(ReminderScheduler.EXTRA_BODY).orEmpty()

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
        ring()

        setContent {
            JarvisTheme {
                Box(Modifier.fillMaxSize().background(JarvisColors.Background), contentAlignment = Alignment.Center) {
                    Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 18.sp,
                            color = JarvisColors.TextFaint,
                        )
                        Spacer(Modifier.height(18.dp))
                        Text(
                            title,
                            fontFamily = FontFamily.Serif,
                            fontSize = 34.sp,
                            lineHeight = 40.sp,
                            color = JarvisColors.Text,
                            textAlign = TextAlign.Center,
                        )
                        if (body.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Text(body, fontSize = 15.sp, color = JarvisColors.TextMuted, textAlign = TextAlign.Center)
                        }
                        Spacer(Modifier.height(48.dp))
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            BigButton("Dismiss", accent = true) { stop(id); finish() }
                            BigButton("Snooze ${ReminderScheduler.SNOOZE_MINUTES} min", accent = false) {
                                stop(id)
                                snooze(id)
                                finish()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun ring() {
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            player =
                MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                    )
                    setDataSource(this@AlarmActivity, uri)
                    isLooping = true
                    prepare()
                    start()
                }
        }
        runCatching {
            val vibrator =
                if (Build.VERSION.SDK_INT >= 31) (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
                else @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0))
        }
    }

    private fun stop(id: String) {
        runCatching { player?.stop(); player?.release() }
        player = null
        runCatching {
            val vibrator =
                if (Build.VERSION.SDK_INT >= 31) (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
                else @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            vibrator?.cancel()
        }
        if (id.isNotBlank()) NotificationManagerCompat.from(this).cancel(id.hashCode())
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
        fun intent(context: Context, source: Intent): Intent =
            Intent(context, AlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION
                putExtra(ReminderScheduler.EXTRA_ID, source.getStringExtra(ReminderScheduler.EXTRA_ID))
                putExtra(ReminderScheduler.EXTRA_TITLE, source.getStringExtra(ReminderScheduler.EXTRA_TITLE))
                putExtra(ReminderScheduler.EXTRA_BODY, source.getStringExtra(ReminderScheduler.EXTRA_BODY))
            }
    }
}

@androidx.compose.runtime.Composable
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
