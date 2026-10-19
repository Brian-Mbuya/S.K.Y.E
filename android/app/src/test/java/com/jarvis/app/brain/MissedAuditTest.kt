package com.jarvis.app.brain

import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.notifications.AlarmTrail
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "I missed this" (Brian's pack, 2026-10-19): what passed, what Skye made of it, what kept it from him. */
class MissedAuditTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val today = LocalDate.of(2026, 10, 19)
    private val now = today.atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
    private val heard = today.minusDays(5).atTime(18, 20).atZone(zone).toInstant().toEpochMilli()

    private fun event(id: Long, title: String, date: String, status: String, time: String? = "14:00") =
        ScheduleChangeRow(id, title, ScheduleChange.Kind.EVENT.name, date, time, "Pambo City", "Chuka Fits · Kev", "Pop-up", 0.75, status, heard, null)

    @Test
    fun `an event never added is unconfirmed, not a missed booking, and one heard twice is one line`() {
        val items =
            MissedAudit.items(
                listOf(event(1, "Chuka Fits Pop-up", "2026-10-17", ScheduleChangeRow.EXPIRED), event(2, "Chuka Fits Pop-up", "2026-10-17", ScheduleChangeRow.SUPERSEDED), event(3, "Fellowship", "2026-10-18", ScheduleChangeRow.ACCEPTED, "10:00")),
                emptyList(), today, now, zone,
            )
        assertEquals(listOf("Fellowship", "Chuka Fits Pop-up"), items.map { it.title })
        assertTrue(items[1].line, items[1].line.contains("never added (unconfirmed"))
        assertTrue(items[1].line, items[1].line.contains("heard Wed 14 Oct 18:20 from Chuka Fits"))
        assertTrue(items[0].line.contains("you added it"))
    }

    @Test
    fun `an alarm that was never armed says so, and one still ahead is not listed`() {
        val due = today.atTime(6, 30).atZone(zone).toInstant().toEpochMilli()
        val trails =
            listOf(
                AlarmTrail.Alarm("local:w", "Wake up", due, listOf(AlarmTrail.Step(AlarmTrail.NOT_ARMED, due - 3_600_000, "inexact: exact alarms not allowed"))),
                AlarmTrail.Alarm("local:x", "Gym", now + 3_600_000, listOf(AlarmTrail.Step(AlarmTrail.NOT_ARMED, now, ""))),
            )
        val items = MissedAudit.items(emptyList(), trails, today, now, zone)
        assertEquals(1, items.size)
        assertEquals("Wake up · Mon 19 Oct 06:30 — not armed (inexact: exact alarms not allowed); it never fired", items.single().line)
    }

    @Test
    fun `an event still ahead is not missed`() {
        assertTrue(MissedAudit.items(listOf(event(1, "Prison Visit", "2026-10-19", ScheduleChangeRow.PROPOSED, "22:00")), emptyList(), today, now, zone).isEmpty())
    }
}
