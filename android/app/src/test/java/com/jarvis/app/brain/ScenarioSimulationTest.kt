package com.jarvis.app.brain

import androidx.test.core.app.ApplicationProvider
import com.jarvis.app.data.local.CachedCourse
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.di.AppContainer
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineSeeds
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Skye's day planner put through many days (2026-11-25, Brian: "run like a lot of iterations and simulations and put
 * Skye in a lot of scenarios … if with 3 months of my data Skye just does this then how will he fare for a new user").
 * The real [ContextEngine] over Room, [DayTick.build] for today and [DayTick.tomorrow] for the evening, a tick an hour.
 * Fixed scenarios are the failures he met on 24–25 Nov; random ones are seeded days of classes, events, tasks and
 * coursework, for him (his routine) and for a brand-new user (nothing stated, nothing learned). Every tick is checked
 * against rules that must never break; every breach is printed and fails the test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ScenarioSimulationTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    private fun slot(code: String, weekday: Int, start: String, end: String, venue: String) = CachedSlot("$code-$weekday", "c-$code", code, code, weekday, start, end, venue, zone.id)

    private val hisSlots =
        listOf(
            slot("COSC 434", 0, "13:00", "16:00", "SRP R403"),
            slot("COSC 472", 1, "07:00", "10:00", "BSR401"),
            slot("COSC 428", 2, "10:00", "13:00", "SRP B01C"),
            slot("COSC 435", 2, "13:00", "16:00", "BSL303"),
            slot("COSC 464", 2, "16:00", "19:00", "SRP B01A"),
            slot("COSC 451", 4, "07:00", "10:00", "BSL303"),
        )

    private data class World(
        val name: String,
        val date: LocalDate,
        val newUser: Boolean = false,
        val slots: List<CachedSlot> = emptyList(),
        val tasks: List<CachedTask> = emptyList(),
        val changes: List<ScheduleChangeRow> = emptyList(),
        /** Units whose classes the group announced for [date]. */
        val announced: Boolean = true,
    )

    private fun change(unit: String, kind: String, date: LocalDate, time: String?, excerpt: String, venue: String? = null) =
        ScheduleChangeRow(unit = unit, kind = kind, date = date.toString(), time = time, venue = venue, source = "EB1/CS/23", excerpt = excerpt, confidence = 0.8, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0)

    /** Runs [w] hour by hour; returns every breach, "name hh:mm: what". */
    private fun run(w: World): List<String> = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val c = AppContainer(app)
        val db = c.database
        // Each world starts empty: no rows or picks left from the one before.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { db.clearAllTables() }
        listOf("jarvis_picks", "skye_day_pins", "skye_day_rings", "jarvis_gym_pattern").forEach { app.getSharedPreferences(it, android.content.Context.MODE_PRIVATE).edit().clear().commit() }
        val routine = if (w.newUser) Routine(enabled = false) else Routine(enabled = true).let { RoutineSeeds.stated(it) ?: it }.let { RoutineSeeds.stated20261010(it) ?: it }
        c.sensors.setRoutineJson(routine.toJson())
        if (w.slots.isNotEmpty()) db.academicDao().replaceAll(w.slots.map { CachedCourse(it.courseId, it.courseCode, it.courseCode, "Y4S1", null) }.distinctBy { it.id }, w.slots, emptyList())
        if (w.announced) announce(db, w.slots, w.date)
        if (w.tasks.isNotEmpty()) db.taskDao().put(w.tasks)
        w.changes.forEach { db.scheduleChangeDao().put(it) }
        val out = mutableListOf<String>()
        for (h in 7..22) {
            val t = w.date.atTime(h, 5).atZone(zone)
            val ctx = runCatching { c.context.build(t, FreshSignals(place = "HOME", screenOn = true, screenOnMinutes = 5)) }.getOrElse { e -> out += "${w.name} %02d:05: the context did not build: $e".format(h); continue }
            val clock = "%02d:05".format(h)
            val today = runCatching { DayTick.build(app, ctx) }.getOrElse { e -> out += "${w.name} $clock: the day did not plan: $e"; continue }
            val tomorrow = if (h >= 17) runCatching { DayTick.tomorrow(app, ctx) }.getOrElse { e -> out += "${w.name} $clock: tomorrow did not plan: $e"; null } else null
            for ((label, plan) in listOfNotNull("today" to today, tomorrow?.let { "tomorrow" to it })) {
                val entries = plan.plan.entries
                for (e in entries) {
                    val at = e.start.toLocalTime()
                    val gym = e.title.contains("gym", ignoreCase = true)
                    // R1 — the gym is never put later than 20:00, nor before 05:00.
                    if (gym && e.placed && (at.isAfter(LocalTime.of(20, 0)) || at.isBefore(LocalTime.of(5, 0)))) out += "${w.name} $clock $label: gym placed at $at"
                    // R2 — Skye places nothing in the night (00:00–05:00) or after 23:00.
                    if (e.placed && (at.isBefore(LocalTime.of(5, 0)) || at.isAfter(LocalTime.of(23, 0)))) out += "${w.name} $clock $label: «${e.title}» placed at $at"
                    // R3 — a CAT dated later is never "overdue".
                    if (e.why.contains("overdue") && w.changes.any { it.kind == "ASSESSMENT" && LocalDate.parse(it.date).isAfter(e.start.toLocalDate()) && e.title.contains(it.unit, ignoreCase = true) }) out += "${w.name} $clock $label: «${e.title}» overdue though its CAT is later"
                }
                // R4 — nothing Skye placed overlaps a class or another placed block.
                val placed = entries.filter { it.placed }
                for (a in placed) for (b in entries) {
                    if (a === b || b.kind == DayPlan.Kind.REMINDER) continue
                    if (a.start.isBefore(b.end) && b.start.isBefore(a.end) && (b.kind == DayPlan.Kind.CLASS || (b.placed && a.id < b.id))) out += "${w.name} $clock $label: «${a.title}» ${a.start.toLocalTime()} overlaps «${b.title}» ${b.start.toLocalTime()}"
                }
                // R5 — work handed in at a class: none of that unit's work after it.
                val handedIn = TomorrowPlan.deliveries(w.changes, w.tasks.map { it.title }, w.date.minusDays(1), w.date.plusDays(1), zone)
                for ((u, deliveredAt) in handedIn) for (e in entries) {
                    if (e.kind != DayPlan.Kind.CLASS && e.title.uppercase().contains(u) && e.start.isAfter(deliveredAt)) out += "${w.name} $clock $label: «${e.title}» after $u was handed in"
                }
            }
        }
        out.distinct()
    }

    /** 25 Nov as he had it: 428 presented at 08:00, a 464 class 16–19 announced that morning, the 464 CAT on 2 Dec. */
    @Test
    fun `his wednesday 25 november`() {
        val wed = LocalDate.of(2026, 11, 25)
        val w =
            World(
                "wed-25-nov", wed, slots = hisSlots,
                tasks = listOf(
                    CachedTask("t1", "COSC 428 — group presentation", "", "pending", 0),
                    CachedTask("t2", "COSC 428 — assignment", "", "pending", 0),
                    CachedTask("t3", "COSC 464 CAT/test Wednesday", "", "pending", 0),
                    CachedTask("t4", "COSC 434 — assignment", "", "pending", 0),
                ),
                changes = listOf(
                    change("COSC 428", "MOVED", wed, "08:00", "COSC 428 Kesho 8am."),
                    change("COSC 464", "ASSESSMENT", LocalDate.of(2026, 12, 2), null, "Cosc 464 cat 2nd dec"),
                    change("COSC 464", "VENUE", wed, null, "Cosc 464 computer lab 5", venue = "LAB 5"),
                ),
            )
        val breaches = run(w)
        assertTrue(breaches.joinToString("\n"), breaches.isEmpty())
    }

    /** A brand-new user: no routine, no timetable, no tasks. Skye must still plan without nonsense. */
    @Test
    fun `a new user with nothing yet`() {
        val breaches = run(World("new-user", LocalDate.of(2026, 11, 26), newUser = true, announced = false))
        assertTrue(breaches.joinToString("\n"), breaches.isEmpty())
    }

    /** Seeded random days for him and for a new user: classes, chat events, tasks, coursework with and without dates. */
    @Test
    fun `random days`() {
        val all = mutableListOf<String>()
        val units = listOf("COSC 428", "COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 482")
        for (seed in 1..40) {
            val r = Random(seed)
            val date = LocalDate.of(2026, 11, 23).plusDays(r.nextLong(0, 14))
            val newUser = seed % 4 == 0
            val slots = (0 until r.nextInt(0, 4)).map { i ->
                val start = r.nextInt(7, 17)
                slot(units[(seed + i) % units.size], date.dayOfWeek.value - 1, "%02d:00".format(start), "%02d:00".format((start + r.nextInt(1, 4)).coerceAtMost(21)), "R${r.nextInt(1, 9)}")
            }.distinctBy { it.courseCode }
            val tasks = (0 until r.nextInt(0, 6)).map { i ->
                val unit = units[r.nextInt(units.size)]
                val title = listOf("$unit — assignment", "$unit — CAT/test ${date.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }}", "Buy airtime", "$unit — group presentation", "Call home")[r.nextInt(5)]
                CachedTask("r$seed-$i", title, "", "pending", 0)
            }.distinctBy { it.title }
            val changes = buildList {
                if (r.nextBoolean() && slots.isNotEmpty()) add(change(slots[0].courseCode, "MOVED", date, "%02d:00".format(r.nextInt(7, 18)), "${slots[0].courseCode} kesho ${r.nextInt(7, 12)}am. present your project"))
                if (r.nextBoolean()) add(change(units[r.nextInt(units.size)], "ASSESSMENT", date.plusDays(r.nextLong(1, 10)), null, "cat on that day"))
                if (r.nextInt(3) == 0) add(change("Fellowship", "EVENT", date, "19:00", "Come for the fellowship"))
            }
            all += run(World("seed-$seed", date, newUser, slots, tasks, changes))
        }
        assertTrue("${all.size} breaches:\n" + all.take(60).joinToString("\n"), all.isEmpty())
    }
}
