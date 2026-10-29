package com.jarvis.app.notifications

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.lifecycleScope
import com.jarvis.app.R
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisTheme
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The page that takes the screen (v5, 2026-09-20).
 *
 * For an **alarm** — a reminder he typed, or the wake nag — it is only the
 * buttons: the ringing is [AlarmService]'s, so the sound does not depend on
 * this page being shown, and the page closes itself when the service stops.
 * An **urgent nudge** — a phone about to die — takes the screen with the
 * chime, played here, and one button. Nothing reads the network.
 */
class AlarmActivity : ComponentActivity() {
    private var player: MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_ALARM
        val id = intent.getStringExtra(ReminderScheduler.EXTRA_ID).orEmpty()
        val title = intent.getStringExtra(ReminderScheduler.EXTRA_TITLE).orEmpty().ifBlank { "Reminder" }
        val body = intent.getStringExtra(ReminderScheduler.EXTRA_BODY).orEmpty().takeUnless { it == "Reminder" }.orEmpty()
        val link = intent.getStringExtra(EXTRA_LINK)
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
        if (!alarm) chime()
        (applicationContext as? com.jarvis.app.JarvisApp)?.let { app ->
            lifecycleScope.launch { com.jarvis.app.brain.EventLog.record(app.container.database, com.jarvis.app.brain.EventType.NOTIFICATION_OPENED, id, mapOf("mode" to mode)) }
        }

        setContent {
            JarvisTheme {
                if (alarm) {
                    // The service stopped — answered from the notification, or
                    // it gave up. The page has nothing left to say.
                    val ringing by AlarmService.ringing.collectAsState()
                    LaunchedEffect(ringing) {
                        if (ringing == null) {
                            delay(150)
                            finish()
                        }
                    }
                }
                Box(Modifier.fillMaxSize().background(JarvisColors.Background), contentAlignment = Alignment.Center) {
                    Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(JarvisColors.Accent))
                        Spacer(Modifier.height(14.dp))
                        Text(
                            (if (mode == MODE_ALARM) "REMINDER · " else "SKYE · ") + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")),
                            fontFamily = com.jarvis.app.ui.theme.JarvisType.Data,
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
                            when {
                                mode == MODE_WAKE -> BigButton("I'm up", accent = true) { AlarmService.stop(this@AlarmActivity); finish() }
                                alarm -> {
                                    // An online class: Join stops the ringing and opens the meeting.
                                    link?.let { url ->
                                        BigButton("Join", accent = true) {
                                            AlarmService.stop(this@AlarmActivity)
                                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                            finish()
                                        }
                                    }
                                    BigButton("Dismiss", accent = link == null) { AlarmService.stop(this@AlarmActivity); finish() }
                                    BigButton("Snooze ${ReminderScheduler.SNOOZE_MINUTES} min", accent = false) {
                                        AlarmService.snooze(this@AlarmActivity)
                                        finish()
                                    }
                                }
                                else -> BigButton("OK", accent = true) { stopChime(id); finish() }
                            }
                        }
                    }
                }
            }
        }
    }

    /** The chime, once, for an urgent nudge. */
    private fun chime() {
        runCatching {
            player =
                MediaPlayer.create(this, R.raw.jarvis_chime).apply {
                    setAudioAttributes(
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                    )
                    start()
                }
        }
        runCatching { vibrator()?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 120, 80, 120), -1)) }
    }

    private fun vibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    private fun stopChime(nudgeId: String) {
        runCatching { player?.stop(); player?.release() }
        player = null
        runCatching { vibrator()?.cancel() }
        if (nudgeId.isNotBlank()) {
            lifecycleScope.launch { runCatching { NotificationManagerCompat.from(this@AlarmActivity).cancel(NudgeNotifier.notificationId(nudgeId)) } }
        }
    }

    override fun onDestroy() {
        runCatching { player?.release() }
        player = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_LINK = "link"
        private const val MODE_ALARM = AlarmService.MODE_ALARM
        private const val MODE_NUDGE = "nudge"
        private const val MODE_WAKE = AlarmService.MODE_WAKE

        /** The page for something [AlarmService] is ringing. */
        fun pageIntent(context: Context, id: String, mode: String, title: String, body: String, link: String? = null): Intent =
            Intent(context, AlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION
                data = Uri.parse("jarvis://alarm-page/$id")
                putExtra(EXTRA_MODE, mode)
                putExtra(ReminderScheduler.EXTRA_ID, id)
                putExtra(ReminderScheduler.EXTRA_TITLE, title)
                putExtra(ReminderScheduler.EXTRA_BODY, body)
                link?.let { putExtra(EXTRA_LINK, it) }
            }

        /** An urgent nudge's page: the chime, one button. */
        fun nudgeIntent(context: Context, id: String, title: String, body: String): Intent =
            Intent(context, AlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION
                data = Uri.parse("jarvis://nudge-page/$id")
                putExtra(EXTRA_MODE, MODE_NUDGE)
                putExtra(ReminderScheduler.EXTRA_ID, id)
                putExtra(ReminderScheduler.EXTRA_TITLE, title)
                putExtra(ReminderScheduler.EXTRA_BODY, body)
            }
    }
}

@Composable
private fun BigButton(label: String, accent: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(2.dp))
            .background(if (accent) JarvisColors.Accent else JarvisColors.Surface3)
            .clickable { onClick() }
            .padding(vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = if (accent) JarvisColors.OnAccent else JarvisColors.Text)
    }
}
