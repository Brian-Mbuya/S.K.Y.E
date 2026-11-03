package com.jarvis.app.brain

import androidx.test.core.app.ApplicationProvider
import com.jarvis.app.ai.Weather
import com.jarvis.app.data.local.CachedCourse
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.ReadingRow
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.di.AppContainer
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineSeeds
import com.jarvis.app.ui.Headlines
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * His days lived through the whole engine (2026-10-09, Brian: "there are a lot of bugs … simulate my days
 * and activities to look for other bugs"). Not the pure arms one by one: the real [ContextEngine] over a
 * real Room database, his timetable, his stated routine, his open CAT, and where he really was — a tick
 * every quarter hour from 06:00 to 23:45, with what he did (taking an offer) done as he did it. Every tick
 * is checked against what must never happen; every breach is printed with its time, and the test fails on
 * any. Each day's screen, tick by tick, is written to `build/sim/<day>.txt` to be read as he would see it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DaySimulationTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    private fun slot(code: String, weekday: Int, start: String, end: String, venue: String) = CachedSlot("$code-$weekday", "c-$code", code, code, weekday, start, end, venue, zone.id)

    /** His timetable, Y4S1. */
    private val slots =
        listOf(
            slot("COSC 434", 0, "13:00", "16:00", "SRP R403"),
            slot("COSC 472", 1, "07:00", "10:00", "BSR401"),
            slot("COSC 428", 2, "10:00", "13:00", "SRP B01C"),
            slot("COSC 435", 2, "13:00", "16:00", "BSL303"),
            slot("COSC 464", 2, "16:00", "19:00", "SRP B01A"),
            slot("COSC 451", 4, "07:00", "10:00", "BSL303"),
        )

    /** One day: where he was (from each hh:mm on), the weather the phone last fetched, and his reminders. */
    private class Day(
        val name: String,
        val date: LocalDate,
        val places: List<Pair<String, String>>,
        val weather: (ZonedDateTime) -> Weather? = { null },
        val reminders: List<Pair<String, String>> = emptyList(),
        /** He takes the first offer to go here, after 09:00. */
        val takes: String? = null,
        /** An hour after taking it, he says "not today" to it (2026-10-13: "not today doesn't work"). */
        val dropsTaken: Boolean = false,
    )

    @Test
    fun `tuesday - he takes the library, then says not today to it`() =
        simulate(
            Day("tuesday-not-today", LocalDate.of(2026, 10, 13), listOf("00:00" to "HOME"), takes = "LIBRARY", dropsTaken = true),
        )

    @Test
    fun `friday - home, the library from 12-11, home - with a morning drizzle reading that goes stale`() =
        simulate(
            Day(
                "friday", LocalDate.of(2026, 10, 9), listOf("00:00" to "HOME", "12:11" to "LIBRARY", "17:40" to "HOME"),
                // The 12:24 notice said "drizzle now" off a reading from the morning.
                weather = { t -> wx(t.withHour(7).withMinute(0), "drizzle", 25).takeIf { t.hour >= 7 } },
                reminders = listOf("13:30" to "Game"),
                takes = "LIBRARY",
            ),
        )

    @Test
    fun `monday - COSC 434 at 13-00, raining as he leaves`() =
        simulate(
            Day(
                "monday", LocalDate.of(2026, 10, 12), listOf("00:00" to "HOME", "12:40" to "CAMPUS", "16:40" to "HOME"),
                weather = { t -> if (t.hour in 11..13) wx(t.minusMinutes(10), "light rain", 80) else wx(t.minusMinutes(10), "partly cloudy", 10) },
            ),
        ) { day, trace ->
            // It rained as he left for class: he was told before he went.
            val told = trace.any { it.time.hour == 12 && it.time.minute <= 40 && it.notices.any { n -> n.startsWith("RAIN") } }
            if (!told) "no rain notice before he left for COSC 434 in the rain" else null
        }

    @Test
    fun `wednesday - three classes back to back on campus`() =
        simulate(Day("wednesday", LocalDate.of(2026, 10, 14), listOf("00:00" to "HOME", "09:35" to "CAMPUS", "19:30" to "HOME")))

    @Test
    fun `saturday - home, town in the afternoon, home`() =
        simulate(
            Day("saturday", LocalDate.of(2026, 10, 10), listOf("00:00" to "HOME", "15:00" to "TOWN", "18:10" to "HOME"), weather = { t -> wx(t.minusMinutes(20), "clear", 0) }),
        )

    @Test
    fun `saturday 10 october as he lived it - campus, the gym, home - gym in his hours, the visit counted, revision a trip`() =
        simulate(
            Day(
                "saturday-gym", LocalDate.of(2026, 10, 10),
                listOf("00:00" to "HOME", "10:37" to "CAMPUS", "10:50" to "GYM", "11:58" to "CAMPUS", "12:17" to "HOME"),
                weather = { t -> wx(t.minusMinutes(20), "partly cloudy", 10) },
            ),
        ) { _, trace ->
            // 2026-10-10, Brian: "gym was stated in How I Live 9am to 1pm on Saturdays yet I'm recommended 5pm"; "I was at the
            // gym, yet it didn't register it"; "I'm at home, it's saying revise — I only revise at the library".
            val gymOutside = trace.filter { k -> k.offers.any { it.startsWith("gym ") && !it.endsWith("in-hours") } }
            val counted = trace.any { it.time.hour == 11 && it.time.minute >= 15 && it.notices.any { n -> n.contains("At the gym") || n.contains("Gym done") } }
            val gymAfter = trace.filter { it.time.hour >= 12 }.filter { k -> k.offers.any { it.startsWith("gym ") } }
            val reviseHome = trace.filter { it.place == "HOME" && it.line.contains("NOW Revision") && !it.notices.any { n -> n.contains("at the library") } }
            // And offered at all, from home, in its hours: it never was, because home "does not allow gym".
            val offeredFromHome = trace.any { it.place == "HOME" && it.time.hour in 7..10 && it.offers.any { o -> o.startsWith("gym ") } }
            listOfNotNull(
                "the gym was never offered from home in its hours".takeIf { !offeredFromHome },
                gymOutside.firstOrNull()?.let { "%02d:%02d gym offered outside his Saturday hours: ${it.offers}".format(it.time.hour, it.time.minute) },
                "the gym visit was never noticed".takeIf { !counted },
                gymAfter.firstOrNull()?.let { "%02d:%02d gym still offered after he went: ${it.offers}".format(it.time.hour, it.time.minute) },
                reviseHome.firstOrNull()?.let { "%02d:%02d told to revise at home, not sent to the library".format(it.time.hour, it.time.minute) },
            ).joinToString("; ").ifBlank { null }
        }

    @Test
    fun `sunday - church in the morning`() =
        simulate(Day("sunday", LocalDate.of(2026, 10, 11), listOf("00:00" to "HOME", "09:50" to "CHURCH", "13:10" to "HOME")))

    @Test
    fun `sunday 11 october as he lived it - lecture hall, Hillside to study, the gym`() =
        simulate(Day("sunday-hillside", LocalDate.of(2026, 10, 11), listOf("00:00" to "HOME", "12:53" to "LECTURE_HALL", "13:11" to "HILLSIDE", "15:52" to "GYM", "17:30" to "HOME")))

    @Test
    fun `thursday - a long sitting at Hillside, his second study place`() =
        simulate(Day("thursday-hillside", LocalDate.of(2026, 10, 15), listOf("00:00" to "HOME", "10:00" to "HILLSIDE", "16:00" to "HOME")))

    @Test
    fun `tuesday - a 07-00 class he went to`() =
        simulate(Day("tuesday", LocalDate.of(2026, 10, 13), listOf("00:00" to "HOME", "06:45" to "CAMPUS", "10:20" to "HOME")))

    private fun wx(at: ZonedDateTime, now: String, rain: Int) = Weather(at.toInstant().toEpochMilli(), 21.0, now, 15.0, 26.0, rain, rain, 15.0, 26.0, 20)

    /** What the screen showed at one tick, for the trace and the day's own checks. */
    private data class Tick(val time: ZonedDateTime, val place: String, val line: String, val notices: List<String>, val offers: List<String> = emptyList())

    private fun simulate(day: Day, check: (Day, List<Tick>) -> String? = { _, _ -> null }) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val c = AppContainer(app)
        val db = c.database
        fun at(hm: String) = day.date.atTime(java.time.LocalTime.parse(hm)).atZone(zone)
        fun placeAt(t: ZonedDateTime) = day.places.last { !at(it.first).isAfter(t) }.second
        // His routine as it is stored on his phone: the week he stated (church, Rotaract, the gym's Saturday 09–13),
        // the 10-01 and 10-07 words, and "I only revise at the library" (10-10).
        val routine =
            Routine(enabled = true).let { RoutineSeeds.stated(it) ?: it }.let { RoutineSeeds.stated20261001(it) ?: it }
                .let { RoutineSeeds.stated20261007(it) ?: it }.let { RoutineSeeds.stated20261010(it) ?: it }
        c.sensors.setRoutineJson(routine.toJson())
        db.academicDao().replaceAll(slots.map { CachedCourse(it.courseId, it.courseCode, it.courseCode, "Y4S1", null) }.distinctBy { it.id }, slots, emptyList())
        // The class group announced the day's classes the evening before (2026-11-03: no fixed timetable).
        announce(db, slots, day.date)
        db.taskDao().put(listOf(CachedTask("t1", "COSC 434 — CAT (group project)", "", "pending", 0)))
        db.reminderDao().upsert(
            day.reminders.mapIndexed { i, (hm, title) -> ReminderEventEntity("local:r$i", 1, "reminder", "reminders", at(hm).toInstant().toEpochMilli(), title, "Reminder", true, "jarvis://today") },
        )
        val weatherPrefs = app.getSharedPreferences("jarvis_weather", android.content.Context.MODE_PRIVATE)
        val todaysClasses = slots.filter { it.weekday == day.date.dayOfWeek.value - 1 }.map { at(it.startTime) to at(it.endTime) }

        val breaches = mutableListOf<String>()
        val trace = mutableListOf<Tick>()
        var t = at("06:00")
        var last: String? = null
        var changedAt: Long? = null
        var took = false
        var tookAt: ZonedDateTime? = null
        var droppedKey: String? = null
        while (!t.isAfter(at("23:45"))) {
            val nowMs = t.toInstant().toEpochMilli()
            val place = placeAt(t)
            // What the worker writes as it senses: the place reading, and a change when there is one.
            db.readingDao().put(ReadingRow(source = "place", at = nowMs, json = """{"place":"$place"}"""))
            if (place != last) {
                EventLog.record(db, EventType.PLACE_CHANGED, place, mapOf("from" to last), at = nowMs)
                changedAt = nowMs
            }
            last = place
            val weather = day.weather(t)
            weather?.let { weatherPrefs.edit().putString("last", Json.encodeToString(Weather.serializer(), it)).commit() }
            val ctx = c.context.build(t, FreshSignals(place = place, screenOn = true, screenOnMinutes = 5))
            val clock = "%02d:%02d".format(t.hour, t.minute)

            if (!took && day.takes != null && t.hour >= 9) {
                ctx.suggestions.firstOrNull { it.place == day.takes }?.let { s ->
                    DayOptimizer.take(app, s)
                    took = true
                    tookAt = t
                }
            }
            // 0. "Not today" on what he took takes it off the day, and it stays off.
            if (day.dropsTaken && tookAt != null) {
                val pick = ctx.routineToday.firstOrNull { it.key.startsWith("pick:") }
                if (droppedKey == null && pick != null && !t.isBefore(tookAt!!.plusHours(1))) {
                    com.jarvis.app.capture.NotToday.add(app, day.date, pick.key)
                    droppedKey = pick.key
                } else if (droppedKey != null && ctx.routineToday.any { it.key == droppedKey }) {
                    breaches += "$clock \"$droppedKey\" is still on the day after \"not today\""
                }
            }

            // 1. Nothing offered to the place he is at, nothing in the night, nothing in the past, nothing over a class.
            for (s in ctx.suggestions) {
                if (s.place != null && PlaceCapabilities.samePlace(s.place, place)) breaches += "$clock offered \"${s.title}\" at ${s.place} while he is there"
                if (s.start.isBefore(t.minusMinutes(1))) breaches += "$clock offered \"${s.title}\" for ${s.start.toLocalTime()}, already past"
                // Out of the door from 20:00 is night; at home, a sitting before a 02:00 bed is not (his rule: bed = wake − 6 h).
                if ((s.place != null && s.start.hour >= 20) || s.start.hour >= 23 || s.start.hour < 6) breaches += "$clock offered \"${s.title}\" at night (${s.start.toLocalTime()})"
                if (todaysClasses.any { (a, b) -> s.start.isBefore(b) && s.end.isAfter(a) }) breaches += "$clock offered \"${s.title}\" ${s.start.toLocalTime()}–${s.end.toLocalTime()} over a class"
                if (s.kind == "study" && place == "LIBRARY") breaches += "$clock offered a sitting (\"${s.title}\") while he is at the library"
            }
            // 2. The plan never sends him out at night, never to where he already is, never over a class.
            for (item in ctx.routineToday) {
                val end = item.end
                if (end != null && !end.isAfter(item.start)) breaches += "$clock ${item.title} ends before it starts"
                val going = item.key.startsWith("pick:") && item.place != null
                if (going && !item.start.isBefore(t.withHour(20).withMinute(0)) && item.start.toLocalDate() == day.date) {
                    breaches += "$clock \"${item.title}\" planned at ${item.start.toLocalTime()} — out at night"
                }
                if (item.key.startsWith("pick:place:") && PlaceCapabilities.samePlace(item.place, place)) breaches += "$clock \"${item.title}\" while he is at ${item.place}"
                if (listOf(item.title, item.note.orEmpty()).any { it.contains("null") }) breaches += "$clock \"${item.title}\" says null"
                if (going && end != null && todaysClasses.any { (a, b) -> item.start.isBefore(b) && end.isAfter(a) }) breaches += "$clock \"${item.title}\" planned over a class"
            }
            // 3. NOW is never a trip to where he is, and a block that slipped is not chased into the night.
            val upcoming = Headlines.upcoming(ctx)
            val now = upcoming.firstOrNull { !it.start.isAfter(t) && (it.end?.isAfter(t) ?: false) }
            if (now != null && now.key?.startsWith("pick:place:") == true && now.venue != null && PlaceCapabilities.samePlace(now.venue, place)) {
                breaches += "$clock NOW \"${now.title}\" while he is at ${now.venue}"
            }
            if (now != null && now.key == "sleep" && t.hour in 9..20) breaches += "$clock NOW is sleep (${now.start.toLocalTime()}–${now.end?.toLocalTime()}) in the day"
            for (item in ctx.routineToday.filter { it.key.startsWith("pick:") }) {
                val note = item.note.orEmpty()
                if (note.startsWith("moved from")) breaches += "$clock a taken offer was chased: \"${item.title}\" $note"
            }
            // 3b. Revision on a day is never "for" that same day's class (2026-10-12: Tuesday's block said "COSC 472 for Tue").
            for (r in upcoming.filter { it.key == "revision" }) {
                val own = r.start.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
                if (r.title.contains(" for $own ")) breaches += "$clock ${r.start.toLocalDate()} \"${r.title}\" is for its own day"
            }
            // 4. No night starts after 03:00 ("Sleep 05:45–11:45" before a 13:00 class).
            for (n in upcoming.filter { it.key == "sleep" }) {
                if (n.start.hour in 4..11 || (n.start.hour == 3 && n.start.minute > 0)) breaches += "$clock a night planned to start at ${n.start.toLocalTime()} (${n.start.toLocalDate()})"
            }
            // 5. In the evening, tonight's sleep is on the day.
            if (t.hour >= 20) {
                val today = Headlines.today(upcoming, t)
                val tonight = upcoming.firstOrNull { it.key == "sleep" && it.start.isBefore(day.date.plusDays(1).atTime(6, 0).atZone(zone)) }
                if (tonight != null && today.none { it.key == "sleep" }) breaches += "$clock tonight's sleep (${tonight.start.toLocalTime()}) is not on the day"
            }
            // 6. In class, on time: never told to leave for it, never "late" for it.
            val inClass = todaysClasses.any { (a, b) -> !t.isBefore(a) && t.isBefore(b) } && PlaceCapabilities.samePlace(place, "CAMPUS")
            if (inClass) {
                ctx.nextClass?.takeIf { it.state in setOf(ClassState.LEAVE_NOW, ClassState.RUNNING_LATE, ClassState.MISSED, ClassState.PREPARE) && !t.isBefore(it.start) }
                    ?.let { breaches += "$clock in ${it.code} on campus, and it says ${it.state}" }
                ctx.interventions.filter { it.type == Intervention.TYPE_CLASS && it.status in setOf("LEAVE_NOW", "RUNNING_LATE", "MISSED") }
                    .forEach { breaches += "$clock in class, told \"${it.title}\" (${it.status})" }
            }
            // 7. A class long over is not still the one coming.
            ctx.nextClass?.let { nc ->
                if (t.isAfter(nc.end.plusMinutes(15)) && nc.state !in setOf(ClassState.DONE, ClassState.MISSED, ClassState.SKIPPED)) breaches += "$clock ${nc.code} ended ${nc.end.toLocalTime()} and is still ${nc.state}"
            }
            // 8. "Raining" only from a reading of the last 90 minutes; never "null" in a notice.
            for (i in ctx.interventions) {
                if (i.type == Intervention.TYPE_RAIN && i.title.startsWith("Raining") && (weather == null || nowMs - weather.at > 90 * 60_000L)) {
                    breaches += "$clock \"${i.title} · ${i.body}\" from a reading ${weather?.let { (nowMs - it.at) / 60_000L }} min old"
                }
                if ("null" in i.title || "null" in i.body) breaches += "$clock notice \"${i.title} · ${i.body}\" says null"
            }

            // 9. Put down, an hour after he last moved: not in a vehicle (2026-10-12: VEHICLE all night at home, because
            //    the place's last confirmation — every tick — was read as the time it changed).
            if (place == last && t.minute == 0 && changedAt?.let { nowMs - it >= 60 * 60_000L } == true) {
                val still = c.context.build(t, FreshSignals(place = place, screenOn = false, screenOnMinutes = 0))
                if (still.assessment.movement.value == Movement.VEHICLE) breaches += "$clock at $place for an hour, screen off, read as ${still.assessment.movement.value} (${still.assessment.movement.why.joinToString()})"
            }

            val next = upcoming.filter { it.start.isAfter(t) }.take(2).joinToString(" | ") { "${it.title} ${it.start.toLocalTime()}" + (it.venue?.let { v -> " @$v" } ?: "") }
            val line =
                "NOW ${now?.let { "${it.title} ${it.start.toLocalTime()}–${it.end?.toLocalTime()}" } ?: "—"} · NEXT $next · CLASS ${ctx.nextClass?.let { "${it.code} ${it.state} leave ${it.leaveAt.toLocalTime()}" } ?: "—"}" +
                    " · OFFERS ${ctx.suggestions.joinToString(", ") { "${it.title} ${it.start.toLocalTime()}" }.ifEmpty { "—" }}"
            val open = ctx.routine.gymOpen[t.dayOfWeek]
            val offers =
                ctx.suggestions.map { s ->
                    val inHours = open == null || (!s.start.toLocalTime().isBefore(open.first) && !s.end.toLocalTime().isAfter(open.second))
                    "${s.kind} ${s.start.toLocalTime()}" + if (inHours) " in-hours" else ""
                }
            trace += Tick(t, place, line, ctx.interventions.map { "${it.type} ${it.title} · ${it.body}" }, offers)
            t = t.plusMinutes(15)
        }
        check(day, trace)?.let { breaches += it }

        File("build/sim").mkdirs()
        File("build/sim/${day.name}.txt").writeText(
            buildString {
                var prev = ""
                for (k in trace) {
                    val text = "${k.place} ${k.line}" + k.notices.joinToString("") { "\n        ! $it" }
                    if (text != prev) appendLine("%02d:%02d %s".format(k.time.hour, k.time.minute, text))
                    prev = text
                }
            },
        )
        val distinct = breaches.distinctBy { it.substringAfter(' ').replace(Regex("""\d{2}:\d{2}"""), "") }
        distinct.forEach { println("BREACH ${day.name} $it") }
        println("${day.name}: ${breaches.size} breach(es), ${distinct.size} kinds")
        assertTrue("${day.name} breaches:\n" + distinct.joinToString("\n"), distinct.isEmpty())
    }
}
