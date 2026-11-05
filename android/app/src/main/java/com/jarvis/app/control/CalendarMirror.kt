package com.jarvis.app.control

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract
import com.jarvis.app.brain.CalendarPlan
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.sensors.Calendars
import java.time.ZonedDateTime

/**
 * Skye's classes and coursework in his own Google calendar (2026-11-05, Brian: "for actual read and write access for
 * stuff past the current week"). [CalendarPlan] decides; this reads Android's calendar and writes through
 * `CalendarContract`, which his Google account syncs like any calendar app's event. No network from Skye, no sign-in.
 *
 * Skye's events have no reminder of their own (Skye already rings for a class; a second ping from the calendar would be
 * nagging) and a `#skye <key>` line, the only events it ever edits or removes. Runs from the worker's tick, at most every
 * [EVERY_MS], or at once when what Skye wants changed.
 */
object CalendarMirror {
    private const val PREFS = "calendar_mirror"
    private const val EVERY_MS = 10L * 60_000L
    private const val SEP = "\u0001"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Off only if he says so (`adb shell` or a later setting); on by his ask. */
    fun enabled(context: Context): Boolean = prefs(context).getBoolean("on", true)

    fun setEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean("on", on).apply()

    /** What the last run did, for adb and the report: "2026-11-05T21:10 +3 ~1 -0 his:1". */
    fun lastRun(context: Context): String = prefs(context).getString("last", "never").orEmpty()

    fun tick(context: Context, ctx: JarvisContext, nowMs: Long = System.currentTimeMillis()) {
        if (!enabled(context) || !CalendarWriter.allowed(context) || !Calendars.granted(context)) return
        val p = prefs(context)
        val wants = CalendarPlan.wants(ctx.slots, ctx.changes, ctx.coursework, ctx.now)
        val sig = wants.joinToString("|") { "${it.key}=${it.title}@${CalendarPlan.startMs(it)}-${CalendarPlan.endMs(it)}" }.hashCode()
        if (sig == p.getInt("sig", 0) && nowMs - p.getLong("at", 0L) < EVERY_MS) return
        sync(context, wants, ctx.now, nowMs)
        p.edit().putInt("sig", sig).putLong("at", nowMs).apply()
    }

    private fun sync(context: Context, wants: List<CalendarPlan.Want>, now: ZonedDateTime, nowMs: Long) {
        val cal = CalendarWriter.calendarId(context) ?: return
        val p = prefs(context)
        val memoryAll =
            p.all.filterKeys { it.startsWith("w:") }.mapNotNull { (k, v) ->
                val parts = (v as? String)?.split(SEP) ?: return@mapNotNull null
                if (parts.size < 3) return@mapNotNull null
                k.removePrefix("w:") to CalendarPlan.Written(parts[0], parts[1].toLongOrNull() ?: return@mapNotNull null, parts[2].toLongOrNull() ?: return@mapNotNull null)
            }.toMap()
        val his = p.all.keys.filter { it.startsWith("his:") }.map { it.removePrefix("his:") }.toSet()
        val from = nowMs - 86_400_000L
        // Skye's events in another calendar (build 609 wrote into the phone's "PC Sync" one): moved over, i.e. removed
        // there and forgotten, so this run writes them into his Google calendar.
        val misplaced = runCatching { elsewhere(context, cal, from) }.getOrDefault(emptyList())
        if (misplaced.isNotEmpty()) {
            val e = p.edit()
            misplaced.forEach { (id, key) -> if (runCatching { delete(context, id) }.getOrDefault(false)) e.remove("w:$key") }
            e.commit()
        }
        val memory = memoryAll.filterKeys { k -> misplaced.none { it.second == k } }
        val haves = haves(context, from)
        // His own events (not Skye's) over the stretch Skye writes: to never put a second copy beside his.
        val own = Calendars.read(context, from, nowMs + 181L * 86_400_000L, now.zone)
        // Adopted: an event of Skye's it has no memory of (a reinstall) is taken as written, so it is still his to edit.
        val adopt = haves.filter { it.key !in memory }.associate { it.key to CalendarPlan.Written(it.title, it.startMs, it.endMs) }
        val ops = CalendarPlan.plan(wants, haves, memory + adopt, his, own, now)
        val edit = p.edit()
        adopt.forEach { (k, w) -> edit.putString("w:$k", "${w.title}$SEP${w.startMs}$SEP${w.endMs}") }
        var added = 0
        var moved = 0
        var removed = 0
        var handed = 0
        for (op in ops) {
            runCatching {
                when (op) {
                    is CalendarPlan.Op.Insert -> insert(context, cal, op.want)?.let {
                        added++
                        edit.putString("w:${op.want.key}", record(op.want))
                    }
                    is CalendarPlan.Op.Update -> if (update(context, op.eventId, op.want)) {
                        moved++
                        edit.putString("w:${op.want.key}", record(op.want))
                    }
                    is CalendarPlan.Op.Delete -> if (delete(context, op.eventId)) {
                        removed++
                        edit.remove("w:${op.key}")
                    }
                    is CalendarPlan.Op.Hands -> {
                        handed++
                        edit.putLong("his:${op.key}", nowMs).remove("w:${op.key}")
                    }
                }
            }
        }
        // Memory of what is long over is let go (a month), so the file does not grow for ever.
        p.all.forEach { (k, v) ->
            if (k.startsWith("w:")) {
                val end = (v as? String)?.split(SEP)?.getOrNull(2)?.toLongOrNull() ?: 0L
                if (end < nowMs - 30L * 86_400_000L) edit.remove(k)
            } else if (k.startsWith("his:") && ((v as? Long) ?: 0L) < nowMs - 200L * 86_400_000L) edit.remove(k)
        }
        edit.putString("last", "${now.toLocalDateTime().withNano(0)} wants:${wants.size} +$added ~$moved -$removed his:$handed")
        edit.apply()
    }

