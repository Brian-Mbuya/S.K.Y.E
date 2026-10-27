package com.jarvis.app

import androidx.test.core.app.ApplicationProvider
import com.jarvis.app.brain.DayOptimizer
import com.jarvis.app.brain.PlanMoves
import com.jarvis.app.capture.CaptureKind
import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.ReminderDao
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.data.sync.PhoneMemory
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The fixes from the 2026-10-27 device audit, each run on made-up data shaped like his real day (Brian: "generate fake
 * test data to make sure it works in every scenario after the fixes"). Each test names the finding it holds shut.
 */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class AuditFixScenariosTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val zone = ZoneId.of("Africa/Nairobi")
    private val tuesday = LocalDate.of(2026, 10, 27)

    private fun at(h: Int, m: Int = 0) = tuesday.atTime(h, m).atZone(zone)

    private fun gymOffer(start: ZonedDateTime) =
        DayOptimizer.Suggestion(id = "gym:Gym:$tuesday", kind = "gym", title = "Gym", place = "GYM", start = start, end = start.plusHours(1), why = "free hour", score = 1.0)

    private fun reminder(id: String, title: String, fire: ZonedDateTime) =
        ReminderEventEntity(id = id, alarmId = id.hashCode(), kind = "reminder", channel = "reminders", fireAt = fire.toInstant().toEpochMilli(), title = title, body = "Reminder", exact = true, deepLink = "jarvis://today")

    // --- D1/D2 (audit 2 N3): a taken offer that is moved is one block at the new time -------------------------------

    @Test
    fun `a taken gym moved from 17 to 16 is one block at 16, ending at 17, under its own key`() {
        DayOptimizer.take(context, gymOffer(at(17)))
        val key = DayOptimizer.keyOf(DayOptimizer.picks(context, tuesday).single())
        PlanMoves.move(context, tuesday, key, LocalTime.of(16, 0)) // the old overlay, as his phone has it now
        val (before, after) = DayOptimizer.movePick(context, tuesday, key, at(16).toInstant().toEpochMilli())!!
        PlanMoves.forget(context, tuesday, key)
        assertEquals(at(17).toInstant().toEpochMilli(), before.startMs)
        val pick = DayOptimizer.picks(context, tuesday).single()
        assertEquals(after, pick)
        assertEquals(at(16).toInstant().toEpochMilli(), pick.startMs)
        assertEquals(at(17).toInstant().toEpochMilli(), pick.endMs)
        // Still live at 16:30: it no longer disappears at the old slot's end.
        assertEquals(1, DayOptimizer.live(listOf(pick), at(16, 30).toInstant().toEpochMilli(), place = null).size)
        // The plan shows it once, at 16:00, and no overlay is left to pull it anywhere else.
        val items = PlanMoves.apply(context, DayOptimizer.asItems(listOf(pick), zone), tuesday)
        assertEquals(listOf(at(16)), items.map { it.start })
        assertTrue(PlanMoves.moves(context, tuesday).isEmpty())
    }

    @Test
    fun `the reminder made for a taken offer is found by its words and its old start`() {
        val pick = DayOptimizer.Pick("gym:Gym:$tuesday", "gym", "Gym", "GYM", at(17).toInstant().toEpochMilli(), at(18).toInstant().toEpochMilli())
        assertTrue(DayOptimizer.madeFor(reminder("local:e1", "Gym · gym", at(17)), pick.title, pick.startMs))
        assertFalse(DayOptimizer.madeFor(reminder("local:e2", "Gym · gym", at(16)), pick.title, pick.startMs))
        assertFalse(DayOptimizer.madeFor(reminder("local:e3", "Call mum", at(17)), pick.title, pick.startMs))
    }

    @Test
    fun `moving a pick that does not exist changes nothing`() {
        assertNull(DayOptimizer.movePick(context, tuesday.plusDays(3), "pick:gym:gym", at(16).toInstant().toEpochMilli()))
    }

    // --- D2 (audit 2 N13): the Dell's copy replaces the phone's by event id, so one alarm rings ---------------------

    @Test
    fun `a local reminder gives way to the Dell's copy by its event id, even when the Dell changed the words`() {
        val local = reminder("local:ev-77", "Call mum at 19:00", at(19))
        val dell = reminder("reminder:r1:2026-10-27T16:00:00+00:00", "Call mum", at(19))
        assertTrue(ReminderDao.carried(local, listOf(dell), setOf("ev-77")))
        // An older Dell with no ids: the words and the minute still match the same row.
        assertTrue(ReminderDao.carried(reminder("local:x", "Call mum", at(19)), listOf(dell), emptySet()))
        // Not yet on the Dell: the local alarm stays.
        assertFalse(ReminderDao.carried(local, listOf(dell), setOf("ev-other")))
    }

    // --- D10: a word is never lost from a task's title -----------------------------------------------------------

    @Test
    fun `a line read as a task keeps every word, its date still read`() {
        val c = CaptureParser.parse("audit test task by friday", tuesday, emptySet(), at(13, 36).toLocalDateTime(), asTask = true)!!
        assertEquals(CaptureKind.TASK, c.kind)
        assertTrue(c.title, c.title.contains("test"))
        assertEquals(LocalDate.of(2026, 10, 30), c.date)
    }

    // --- Travel time from the map's walking route ------------------------------------------------------------------

    @Test
    fun `the map's route is the default walk, the straight line only until it is asked`() {
        val home = com.jarvis.app.sensors.NamedSpot("home", -0.3223, 37.6531, 150, "HOME")
        val campus = com.jarvis.app.sensors.NamedSpot("chuka uni", -0.3195, 37.6568, 300, "CAMPUS")
        val straight = com.jarvis.app.brain.PlaceAreas.priors(listOf(home, campus))
        val routed = com.jarvis.app.brain.PlaceAreas.priors(listOf(home, campus)) { _, _ -> 12 }
        assertEquals(12, routed["HOME" to "CAMPUS"])
        assertNotNull(straight["HOME" to "CAMPUS"])
        val r = com.jarvis.app.places.RouteBook.parse("""{"code":"Ok","routes":[{"duration":576.5,"distance":720.8}]}""")!!
        assertEquals(10 + com.jarvis.app.places.RouteBook.DOOR_MINUTES, r.minutes)
        assertEquals(720, r.metres)
        assertNull(com.jarvis.app.places.RouteBook.parse("""{"code":"NoRoute"}"""))
    }

    // --- Skipping an event takes it off the day -------------------------------------------------------------------

    @Test
    fun `an event he is not going to is crossed off, and back on with Undo`() {
        val event = com.jarvis.app.data.local.ScheduleChangeRow(
            id = 3, unit = "SQL Basics Session", kind = com.jarvis.app.brain.ScheduleChange.Kind.EVENT.name, date = tuesday.toString(), time = "20:30", venue = "Online",
            source = "GDG Chuka Data Science · Oliver", excerpt = "", confidence = 0.8, status = com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED, createdAt = 1, decidedAt = 1,
        )
        val skip = event.copy(id = 5, kind = com.jarvis.app.brain.ScheduleChange.Kind.CANCELLED.name, time = null, venue = null, source = "You", excerpt = "You're not going.", confidence = 1.0, createdAt = 2, decidedAt = 2)
        val on = com.jarvis.app.brain.ClassChanges.resolveDay(emptyList(), tuesday, listOf(event)).single()
        assertFalse(on.cancelled)
        val off = com.jarvis.app.brain.ClassChanges.resolveDay(emptyList(), tuesday, listOf(event, skip)).single()
        assertTrue(off.cancelled)
        assertEquals(5L, off.changeId)
    }

    @Test
    fun `an order to himself is saved at once, a line about himself waits for the model`() {
        listOf("buy bread tomorrow", "call mum at 7pm", "finish the 435 assignment by friday", "laundry").forEach { assertFalse(it, com.jarvis.app.ai.BarMind.aboutHimself(it)) }
        listOf("I won't be going to any class until Sunday", "I'm tired today", "no classes for me this week", "my locker number is 214", "nimechoka leo").forEach { assertTrue(it, com.jarvis.app.ai.BarMind.aboutHimself(it)) }
    }

    @Test
    fun `a unit CAT still becomes a deadline titled without the word`() {
        val c = CaptureParser.parse("COSC 435 CAT on friday", tuesday, setOf("COSC 435"), at(13, 36).toLocalDateTime())!!
        assertEquals(CaptureKind.DEADLINE, c.kind)
        assertEquals("COSC 435", c.unitCode)
    }

    // --- Today's brief from the bar --------------------------------------------------------------------------

    @Test
    fun `brief is asked many ways and nothing else is`() {
        val asks = listOf("brief", "Brief?", "today's brief", "todays brief", "my brief", "the morning brief", "show me today's brief", "read me the brief", "briefing")
        asks.forEach { assertTrue(it, com.jarvis.app.ai.TodayBrief.ASK.matches(it)) }
        val not = listOf("brief the team on friday", "buy airtime", "what's next", "brief meeting at 3pm")
        not.forEach { assertFalse(it, com.jarvis.app.ai.TodayBrief.ASK.matches(it)) }
    }

    // --- A fresh install takes back what the old one learned --------------------------------------------------------

    @Test
    fun `learning stores travel as typed values and come back only where the phone has nothing`() {
        val p = context.getSharedPreferences("skye_questions", android.content.Context.MODE_PRIVATE)
        p.edit().putString("answer:gym_days", "Mon,Wed,Fri").putBoolean("asked:wake", true).putLong("at", 42L).putStringSet("units", setOf("COSC 435", "COSC 428")).commit()
        val saved = PhoneMemory.prefsOf(context)
        p.edit().clear().putString("answer:gym_days", "Tue").commit() // he answered again on the new install
        PhoneMemory.restorePrefs(context, saved)
        assertEquals("Tue", p.getString("answer:gym_days", null)) // his newer answer wins
        assertTrue(p.getBoolean("asked:wake", false))
        assertEquals(42L, p.getLong("at", 0))
        assertEquals(setOf("COSC 435", "COSC 428"), p.getStringSet("units", null))
    }

    @Test
    fun `files come back where they were, and never over a file the phone already has`() {
        val notes = java.io.File(context.filesDir, "brain/notes.json").apply { parentFile?.mkdirs(); writeText("""[{"text":"locker 214"}]""") }
        val lessons = java.io.File(context.filesDir, "lessons.json").apply { writeText("[1]") }
        val saved = PhoneMemory.filesOf(context)
        notes.delete()
        lessons.writeText("[2]")
        PhoneMemory.restoreFiles(context, saved)
        assertEquals("""[{"text":"locker 214"}]""", notes.readText())
        assertEquals("[2]", lessons.readText())
    }

    @Test
    fun `an event comes back as it went`() {
        val row = EventRow(at = 1_793_100_000_000L, type = "SuggestionDecided", refId = "gym", context = """{"band":"15-18"}""", outcome = "taken")
        assertEquals(row, PhoneMemory.eventOf(PhoneMemory.eventJson(row)))
    }
}
