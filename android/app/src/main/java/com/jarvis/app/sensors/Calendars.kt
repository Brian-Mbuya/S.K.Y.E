package com.jarvis.app.sensors

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.jarvis.app.brain.CalendarEvent
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * His calendars, read on the phone (2026-09-25).
 *
 * Android keeps a local copy of every calendar his Google account syncs, so
 * this needs no sign-in, no network and no Dell — `READ_CALENDAR` and a query.
 * Declined and cancelled events and hidden calendars are left out. What is
 * read stays on the phone ([com.jarvis.app.brain.CalendarEvents]). Skye's own events (a `#skye` line) are left out.
 */
object Calendars {
    fun granted(context: Context): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private val PROJECTION =
        arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Instances.AVAILABILITY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.VISIBLE,
            CalendarContract.Instances.DESCRIPTION,
        )

    /** Every instance between [fromMs] and [toMs], soonest first; empty without the grant or on any failure. */
    fun read(context: Context, fromMs: Long, toMs: Long, zone: ZoneId): List<CalendarEvent> {
        if (!granted(context)) return emptyList()
        return runCatching {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, fromMs); ContentUris.appendId(it, toMs) }.build()
            val out = mutableListOf<CalendarEvent>()
            context.contentResolver.query(uri, PROJECTION, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(10) == 0) continue // a calendar he hid
                    if (c.getInt(9) == CalendarContract.Events.STATUS_CANCELED) continue
                    if (c.getInt(8) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    // Skye's own copy of a class or a CAT ([com.jarvis.app.control.CalendarMirror], 2026-11-05) is not a
                    // commitment someone else put in his day: it already counts as the class or the CAT.
                    if (com.jarvis.app.brain.CalendarPlan.keyIn(c.getString(11)) != null) continue
                    val allDay = c.getInt(4) == 1
                    // All-day instances are stored as UTC midnights; they are dates, not times.
                    val start =
                        if (allDay) Instant.ofEpochMilli(c.getLong(2)).atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(zone)
                        else Instant.ofEpochMilli(c.getLong(2)).atZone(zone)
                    val end =
                        if (allDay) Instant.ofEpochMilli(c.getLong(3)).atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(zone)
                        else Instant.ofEpochMilli(c.getLong(3)).atZone(zone)
                    out +=
                        CalendarEvent(
                            id = c.getLong(0),
                            title = c.getString(1).orEmpty(),
                            start = start,
                            end = if (end.isAfter(start)) end else start.plusHours(if (allDay) 24 else 1),
                            allDay = allDay,
                            location = c.getString(5),
                            calendar = c.getString(6),
                            busy = c.getInt(7) == CalendarContract.Events.AVAILABILITY_BUSY,
                        )
                }
            }
            out
        }.getOrDefault(emptyList())
    }
}