    private fun record(w: CalendarPlan.Want): String {
        val x = CalendarPlan.written(w)
        return "${x.title}$SEP${x.startMs}$SEP${x.endMs}"
    }

    /** Skye's events (id, key) from [fromMs] on that sit in a calendar other than [cal]. */
    private fun elsewhere(context: Context, cal: Long, fromMs: Long): List<Pair<Long, String>> {
        val cols = arrayOf(CalendarContract.Events._ID, CalendarContract.Events.DESCRIPTION)
        val where = "${CalendarContract.Events.DESCRIPTION} LIKE ? AND ${CalendarContract.Events.DELETED} = 0 AND ${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.CALENDAR_ID} != ?"
        val out = mutableListOf<Pair<Long, String>>()
        context.contentResolver.query(CalendarContract.Events.CONTENT_URI, cols, where, arrayOf("%${CalendarPlan.TAG.trim()}%", fromMs.toString(), cal.toString()), null)?.use { c ->
            while (c.moveToNext()) out += c.getLong(0) to (CalendarPlan.keyIn(c.getString(1)) ?: continue)
        }
        return out
    }

    /** Skye's events (a `#skye` line) from [fromMs] on, not deleted. */
    private fun haves(context: Context, fromMs: Long): List<CalendarPlan.Have> {
        val cols = arrayOf(CalendarContract.Events._ID, CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND, CalendarContract.Events.DESCRIPTION)
        val where = "${CalendarContract.Events.DESCRIPTION} LIKE ? AND ${CalendarContract.Events.DELETED} = 0 AND ${CalendarContract.Events.DTSTART} >= ?"
        val out = mutableListOf<CalendarPlan.Have>()
        context.contentResolver.query(CalendarContract.Events.CONTENT_URI, cols, where, arrayOf("%${CalendarPlan.TAG.trim()}%", fromMs.toString()), null)?.use { c ->
            while (c.moveToNext()) {
                val key = CalendarPlan.keyIn(c.getString(4)) ?: continue
                out += CalendarPlan.Have(c.getLong(0), key, c.getString(1).orEmpty(), c.getLong(2), if (c.isNull(3)) c.getLong(2) else c.getLong(3))
            }
        }
        return out
    }

    private fun values(w: CalendarPlan.Want): ContentValues =
        ContentValues().apply {
            put(CalendarContract.Events.TITLE, w.title)
            put(CalendarContract.Events.DTSTART, CalendarPlan.startMs(w))
            put(CalendarContract.Events.DTEND, CalendarPlan.endMs(w))
            put(CalendarContract.Events.ALL_DAY, if (w.allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (w.allDay) "UTC" else w.start.zone.id)
            if (w.location != null) put(CalendarContract.Events.EVENT_LOCATION, w.location) else putNull(CalendarContract.Events.EVENT_LOCATION)
            put(CalendarContract.Events.AVAILABILITY, if (w.busy) CalendarContract.Events.AVAILABILITY_BUSY else CalendarContract.Events.AVAILABILITY_FREE)
            put(CalendarContract.Events.HAS_ALARM, 0)
            put(CalendarContract.Events.DESCRIPTION, "Added by Skye. Change or delete it and Skye leaves it alone.\n${CalendarPlan.TAG}${w.key}")
        }

    private fun insert(context: Context, cal: Long, w: CalendarPlan.Want): Long? {
        val v = values(w).apply { put(CalendarContract.Events.CALENDAR_ID, cal) }
        return context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v)?.lastPathSegment?.toLongOrNull()
    }

    private fun update(context: Context, id: Long, w: CalendarPlan.Want): Boolean =
        context.contentResolver.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), values(w), null, null) == 1

    private fun delete(context: Context, id: Long): Boolean =
        context.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null) == 1
}
