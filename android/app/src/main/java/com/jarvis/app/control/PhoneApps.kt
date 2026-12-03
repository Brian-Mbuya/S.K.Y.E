package com.jarvis.app.control

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony

/**
 * The phone's own apps, for what the phone already does well (2026-11-21, Brian: "strip features we can get from the
 * phone like the alarm … we just wire Skye to every part of the phone"). Each opens whichever app he chose as the
 * default for that job: his dialler, his SMS app, his camera, his browser, his files, his Clock, his calendar. Skye
 * never draws its own copy of them.
 */
object PhoneApps {
    enum class Role { PHONE, MESSAGES, CAMERA, BROWSER, FILES, CLOCK, CALENDAR, CONTACTS, MAPS, SETTINGS }

    fun intent(context: Context, role: Role): Intent? {
        val pm = context.packageManager
        val i =
            when (role) {
                Role.PHONE -> Intent(Intent.ACTION_DIAL)
                Role.MESSAGES ->
                    Telephony.Sms.getDefaultSmsPackage(context)?.let { pm.getLaunchIntentForPackage(it) }
                        ?: Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING)
                Role.CAMERA -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                Role.BROWSER -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER)
                Role.FILES ->
                    (if (android.os.Build.VERSION.SDK_INT >= 29) Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_FILES) else null)
                        ?.takeIf { it.resolveActivity(pm) != null }
                        ?: FILE_APPS.firstNotNullOfOrNull { pm.getLaunchIntentForPackage(it) }
                Role.CLOCK -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
                Role.CALENDAR -> Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/time/" + System.currentTimeMillis()))
                Role.CONTACTS -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CONTACTS)
                Role.MAPS -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MAPS)
                Role.SETTINGS -> Intent(Settings.ACTION_SETTINGS)
            }
        return i?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Open the app that does [role]; false when the phone has none. */
    fun open(context: Context, role: Role): Boolean = intent(context, role)?.let { runCatching { context.startActivity(it) }.isSuccess } ?: false

    /** A calendar event in his own calendar app, opened at it. */
    fun openEvent(context: Context, eventId: Long): Boolean =
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess

    /** A timer in the Clock app, started at once, no screen (Skye keeps no timer of its own). */
    fun timer(context: Context, minutes: Int, label: String = "Skye"): Boolean =
        runCatching {
            context.startActivity(
                Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, minutes * 60)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess

    /** File managers seen on his TECNO and on stock Android, for phones without a default for "files". */
    private val FILE_APPS = listOf("com.transsion.filemanagerx", "com.google.android.documentsui", "com.android.documentsui", "com.google.android.apps.nbu.files")
}
