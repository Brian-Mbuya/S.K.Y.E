package com.jarvis.app.notifications

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Permission state for notifications and exact alarms.
 *
 * Neither is requested at launch. `POST_NOTIFICATIONS` is asked for when the
 * user has something to be notified about — after the timetable exists — and
 * exact-alarm access only if they turn on precise class alarms. A denial is
 * explained once and then left alone; the app degrades to inexact alarms and
 * keeps working (ADR 0005).
 */
object ReminderPermissions {

    fun canNotify(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun needsRuntimeRequest(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun canScheduleExact(context: Context): Boolean = ReminderScheduler(context).canScheduleExact()

    /**
     * The system screen for exact alarms. There is no runtime dialog for this
     * one — the user has to be sent to settings, which is exactly why it is not
     * asked for until they choose precise alarms.
     */
    fun exactAlarmSettingsIntent(context: Context): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        } else {
            null
        }
}
