package com.jarvis.app.ui.skye

import com.jarvis.app.screens.PrototypeFixture
import com.jarvis.app.ui.Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Tasks board's rows (v3 K1, K2, K5), worked out from the prototype's day. */
class TasksBoardTest {
    private val now = PrototypeFixture.now
    private val state = PrototypeFixture.state

    @Test fun scheduleHoldsOnlyFixedThings() {
        val s = TasksBoard.schedule(state.today, now)
        assertEquals(listOf("COSC 435", "Gym · Upper A"), s.map { it.title })
        assertEquals("COSC 435", TasksBoard.next(s, now)?.title)
        assertEquals("in 34 min", TasksBoard.inWords(s.first().at!!, now))
    }

    @Test fun todoIsOnlyTodayWithUnitAndDue() {
        val t = TasksBoard.todo(state, now)
        assertEquals(listOf("Group work", "Print lab notes", "Send GDG slides").sorted(), t.map { it.title }.sorted())
        val lab = t.first { it.title == "Print lab notes" }
        assertEquals("COSC 435", lab.unit)
        assertEquals("BY 13:00", lab.due)
        assertTrue(lab.red)
        assertEquals("TODAY", t.first { it.title == "Send GDG slides" }.due)
        assertEquals(3, TasksBoard.left(state, now))
    }

    /** Brian, 2026-11-25: undated to-dos are on Today; Week's ANYTIME keeps errands tied to a place. */
    @Test fun undatedIsTodayAPlaceIsAnytime() {
        assertTrue(TasksBoard.todo(state, now).any { it.title == "Group work" })
        val a = TasksBoard.anytime(state).associate { it.title to it.due }
        assertEquals("AT NAIVAS", a["Buy a charger"])
        assertTrue("Group work" !in a)
    }

    @Test fun weekIsEightDaysTodayFirst() {
        val w = TasksBoard.week(state, now)
        assertEquals(8, w.size)
        assertEquals("TODAY", w.first().label)
        assertEquals("FRI 20", w[1].label)
        assertEquals("Class · gym · clash", w.first().sum)
    }

    /** "See Tracy" on 24 Nov: the task and its ring are one to-do at the ring's time, not three rows. */
    @Test fun aTaskAndItsRingAreOneTodo() {
        fun at(h: Int) = now.toLocalDate().atTime(h, 0).atZone(now.zone)
        val rows =
            listOf(
                Row(id = "r1", time = "21:00", title = "See Tracy", meta = "", pill = "task", fixed = true, at = at(21), reminderId = "r1"),
                Row(id = "k1", time = "", title = "See Tracy", meta = "PLANNED 10:45", pill = "", fixed = false, at = null, taskId = "k1"),
            )
        val st = state.copy(today = rows)
        assertEquals(listOf("See Tracy"), TasksBoard.todo(st, now.withHour(9)).map { it.title })
        assertEquals("BY 21:00", TasksBoard.todo(st, now.withHour(9)).single().due)
        assertTrue(TasksBoard.schedule(rows, now).isEmpty())
        assertTrue(TasksBoard.anytime(st).isEmpty())
    }

    @Test fun splitKeepsTheUnit() {
        assertEquals("COSC 428" to "Assignment", TasksBoard.split("COSC 428 — assignment"))
        assertEquals("" to "Buy a charger", TasksBoard.split("Buy a charger"))
    }
}
