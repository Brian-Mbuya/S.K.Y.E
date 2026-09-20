package com.jarvis.app.ui

import com.jarvis.app.data.remote.LearningLogDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogDigestTest {
    private fun quiet(id: String, at: String, gate: String = "no_candidates") =
        LearningLogDto(id = id, at = at, action = "DO_NOTHING", spoke = false, suppressedBy = gate)

    private fun spoke(id: String, at: String) =
        LearningLogDto(id = id, at = at, action = "CHARGE_NOW", spoke = true, reasons = listOf("battery at 14%"))

    @Test
    fun `a run of silences folds into one line with its count and span`() {
        val rows =
            listOf(
                quiet("d", "2026-09-20T14:30:00+03:00"),
                quiet("c", "2026-09-20T14:15:00+03:00"),
                quiet("b", "2026-09-20T14:00:00+03:00"),
                spoke("s", "2026-09-20T13:50:00+03:00"),
                quiet("a", "2026-09-20T13:45:00+03:00"),
            )
        val entries = digestLog(rows)
        assertEquals(3, entries.size)
        val run = entries[0] as LogEntry.Quiet
        assertEquals(3, run.count)
        assertEquals("2026-09-20T14:00:00+03:00", run.firstAt)
        assertEquals("2026-09-20T14:30:00+03:00", run.lastAt)
        assertEquals("Checked 3 times (14:00–14:30) — nothing worth saying.", quietLine(run))
        assertTrue(entries[1] is LogEntry.One)
        // A run of one stays a plain row.
        assertTrue(entries[2] is LogEntry.One)
    }

    @Test
    fun `the dominant gate names the reason`() {
        val run =
            digestLog(
                listOf(
                    quiet("c", "2026-09-20T23:30:00+03:00", "quiet_hours"),
                    quiet("b", "2026-09-20T23:15:00+03:00", "quiet_hours"),
                    quiet("a", "2026-09-20T23:00:00+03:00"),
                )
            ).single() as LogEntry.Quiet
        assertEquals("Checked 3 times (23:00–23:30) — night, so stayed quiet.", quietLine(run))
    }

    @Test
    fun `an answered or withheld row is never folded`() {
        val rows =
            listOf(
                quiet("c", "2026-09-20T10:30:00+03:00"),
                LearningLogDto(
                    id = "h",
                    at = "2026-09-20T10:15:00+03:00",
                    action = "DO_NOTHING",
                    withheldAction = "START_PLANNED_BLOCK",
                    suppressedBy = "holdout",
                ),
                quiet("a", "2026-09-20T10:00:00+03:00"),
            )
        assertEquals(3, digestLog(rows).size)
        assertEquals(emptyList<LogEntry>(), digestLog(emptyList()))
    }
}
