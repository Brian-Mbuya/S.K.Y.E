package com.jarvis.app.ui

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/** One row per thing: the same debate from a chat, a reminder and the calendar is one row. Different classes stay apart. */
class OneEachTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    private fun at(h: Int, m: Int = 0, day: Int = 13) = ZonedDateTime.of(2026, 11, day, h, m, 0, 0, zone)

    private fun c(id: String, title: String, start: ZonedDateTime, kind: Commitment.Kind, place: String? = null, status: CommitStatus = CommitStatus.CONFIRMED) =
        ResolvedCommitment(id, title, start, null, place, kind, Category.OTHER, status, "")

    @Test
    fun theSameThingHeardThreeTimesIsOneRow() {
        val out =
            Resolve.oneEach(
                listOf(
                    c("class:Virtual Debate:2026-11-13", "Virtual Debate", at(20), Commitment.Kind.EVENT),
                    c("reminder:9", "Virtual Debate at 8pm", at(20), Commitment.Kind.REMINDER),
                    c("calendar:4:2026-11-13", "Virtual debate", at(19, 50), Commitment.Kind.EVENT, place = "Google Meet"),
                ),
            )
        assertEquals(1, out.size)
        assertEquals("calendar:4:2026-11-13", out[0].id)
    }

    @Test
    fun theBestCopyTakesAPlaceItLacked() {
        val out =
            Resolve.oneEach(
                listOf(
                    c("class:COSC 434:2026-11-13", "COSC 434", at(13), Commitment.Kind.CLASS),
                    c("class:COSC 434 x:2026-11-13", "COSC 434 class", at(13, 10), Commitment.Kind.EVENT, place = "SRP R403"),
                ),
            )
        assertEquals(1, out.size)
        assertEquals("SRP R403", out[0].place)
    }

    @Test
    fun differentThingsStayApart() {
        val out =
            Resolve.oneEach(
                listOf(
                    c("class:COSC 434:2026-11-13", "COSC 434", at(13), Commitment.Kind.CLASS),
                    c("class:COSC 435:2026-11-13", "COSC 435", at(13), Commitment.Kind.CLASS),
                    c("reminder:1", "Virtual Debate", at(20), Commitment.Kind.REMINDER),
                    c("reminder:2", "Virtual Debate", at(20, day = 14), Commitment.Kind.REMINDER),
                    c("routine:supper:2026-11-13", "Supper", at(21), Commitment.Kind.ROUTINE),
                ),
            )
        assertEquals(5, out.size)
    }

    @Test
    fun aCancelledClassSpeaksForItsReminder() {
        val out =
            Resolve.oneEach(
                listOf(
                    c("reminder:3", "COSC 428 class", at(10), Commitment.Kind.REMINDER),
                    c("class:COSC 428:2026-11-13", "COSC 428", at(10), Commitment.Kind.CLASS, status = CommitStatus.CANCELLED),
                ),
            )
        assertEquals(1, out.size)
        assertEquals(CommitStatus.CANCELLED, out[0].status)
    }
}
