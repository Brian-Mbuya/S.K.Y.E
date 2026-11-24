package com.jarvis.app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jarvis.app.JarvisApp
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The input bar as an agent, measured on his phone (2026-11-24, Brian: "from the input bar you can control everything
 * with a line … let Skye handle it"). Free-text lines, none of them a fixed command, each with the acts a person would
 * expect. The phone's model reads each into [BarPlan]'s closed action list; [BarPlan.vouch] keeps only what the words
 * back. Scored: did a reading come back, were the kinds right, were the times right, and how long it took. Runs in
 * com.jarvis.app.debug; the model file must be in that app's files/models. Logs only (tag SkyeAgentBench).
 */
@RunWith(AndroidJUnit4::class)
class BarAgentBenchTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as JarvisApp

    private data class Case(val line: String, val kinds: List<String>, val times: List<String> = emptyList())

    private val cases =
        listOf(
            Case("wake me up at 6:15 tomorrow", listOf("alarm"), listOf("06:15")),
            Case("set alarms for 5:40 and 6am", listOf("alarm", "alarm"), listOf("05:40", "06:00")),
            Case("remind me to submit the 428 assignment at 9pm", listOf("reminder"), listOf("21:00")),
            Case("dont let me forget to buy airtime when I get paid", listOf("task")),
            Case("call mum at 8 tonight and remind me to pray at 9", listOf("reminder", "reminder"), listOf("20:00", "21:00")),
            Case("rotaract meeting wednesday 7pm at the hall", listOf("event"), listOf("19:00")),
            Case("cat 2 for cosc 435 is next friday", listOf("event")),
            Case("i need to wash clothes saturday morning", listOf("task")),
            Case("the library closes at 10pm on weekdays", listOf("fact"), listOf("22:00")),
            Case("i dont eat breakfast", listOf("fact")),
            Case("my gym days are mon wed fri", listOf("fact")),
            Case("how much have i spent today", listOf("question")),
            Case("whats my next class", listOf("question")),
            Case("when is the 428 assignment due", listOf("question")),
            Case("chilling with the boys at the hostel", listOf("doing")),
            Case("studying for 435 in the library", listOf("doing")),
            Case("recommend me a thriller for tonight", listOf("film")),
            Case("not going to class tomorrow", listOf("skip_classes")),
            Case("skipping all classes this week im sick", listOf("skip_classes")),
            Case("note: kevin owes me 500", listOf("note")),
            Case("meeting with the supervisor thursday 10am then lunch with dan at 1", listOf("event", "event"), listOf("10:00", "13:00")),
            Case("remind me in the evening to call the landlord at 6:30", listOf("reminder"), listOf("18:30")),
            Case("buy a charger and printing paper", listOf("task")),
            Case("wake me at saa kumi na moja", listOf("alarm"), listOf("05:00")),
            Case("nikumbushe kununua unga saa tatu usiku", listOf("reminder"), listOf("21:00")),
            Case("pls remnd me 2 revise os at 4pm", listOf("reminder"), listOf("16:00")),
            Case("is it going to rain today", listOf("question")),
            Case("fellowship is every thursday 6pm", listOf("fact"), listOf("18:00")),
            Case("watching a movie with my girlfriend", listOf("doing")),
            Case("add football practice tomorrow 4pm", listOf("event"), listOf("16:00")),
        )

    @Test
    fun freeTextLinesBecomeTheRightActs(): Unit = runBlocking {
        val model = app.container.brainModel
        assumeTrue("no model on the phone", model.present)
        var replied = 0
        var kindsRight = 0
        var timesRight = 0
        var timed = 0
        val ms = mutableListOf<Long>()
        // A batch at a time (-e from N -e to M): the whole set in one process was killed by the phone's low-memory killer.
        val args = InstrumentationRegistry.getArguments()
        val from = args.getString("from")?.toIntOrNull() ?: 0
        val to = (args.getString("to")?.toIntOrNull() ?: cases.size).coerceAtMost(cases.size)
        val batch = cases.subList(from, to)
        for (c in batch) {
            val t = System.currentTimeMillis()
            val acts = BarPlan.read(model, c.line)
            val took = System.currentTimeMillis() - t
            ms += took
            val vouched = acts?.let { BarPlan.vouch(c.line, it) }
            if (acts != null) replied++
            val kinds = (vouched ?: emptyList()).map { it.kind }
            val okKinds = kinds.sorted() == c.kinds.sorted()
            if (okKinds) kindsRight++
            if (c.times.isNotEmpty()) {
                timed++
                val times = (vouched ?: emptyList()).mapNotNull { it.time }.map { "%02d:%02d".format(it.hour, it.minute) }.sorted()
                if (times == c.times.sorted()) timesRight++
            }
            Log.i("SkyeAgentBench", "${took} ms ${if (okKinds) "OK " else "MISS"} '${c.line}' → raw ${acts?.map { "${it.kind}:${it.title}:${it.time}:${it.day}" }} vouched $kinds want ${c.kinds} ${c.times}")
        }
        val sorted = ms.sorted()
        Log.i(
            "SkyeAgentBench",
            "RESULT lines $from..$to (${batch.size}) on ${model.backend}: replied $replied, kinds right $kindsRight/${batch.size}, times right $timesRight/$timed, " +
                "p50 ${sorted[sorted.size / 2]} ms, p90 ${sorted[(sorted.size * 9) / 10]} ms",
        )
    }

    @Suppress("unused")
    private fun clock(s: String) = LocalTime.parse(s)
}
