package com.jarvis.app.notifications

import android.Manifest
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.R
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.MoneyPlan
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * His daily cap (v3 T5): set from Home's money heads-up ("CAP AT 210/DAY"). When today's spending passes it, one
 * notification, private on the lock screen ("Near today's cap · unlock to see"), once a day. Exact code: the sum is
 * [Money.isSpend] over today's ledger rows; no model.
 */
object CapWatch {
    private const val PREFS = "cap_watch"
    private const val ID = 0x5CA9

    suspend fun check(app: JarvisApp, now: ZonedDateTime = ZonedDateTime.now()) {
        val cap = MoneyPlan.load(app).dailyCap ?: return
        val zone: ZoneId = now.zone
        val start = now.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val rows = app.container.database.ledgerDao().since(now.minusDays(8).toInstant().toEpochMilli())
        val reversed = Money.reversedCodes(rows)
        val today = rows.filter { it.at >= start && it.code !in reversed && Money.isSpend(it, rows) }.sumOf { it.amountKes }.toInt()
        if (today <= cap) return
        val day = now.toLocalDate().toString()
        val prefs = app.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        if (prefs.getString("warned", null) == day) return
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationChannels.ensure(app)
        val public = NotificationCompat.Builder(app, NotificationChannels.JARVIS).setSmallIcon(R.drawable.ic_stat_jarvis).setContentTitle("Past today's cap").setContentText("Unlock to see").build()
        val n =
            NotificationCompat.Builder(app, NotificationChannels.JARVIS)
                .setSmallIcon(R.drawable.ic_stat_jarvis)
                .setContentTitle("Past today's cap")
                .setContentText("KSh $today spent today · cap KSh $cap")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(public)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true)
                .build()
        runCatching { NotificationManagerCompat.from(app).notify(ID, n) }
        prefs.edit().putString("warned", day).apply()
    }
}
