package com.jarvis.app.notifications

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.app.MainActivity
import com.jarvis.app.R
import com.jarvis.app.brain.FilmSlots

/** The notice at a watch slot: one tap to HOME, where Skye asks how he is. No sound of its own beyond "Skye says". */
object FilmNotifier {
    private const val ID = 0x4F11

    fun show(context: Context, slot: FilmSlots.Slot) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationChannels.ensure(context)
        val open =
            PendingIntent.getActivity(
                context,
                ID,
                Intent(context, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val hours = if (slot.minutes >= 60) "${slot.minutes / 60} h" else "${slot.minutes} min"
        val note =
            NotificationCompat.Builder(context, NotificationChannels.JARVIS)
                .setSmallIcon(R.drawable.ic_stat_jarvis)
                .setContentTitle("You're free for $hours")
                .setContentText("How are you? Skye has something to watch.")
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
        runCatching { NotificationManagerCompat.from(context).notify(ID, note) }
    }
}
