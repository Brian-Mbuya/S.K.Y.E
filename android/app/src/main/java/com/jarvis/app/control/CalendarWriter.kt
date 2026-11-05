package com.jarvis.app.control

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.time.ZonedDateTime

/**
 * Events he tells Skye go into his own calendar (2026-10-29, Brian: "Give Skye actually read and write access to the
 * calendar"), through Android's CalendarContract: the phone's provider, synced by his Google account as any calendar app's
 * event is. No network from Skye. Only on his word (the bar), never from a message on its own, and only into a calendar he
 * owns. Reading stays in [com.jarvis.app.brain.CalendarEvents].
 */
object CalendarWriter {
    fun allowed(context: Context): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /**
     * His own calendar to write to: his Google account's own calendar (account type com.google, owned by that account),
     * so it syncs to Google (2026-11-05: build 609 wrote into the phone's "PC Sync" calendar); else the primary one he
     * can edit; else the first visible one he can edit. Null: none.
     */
    internal fun calendarId(context: Context): Long? {
        val cols = arrayOf(
            CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.VISIBLE,
            CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.OWNER_ACCOUNT,
        )
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, cols, null, null, null)?.use { c ->
            var google: Long? = null
            var primary: Long? = null
            var first: Long? = null
            while (c.moveToNext()) {
                val canWrite = c.getInt(2) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
                if (!canWrite || c.getInt(3) == 0) continue
                val id = c.getLong(0)
                if (google == null && c.getString(4) == "com.google" && c.getString(5) != null && c.getString(5).equals(c.getString(6), ignoreCase = true)) google = id
                if (primary == null && c.getInt(1) == 1) primary = id
                if (first == null) first = id
            }
            return google ?: primary ?: first
        }
        return null
    }

    /** Add an event; its row id, or null when not allowed or no calendar takes it. */
    fun add(context: Context, title: String, start: ZonedDateTime, end: ZonedDateTime, location: String? = null): Long? {
        if (!allowed(context)) return null
        val cal = runCatching { calendarId(context) }.getOrNull() ?: return null
        val v =
            ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, cal)
                put(CalendarContract.Events.TITLE, title)
                put(CalendarContract.Events.DTSTART, start.toInstant().toEpochMilli())
                put(CalendarContract.Events.DTEND, end.toInstant().toEpochMilli())
                put(CalendarContract.Events.EVENT_TIMEZONE, start.zone.id)
                location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
                put(CalendarContract.Events.DESCRIPTION, "Added by Skye")
            }
        return runCatching { context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v)?.lastPathSegment?.toLongOrNull() }.getOrNull()
    }

    /** Move an event he has (by its row id) to a new start, keeping its length. */
    fun move(context: Context, id: Long, start: ZonedDateTime, end: ZonedDateTime): Boolean {
        if (!allowed(context)) return false
        val v = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, start.toInstant().toEpochMilli())
            put(CalendarContract.Events.DTEND, end.toInstant().toEpochMilli())
        }
        return runCatching { context.contentResolver.update(android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), v, null, null) == 1 }.getOrDefault(false)
    }
}
