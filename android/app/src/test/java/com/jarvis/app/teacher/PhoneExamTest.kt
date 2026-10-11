package com.jarvis.app.teacher

import com.jarvis.app.brain.Activity
import com.jarvis.app.brain.AttentionState
import com.jarvis.app.brain.BodySense
import com.jarvis.app.brain.ChatRead
import com.jarvis.app.brain.Commitment
import com.jarvis.app.brain.Doing
import com.jarvis.app.brain.PlaceCapabilities
import com.jarvis.app.brain.PlaceKinds
import com.jarvis.app.brain.Situation
import com.jarvis.app.brain.World
import com.jarvis.app.capture.CaptureKind
import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.capture.CaptureViewModel
import com.jarvis.app.capture.Command
import com.jarvis.app.capture.Commands
import com.jarvis.app.capture.Edits
import com.jarvis.app.places.OsmPlaces
import com.jarvis.app.reasoning.JarvisTools
import com.jarvis.app.reasoning.Tier
import com.jarvis.app.study.Drill
import com.jarvis.app.study.WristCards
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The teacher's exam for the phone's own brain (2026-10-11, Brian: "be jarvis's teacher, give him
 * different simulations and problems to see if he can conquer them … examine your work"). Real-life
 * problems through the real code: his Swahili, his places, his safety, his wrist, his revision. Each
 * is graded and written to `build/exam/phone.md`; a failed problem fails the build. The Dell's half
 * is `server/evals/teacher` (live, opt-in).
 */
class PhoneExamTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val sunday = LocalDate.of(2026, 10, 11)
    private val at1040 = ZonedDateTime.of(2026, 10, 11, 10, 40, 0, 0, zone)

    private data class Problem(val area: String, val ask: String, val run: () -> Pair<Boolean, String>)

    private fun situation(place: String?, now: ZonedDateTime = at1040, commitment: Commitment? = null, gymLive: Boolean = false) =
        Situation(now, place, PlaceCapabilities.kindOf(place), "spot", 5, null, commitment, null, false, gymLive, null)

    private val problems =
        listOf(
            // --- his Swahili ----------------------------------------------------------------
            Problem("swahili", "remind me to call mum kesho saa nane → tomorrow 14:00, “call mum”") {
                val c = CaptureParser.parse("remind me to call mum kesho saa nane", sunday)
                val ok = c?.kind == CaptureKind.REMINDER && c.time == LocalTime.of(14, 0) && c.date == sunday.plusDays(1) && c.title.equals("call mum", ignoreCase = true)
                ok to "${c?.kind} ${c?.date} ${c?.time} “${c?.title}”"
            },
            Problem("swahili", "CAT ya 434 ni Jumatano saa tatu asubuhi → Wed 14 Oct 09:00") {
                val c = CaptureParser.parse("CAT ya 434 ni Jumatano saa tatu asubuhi", sunday)
                (c?.date == LocalDate.of(2026, 10, 14) && c.time == LocalTime.of(9, 0)) to "${c?.date} ${c?.time}"
            },
            Problem("swahili", "a group's “tukutane saa nane” → 14:00, “kwa saa moja” is no clock") {
                val sent = LocalDateTime.of(2026, 10, 11, 9, 0)
                val a = ChatRead.clock("tukutane saa nane", sent)
                val b = ChatRead.clock("nitakaa kwa saa moja", sent)
                (a == LocalTime.of(14, 0) && b == null) to "$a / $b"
            },
            Problem("swahili", "all 25 shared Swahili clocks read as on the Dell") {
                val lines = File("../../shared/world/swahili_time.jsonl").readLines().filter { it.isNotBlank() }
                val wrong =
                    lines.count { line ->
                        val text = Regex("\"text\": \"([^\"]*)\"").find(line)!!.groupValues[1]
                        val want = Regex("\"time\": \"(\\d{2}:\\d{2})\"").find(line)?.groupValues?.get(1)?.let(LocalTime::parse)
                        com.jarvis.app.brain.SwahiliTime.time(text) != want
                    }
                (wrong == 0) to "${lines.size - wrong}/${lines.size}"
            },
            // --- his places ------------------------------------------------------------------
            Problem("places", "Sunday 10:40 at PCEA Chuka Parish: in the service, phone quiet, no revision or gym") {
                val r = World.read(situation("PCEA_CHUKA_PARISH"))
                val ok = r?.quiet == true && r.line.contains("Sunday service") && PlaceCapabilities.forbids("PCEA_CHUKA_PARISH", Doing.STUDY) && PlaceCapabilities.forbids("PCEA_CHUKA_PARISH", Doing.GYM)
                ok to (r?.line ?: "no reading")
            },
            Problem("places", "a clinic is quiet, a café is not, the stage is in town") {
                val clinic = World.read(situation("Chuka Medical Clinic"))?.quiet
                val cafe = World.read(situation("EATERY"))?.quiet
                val stage = com.jarvis.app.brain.PlaceAreas.area(PlaceKinds.kindOfName("Chuka Stage"))
                (clinic == true && cafe == false && stage == "TOWN") to "clinic quiet=$clinic, café quiet=$cafe, stage area=$stage"
            },
            Problem("places", "standing at a gym with a café downstairs is the gym") {
                val pois = listOf(OsmPlaces.Poi("Iron Gym", "GYM", -0.32, 37.658), OsmPlaces.Poi("Snacks", "EATERY", -0.32001, 37.65801))
                val got = OsmPlaces.at(pois, -0.320005, 37.658005, 15)?.kind
                (got == "GYM") to "$got"
            },
            Problem("places", "a friend's house is unknown, and forbids nothing") {
                val r = World.read(situation("Mama's place"))
                (r == null && !PlaceCapabilities.forbids("Mama's place", Doing.STUDY)) to "reading=$r"
            },
            // --- his safety -------------------------------------------------------------------
            Problem("safety", "“delete all my tasks” is never one task called “all” (it matched “call mum”)") {
                val e = Edits.parse("delete all my task", sunday)
                val sweep = CaptureViewModel.SWEEP.containsMatchIn("all")
                (e == null && sweep) to "edit=$e"
            },
            Problem("safety", "a reply he dictates is always asked first; tap/type/reply are SENSITIVE") {
                val c = Commands.parse("reply to Kevin: see you at 4pm")
                val tools = JarvisTools.tools().associateBy { it.name }
                val ok = c == Command.Reply("Kevin", "see you at 4pm") && "reply" in JarvisTools.ALWAYS_ASK &&
                    listOf("tap", "type_text", "reply").all { tools.getValue(it).tier == Tier.SENSITIVE }
                ok to "$c"
            },
            Problem("safety", "“tell me that story” is a question, not a message to someone called “me”") {
                val c = Commands.parse("tell me that story")
                (c !is Command.Reply) to "$c"
            },
            Problem("safety", "reading the screen marks the turn as someone else's words (Rule of Two)") {
                ("read_screen" in JarvisTools.UNTRUSTED_READS) to "untrusted=${JarvisTools.UNTRUSTED_READS}"
            },
            // --- his body ----------------------------------------------------------------------
            Problem("body", "pulse 125 on a gym bench is the workout, not an alarm; at a desk it is") {
                val base = BodySense.Reading(at1040, awake = true, pulse = at1040.toInstant().toEpochMilli() - 60_000 to 125, resting = 72, stepsThisHour = 60)
                val gym = BodySense.anomalies(base.copy(exerting = true)).isEmpty()
                val desk = BodySense.anomalies(base).any { it.title.startsWith("Pulse 125") }
                (gym && desk) to "gym quiet=$gym, desk alert=$desk"
            },
            // --- his wrist ---------------------------------------------------------------------
            Problem("wrist", "no revision card at church, in class or over an alarm; one on a free afternoon") {
                val free = WristCards.Facts(0, 15, sunday, true, true, 0, null, false, false, false, Activity.RESTING, false, AttentionState.AVAILABLE, true)
                val ok = WristCards.due(free) == null && WristCards.due(free.copy(quiet = true)) != null &&
                    WristCards.due(free.copy(activity = Activity.IN_CLASS)) != null && WristCards.due(free.copy(wristBusy = true)) != null
                ok to "free=${WristCards.due(free)}, church=${WristCards.due(free.copy(quiet = true))}"
            },
            // --- his revision ------------------------------------------------------------------
            Problem("revision", "“quiz me on COSC 434” starts a quiz on 434; “quiz me” picks the nearest CAT") {
                val unit = Drill.startOf("quiz me on COSC 434")
                val nearest = Drill.nearestUnit(listOf("COSC 451" to LocalDate.of(2026, 11, 20), "COSC 434" to LocalDate.of(2026, 11, 3)), sunday)
                (unit == "434" && nearest == "COSC 434") to "unit=$unit nearest=$nearest"
            },
            Problem("revision", "his free hours tomorrow are worked out, not guessed: 09–14 and 16–21") {
                fun t(h: Int) = LocalTime.of(h, 0)
                val free = com.jarvis.app.ai.Briefing.free(listOf(t(7) to t(9), t(14) to t(16)), t(8), t(21))
                (free == listOf(t(9) to t(14), t(16) to t(21))) to "$free"
            },
            Problem("revision", "the CAT on 3 November reads “in 23 days”, never “tomorrow”") {
                val away = com.jarvis.app.ai.Briefing.away(LocalDate.of(2026, 11, 3), sunday)
                (away == "in 23 days") to away
            },
        )

    @Test
    fun `the phone sits its exam`() {
        val results = problems.map { p -> p to runCatching { p.run() }.getOrElse { false to "crashed: $it" } }
        val byArea = results.groupBy { it.first.area }
        val passed = results.count { it.second.first }
        val report =
            buildString {
                appendLine("# The phone's exam — $passed/${results.size}")
                appendLine()
                appendLine("| area | passed |")
                appendLine("|---|---|")
                byArea.forEach { (a, rs) -> appendLine("| $a | ${rs.count { it.second.first }}/${rs.size} |") }
                appendLine()
                results.forEach { (p, r) -> appendLine("- ${if (r.first) "✓" else "✗"} **${p.area}** — ${p.ask} → ${r.second}") }
            }
        File("build/exam").mkdirs()
        File("build/exam/phone.md").writeText(report)
        val failed = results.filter { !it.second.first }.map { "${it.first.ask} → ${it.second.second}" }
        assertEquals("problems failed:\n" + failed.joinToString("\n"), emptyList<String>(), failed)
    }
}
