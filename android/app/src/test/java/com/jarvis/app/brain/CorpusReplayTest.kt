package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Every message the phone heard, replayed through the readers (2026-10-08). The corpus is his own
 * notifications as the Dell stored them (`context_events`, source notifications) exported to a file
 * OUTSIDE the repo; the path comes from `JARVIS_CORPUS`, and the test is skipped without it. It writes
 * what each line was read as to `JARVIS_CORPUS_OUT`, for a person to go through. His messages never go
 * in the repo — only the rules they show to be wrong get fixed, with a test of their own.
 */
class CorpusReplayTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val names = setOf("brian", "mbuya")

    private fun slot(code: String, weekday: Int, start: String, end: String, venue: String) =
        CachedSlot("$code-$weekday", "c-$code", code, code, weekday, start, end, venue, zone.id)

    private val slots =
        listOf(
            slot("COSC 434", 0, "13:00", "16:00", "SRP R403"),
            slot("COSC 472", 1, "07:00", "10:00", "BSR401"),
            slot("COSC 428", 2, "10:00", "13:00", "SRP B01C"),
            slot("COSC 435", 2, "13:00", "16:00", "BSL303"),
            slot("COSC 464", 2, "16:00", "19:00", "SRP B01A"),
            slot("COSC 451", 4, "07:00", "10:00", "BSL303"),
        )
    private val units = setOf("COSC 482", "COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 428")

    @Test
    fun replay() {
        val path = System.getenv("JARVIS_CORPUS")
        assumeTrue("no corpus (set JARVIS_CORPUS)", path != null && File(path).isFile)
        val out = File(System.getenv("JARVIS_CORPUS_OUT") ?: "$path.read.tsv")
        val json = Json { ignoreUnknownKeys = true }
        val seen = mutableListOf<MessageReader.Line>()
        val counts = sortedMapOf<String, Int>()
        out.printWriter(Charsets.UTF_8).use { w ->
            w.println("at\tchat\tsender\tkind\tsummary\ttext")
            for (raw in File(path).readLines(Charsets.UTF_8)) {
                if (raw.isBlank()) continue
                val o = json.parseToJsonElement(raw).jsonObject
                val at = o["at"]!!.jsonPrimitive.long
                val f = o["f"]!!.jsonObject
                val title = f["title"]?.jsonPrimitive?.content.orEmpty()
                val text = f["text"]?.jsonPrimitive?.content.orEmpty()
                val line = MessageReader.line(title, text, at)
                val now = Instant.ofEpochMilli(at).atZone(zone)
                val history = seen.filter { it.convo == line.convo && at - it.at in 0..12 * 60 * 60_000L }.takeLast(12)
                val (kind, summary) = read(line, history, now, title, text)
                counts[kind] = (counts[kind] ?: 0) + 1
                seen += line
                fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').take(220)
                w.println("${now.toLocalDateTime()}\t${clean(line.convoTitle)}\t${clean(line.sender.orEmpty())}\t$kind\t${clean(summary)}\t${clean(text)}")
            }
            w.println()
            counts.forEach { (k, n) -> w.println("# $k\t$n") }
        }
        println("corpus read: $counts → $out")
    }

    /** The pure part of [MessageIntake.handle], in its order: what each line would have been filed as. */
    private fun read(line: MessageReader.Line, history: List<MessageReader.Line>, now: java.time.ZonedDateTime, title: String, text: String): Pair<String, String> {
        if (MessageReader.isNoise(line)) return "NOISE" to ""
        val today = now.toLocalDate()
        val notices = MessageIntel.read(title, text, slots, today, myUnits = units, recent = history.asReversed().map { it.text })
        if (notices.isNotEmpty()) {
            val top = notices.first()
            return "INTEL:${top.action}/${top.kind}" to "${top.title} @ ${top.at}"
        }
        MessageReader.confirmation(line, slots, units, now, history)?.let { return "CONFIRM" to it.summary }
        val event = MessageReader.event(line, units, now)
        if (event?.event != null) return "EVENT" to event.summary
        ChatRead.meeting(line, history, units, now)?.let { return "MEETING" to "${it.title} ${it.at}${if (it.online) " online" else ""}" }
        ChatRead.requestForHim(line, names)?.let { return "FOR_HIM" to it }
        ChatRead.posted(line, units)?.let { return (if (it.mayBeWork) "POSTED_WORK" else "POSTED") to it.line(line.convoTitle) }
        ChatRead.due(line, history, units, slots, now)?.let { return "DUE" to "${it.unit} ${it.work} ${it.at} (${it.why})" }
        Consequence.unsettled(line.text)?.let { return "UNSETTLED" to it }
        if (MessageReader.isQuestion(line.text)) {
            val forHim = !line.group || MessageReader.addressesHim(line.text, names)
            return (if (forHim) "ASK" else "FYI_Q") to ""
        }
        return (if (MessageReader.hasSignal(line)) "FYI_SIGNAL" else "FYI") to ""
    }
}
