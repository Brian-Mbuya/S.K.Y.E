package com.jarvis.app.brain

import com.jarvis.app.capture.CaptureParser
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2026-10-11, Brian: "make sure … they know what real world stuff is". Swahili time, read by the rules. */
class SwahiliTimeTest {
    private val cases = File("../../shared/world/swahili_time.jsonl")

    @Test
    fun `the shared cases read the same on the phone as on the Dell`() {
        val lines = cases.readLines().filter { it.isNotBlank() }
        check(lines.size >= 20) { "the shared Swahili cases are missing" }
        val wrong =
            lines.mapNotNull { line ->
                val o = Json.parseToJsonElement(line).jsonObject
                val text = o.getValue("text").jsonPrimitive.content
                val want = o["time"]?.takeIf { it != JsonNull }?.jsonPrimitive?.content?.let(LocalTime::parse)
                val got = SwahiliTime.time(text)
                if (got == want) null else "$text: want $want, got $got"
            }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `a reminder said in Swahili lands at the Swahili hour`() {
        val sunday = LocalDate.of(2026, 10, 11)
        val c = CaptureParser.parse("remind me to call mum kesho saa nane", sunday)!!
        assertEquals(LocalTime.of(14, 0), c.time)
        assertEquals(sunday.plusDays(1), c.date)
        val d = CaptureParser.parse("CAT ya 434 ni Jumatano saa tatu asubuhi", sunday)!!
        assertEquals(LocalTime.of(9, 0), d.time)
        assertEquals(LocalDate.of(2026, 10, 14), d.date)
        assertEquals(sunday.plusDays(2), CaptureParser.parse("pay rent keshokutwa", sunday)!!.date)
    }

    @Test
    fun `a chat's Swahili clock is read as the group means it`() {
        val sent = LocalDateTime.of(2026, 10, 11, 9, 0)
        assertEquals(LocalTime.of(14, 0), ChatRead.clock("Tukutane saa nane", sent))
        assertEquals(LocalTime.of(19, 0), ChatRead.clock("fellowship saa moja usiku", sent))
        assertNull(ChatRead.clock("nitakaa kwa saa moja", sent))
    }
}
