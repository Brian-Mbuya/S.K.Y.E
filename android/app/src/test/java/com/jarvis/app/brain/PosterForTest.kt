package com.jarvis.app.brain

import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Fri 30 Oct: a meeting agreed in the fellowship chat (16:30) was renamed after the chat's newest line, "Jose turn off pls",
 * and showed on TODAY as that, with "leave 16:17". Only a post that carries the event's time or room names it.
 */
class PosterForTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val at = ZonedDateTime.of(2026, 10, 30, 15, 40, 0, 0, zone).toInstant().toEpochMilli()

    private val meeting =
        ScheduleChangeRow(
            id = 13, unit = "Chuka Love Fellowship meeting", kind = ScheduleChange.Kind.EVENT.name, date = "2026-10-30", time = "16:30", venue = null,
            source = "Chuka Love Fellowship · aloisndivo", excerpt = "agreed in Chuka Love Fellowship", confidence = 0.8,
            status = ScheduleChangeRow.ACCEPTED, createdAt = at, decidedAt = at,
        )

    private fun line(text: String, minutes: Long) =
        HeardMessage("m$minutes", "chuka love fellowship", "Chuka Love Fellowship", "aloisndivo", text, at + minutes * 60_000L, true, "FYI", "")

    @Test
    fun `an aside to Jose never names the meeting`() {
        assertNull(ClassChangeIntake.posterFor(meeting, listOf(line("Jose turn off pls", 5)), zone))
    }

    @Test
    fun `the poster with the meeting's own time does`() {
        val poster = line("Evening Fellowship\nToday 4:30pm at the chapel", 1)
        assertEquals(poster, ClassChangeIntake.posterFor(meeting, listOf(poster, line("Jose turn off pls", 5)), zone))
    }

    @Test
    fun `a row with neither time nor room is never renamed`() {
        assertNull(ClassChangeIntake.posterFor(meeting.copy(time = null), listOf(line("Evening Fellowship\nToday 4:30pm", 1)), zone))
    }
}
