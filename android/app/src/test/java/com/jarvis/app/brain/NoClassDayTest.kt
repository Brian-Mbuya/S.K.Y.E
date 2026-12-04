package com.jarvis.app.brain

import androidx.test.core.app.ApplicationProvider
import com.jarvis.app.data.local.CachedCourse
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.di.AppContainer
import com.jarvis.app.sensors.Routine
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Brian, 2026-10-28: "after i said no classes the day should be rescheduled without any classes only recommendations and
 * stuff i need to approve". His Wednesday, every class off: revision is not a block in his day. The gym is: since the
 * week's gym plan (2026-11-16) his gym days are his word, and with no timetable since 11-03 every day counted as "no
 * class", so the plan he asked for never showed (2026-11-17).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class NoClassDayTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val wednesday = LocalDate.of(2026, 10, 28)

    private fun slot(code: String, start: String, end: String) = CachedSlot("$code-2", "c-$code", code, code, 2, start, end, "SRP B01C", zone.id)

    private val slots = listOf(slot("COSC 428", "10:00", "13:00"), slot("COSC 435", "13:00", "16:00"), slot("COSC 464", "16:00", "19:00"))

    private fun day(cancel: Boolean, announced: Boolean = true): List<String> =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<android.app.Application>()
            val c = AppContainer(app)
            val db = c.database
            c.sensors.setRoutineJson(Routine.jarvisPlan().toJson())
            db.academicDao().replaceAll(slots.map { CachedCourse(it.courseId, it.courseCode, it.courseCode, "Y4S1", null) }, slots, emptyList())
            if (announced) announce(db, slots, wednesday)
            if (cancel) {
                for (s in slots) crossOff(db, s.courseCode, wednesday.toString(), 1L)
            }
            c.context.build(wednesday.atTime(8, 0).atZone(zone)).routineToday.map { it.key }
        }

    @Test
    fun `with classes the gym and revision are in his day`() {
        val keys = day(cancel = false)
        assertTrue(keys.toString(), "gym" in keys || "revision" in keys)
    }

    @Test
    fun `with every class off revision is an offer, not a block`() {
        val keys = day(cancel = true)
        assertTrue(keys.toString(), "revision" !in keys)
    }

    @Test
    fun `a timetable day the group never announced is a free day too`() {
        // 2026-11-03: no fixed timetable; the rows alone are no classes, so nothing is planned round them.
        val keys = day(cancel = false, announced = false)
        assertTrue(keys.toString(), "revision" !in keys)
    }

    @Test
    fun `his gym plan shows on a day with no class, with its workout`() {
        // 2026-11-17, a Tuesday with no class: the week's plan has a session at 17:00 (Lower A, or Monday's Upper A carried
        // when Monday was missed). On 686 there was no block at all.
        val tuesday = LocalDate.of(2026, 11, 17)
        val gym =
            runBlocking {
                val app = ApplicationProvider.getApplicationContext<android.app.Application>()
                val c = AppContainer(app)
                c.sensors.setRoutineJson(com.jarvis.app.sensors.RoutineSeeds.stated20261115(Routine.jarvisPlan())!!.toJson())
                c.context.build(tuesday.atTime(8, 0).atZone(zone)).routineToday.firstOrNull { it.key == "gym" }
            }
        assertTrue("no gym block", gym != null)
        assertTrue(gym!!.title, gym.title.contains("Upper A") || gym.title.contains("Lower A"))
        assertTrue(gym.start.toString(), gym.start.hour == 17)
        assertTrue(gym.exercises.toString(), gym.exercises.isNotEmpty())
    }
}
