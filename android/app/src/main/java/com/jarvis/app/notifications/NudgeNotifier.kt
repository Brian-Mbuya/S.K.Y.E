package com.jarvis.app.notifications

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.MainActivity
import com.jarvis.app.R
import com.jarvis.app.data.remote.NudgeFeedbackIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What Jarvis decided, raised on the phone by the phone (v5, 2026-09-20).
 *
 * The Dell decides; nothing about delivery depends on Firebase. The sensor
 * worker publishes its readings, asks for the decision in the same breath,
 * and if Jarvis spoke this raises it here — so a charge warning arrives
 * whether or not a push service ever does. A dying phone uses the urgent
 * channel, which sounds. Dismissing from the notification is the same
 * dismissal as on the screen, and counts towards "three and it stops".
 */
object NudgeNotifier {
    private const val NOTIFICATION_ID_BASE = 0x4A00

    fun notificationId(id: String): Int = NOTIFICATION_ID_BASE + (id.hashCode() and 0xFFFF)

    /** One fixed line per action — the same wording as the server and the screen. */
    val TITLES =
        mapOf(
            "LEAVE_FOR_CLASS" to "Time to leave",
            "SURFACE_COMMITMENT" to "You said you'd do this",
            "CHARGE_NOW" to "Charge your phone",
            "UNUSUAL_DRAIN" to "Battery draining faster than usual",
            "UNPLUG" to "Unplug",
            "TAKE_A_BREAK" to "Two hours on the screen",
            "FINANCIAL_WARNING" to "Money",
            "SLEEP_NOW" to "Sleep",
            "WAKE_UP" to "Up",
            "WIND_DOWN" to "Wind down",
            "CHARGE_OVERNIGHT" to "Charger, for the night",
            "CHARGE_BEFORE_LEAVING" to "Charge before you go",
            "CAT_AT_RISK" to "Revision gap",
        )

    fun show(context: Context, id: String, action: String, reasons: List<String>, urgent: Boolean) {
        if (
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        NotificationChannels.ensure(context)
        // The wake nag is the alarm clock it claims to be: the service rings
        // the chosen ringtone until he says he is up, page or no page.
        if (action == "WAKE_UP") {
            val body = reasons.take(2).joinToString("; ").replaceFirstChar { it.uppercase() }
            AlarmService.ring(context, id, TITLES.getValue(action), body, AlarmService.MODE_WAKE)
            return
        }
        val open =
            PendingIntent.getActivity(
                context,
                id.hashCode(),
                Intent(context, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val dismiss =
            PendingIntent.getBroadcast(
                context,
                ("nudge-dismiss:$id").hashCode(),
                Intent(context, NudgeReceiver::class.java).apply {
                    this.action = NudgeReceiver.ACTION_DISMISS
                    data = android.net.Uri.parse("jarvis://nudge/$id")
                    putExtra(NudgeReceiver.EXTRA_ID, id)
                    putExtra(NudgeReceiver.EXTRA_ACTION, action)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val body = reasons.take(2).joinToString("; ").replaceFirstChar { it.uppercase() }
        val title = TITLES[action] ?: action.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
        val builder =
            NotificationCompat.Builder(context, if (urgent) NotificationChannels.URGENT else NotificationChannels.JARVIS)
                .setSmallIcon(R.drawable.ic_stat_jarvis)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(if (urgent) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                // The shade forgets it when the screen does: a bedtime nag is not
                // left lying there for the morning.
                .setTimeoutAfter(com.jarvis.app.sensors.LocalJarvis.alertTtlMinutes(action) * 60_000L)
                .setContentIntent(open)
                .setDeleteIntent(dismiss)
                .addAction(0, "Dismiss", dismiss)
        // An urgent thing takes the screen with the chime.
        val page = if (urgent) AlarmActivity.nudgeIntent(context, id, title, body) else null
        if (page != null) {
            builder.setFullScreenIntent(
                PendingIntent.getActivity(context, ("nudge-page:$id").hashCode(), page, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
                true,
            )
        }
        runCatching { NotificationManagerCompat.from(context).notify(notificationId(id), builder.build()) }
        if (page != null) {
            val power = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            if (power?.isInteractive == true) runCatching { context.startActivity(page) }
        }
    }
}

/** A swipe or a Dismiss on a nudge notification: the same signal as on the screen. */
class NudgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DISMISS) return
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val action = intent.getStringExtra(EXTRA_ACTION) ?: return
        val app = context.applicationContext as? JarvisApp ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val count = app.container.sensors.recordDismissal(action)
                // A nag is asked for; dismissing it is "not now", never "never".
                val response = if (count >= 3 && action !in com.jarvis.app.sensors.LocalJarvis.NAG_ACTIONS) "stop_this" else "dismissed"
                // The phone's own log first — the gates read it — then the Dell.
                app.container.database.decisionDao().respond(id, response)
                com.jarvis.app.brain.EventLog.record(app.container.database, com.jarvis.app.brain.EventType.NOTIFICATION_DISMISSED, id, mapOf("action" to action), outcome = response)
                val token = app.container.settings.token.first()
                if (token.isNotBlank()) {
                    val api = app.container.api(app.container.settings.baseUrl.first())
                    val auth = "Bearer $token"
                    runCatching { com.jarvis.app.sensors.SensorWorker.syncDecisions(app.container, api, auth) }
                    // Decisions the Dell made itself (before the phone did) still take feedback there.
                    runCatching { api.nudgeFeedback(auth, id, NudgeFeedbackIn(response)) }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_DISMISS = "com.jarvis.app.action.NUDGE_DISMISS"
        const val EXTRA_ID = "nudge_id"
        const val EXTRA_ACTION = "nudge_action"
    }
}
