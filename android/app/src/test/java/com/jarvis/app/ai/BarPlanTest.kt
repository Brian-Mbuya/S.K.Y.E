package com.jarvis.app.ai

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brian, 2026-10-28: "i tried putting two alarms for tomorrow … is there even reasoning here?" Gemma reads, the line vouches. */
class BarPlanTest {
    private val line = "put two alarms for morning, at 7:30 and at 8am"

    @Test
    fun `his two-alarm line, read and vouched`() {
        val acts = BarPlan.parse("""Sure: {"actions":[{"kind":"alarm","title":"Wake up","time":"07:30"},{"kind":"alarm","title":"Wake up","time":"08:00"}]}""")!!
        val checked = BarPlan.vouch(line, acts)!!
        assertEquals(listOf(LocalTime.of(7, 30), LocalTime.of(8, 0)), checked.map { it.time })
        assertTrue(checked.all { it.kind == "alarm" && it.title == "Wake up" })
    }

    @Test
    fun `a time he never wrote, a missing second alarm, or a kind outside the list is not trusted`() {
        assertNull(BarPlan.vouch(line, listOf(BarPlan.Act("alarm", "Wake up", "07:30"), BarPlan.Act("alarm", "Wake up", "08:30"))))
        assertNull(BarPlan.vouch(line, listOf(BarPlan.Act("alarm", "Wake up", "07:30"))))
        assertNull(BarPlan.vouch(line, listOf(BarPlan.Act("call", "Wake up", "07:30"), BarPlan.Act("alarm", "Wake up", "08:00"))))
        // A reminder needs its clock; a task's title comes from his words.
        assertNull(BarPlan.vouch("remind me to call mum", listOf(BarPlan.Act("reminder", "Call mum"))))
        assertNull(BarPlan.vouch("buy airtime tomorrow and milk", listOf(BarPlan.Act("task", "Pay rent"))))
    }

    @Test
    fun `two things in one line keep their own times and days`() {
        val text = "remind me to call mum at 7pm and buy airtime tomorrow"
        val checked = BarPlan.vouch(text, listOf(BarPlan.Act("reminder", "Call mum", "19:00"), BarPlan.Act("task", "Buy airtime", day = "tomorrow")))!!
        assertEquals(LocalTime.of(19, 0), checked[0].time)
        assertNull(checked[0].day)
        assertEquals("tomorrow", checked[1].day)
        // A day the line does not say is dropped: the rules pick the next time that clock comes round.
        assertNull(dayWord("friday", text))
        val wed = LocalDate.of(2026, 10, 28)
        assertEquals(wed.plusDays(1), dateOf("tomorrow", wed))
        assertEquals(LocalDate.of(2026, 10, 30), dateOf("friday", wed))
        val evening = wed.atTime(21, 17).atZone(ZoneId.of("Africa/Nairobi"))
        assertEquals(wed.plusDays(1).atTime(7, 30), BarPlan.at(LocalTime.of(7, 30), null, evening).toLocalDateTime())
    }

    @Test
    fun `clocks read from his words, each way they can be read`() {
        assertEquals(setOf(LocalTime.of(7, 30), LocalTime.of(19, 30), LocalTime.of(8, 0)), BarPlan.timesIn(line))
        assertTrue(LocalTime.of(14, 0) in BarPlan.timesIn("meeting at 2"))
        assertTrue(LocalTime.of(14, 0) in BarPlan.timesIn("saa nane"))
    }

    @Test
    fun `a fact is a kind of its own, with its own words and its time`() {
        // Brian, 2026-11-04: "gym closes at 7pm" became a deadline.
        val read = BarPlan.vouch("gym closes at 7pm", listOf(BarPlan.Act("fact", "Gym closes at 7pm", "19:00")))!!
        assertEquals("fact", read.single().kind)
        assertNull(BarPlan.vouch("gym closes at 7pm", listOf(BarPlan.Act("fact", "Gym closes", "20:00"))))
    }

    @Test
    fun `lines asking for several things keep each time he said`() {
        val two = BarPlan.vouch("set two alarms at 6 and at 7", listOf(BarPlan.Act("alarm", "Wake up", "06:00"), BarPlan.Act("alarm", "Wake up", "07:00")))!!
        assertEquals(2, two.size)
        val mixed = "wake me at 6:30 and remind me at 7 to pack for nakuru"
        val read = BarPlan.vouch(mixed, listOf(BarPlan.Act("alarm", "Wake up", "06:30"), BarPlan.Act("reminder", "Pack for Nakuru", "07:00")))!!
        assertEquals(listOf("alarm", "reminder"), read.map { it.kind })
        assertNull(BarPlan.vouch("set two alarms at 6 and at 7", listOf(BarPlan.Act("alarm", "Wake up", "06:00"))))
    }

    @Test
    fun `the 24 Nov bench misses, read the way he meant`() {
        // "pray at 9" on a line that says tonight is 21:00.
        val night = BarPlan.vouch("call mum at 8 tonight and remind me to pray at 9", listOf(BarPlan.Act("reminder", "Call mum", "20:00"), BarPlan.Act("reminder", "Pray", "09:00")))!!
        assertEquals(listOf(LocalTime.of(20, 0), LocalTime.of(21, 0)), night.map { it.time })
        // Without an evening word the morning reading stands.
        assertEquals(LocalTime.of(9, 0), BarPlan.vouch("remind me to pray at 9", listOf(BarPlan.Act("reminder", "Pray", "09:00")))!!.single().time)
        // A reminder tied to an event, with no clock, is a task.
        val paid = BarPlan.vouch("dont let me forget to buy airtime when I get paid", listOf(BarPlan.Act("reminder", "Buy airtime when paid")))!!
        assertEquals("task", paid.single().kind)
    }
}
