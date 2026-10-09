package com.jarvis.app.ai

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.data.remote.UnderstandOut
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The shared golden message set (`shared/evals/messages`), read and scored the way the Dell's eval
 * scores it (`server/evals/messages/benchmark.py`): the same metrics, so the brains can be compared.
 */
object GoldenSet {
    const val ACTS_AT = 0.4
    private val FIELDS = listOf("unit", "date", "time", "venue")

    data class Case(
        val id: String,
        val split: String,
        val chat: String,
        val group: Boolean,
        val sender: String?,
        val text: String,
        val now: OffsetDateTime,
        val kinds: List<String>,
        /** Field → expected value; "*" is not scored, null must be null. */
        val expect: Map<String, String?>,
        val abstainOk: Boolean,
    ) {
        fun heard(): HeardMessage = HeardMessage(id, chat.lowercase(), chat, sender, text, now.toInstant().toEpochMilli(), group, "FYI", "")
    }

    class Score {
        var n = 0
        var kindRight = 0
        var fieldsRight = 0
        var fieldsScored = 0
        var abstained = 0
        var wrongConfident = 0
        val millis = mutableListOf<Long>()
        val misses = mutableListOf<String>()

        fun line(): String {
            val lat = millis.sorted()
            fun pct(p: Double) = if (lat.isEmpty()) 0L else lat[minOf(lat.size - 1, (p * lat.size).toInt())]
            return "n=$n kind=$kindRight/$n fields=$fieldsRight/$fieldsScored abstain=$abstained/$n wrong_confident=$wrongConfident/$n p50=${pct(0.5)}ms p95=${pct(0.95)}ms"
        }
    }

    fun parse(jsonl: String): List<Case> =
        jsonl.lines().filter { it.isNotBlank() }.map { line ->
            val o = Json.parseToJsonElement(line).jsonObject
            val e = o.getValue("expect").jsonObject
            Case(
                id = o.str("id")!!,
                split = o.str("split")!!,
                chat = o.str("chat")!!,
                group = o.getValue("group").jsonPrimitive.booleanOrNull ?: true,
                sender = o.str("sender"),
                text = o.str("text")!!,
                now = OffsetDateTime.parse(o.str("now")!!),
                kinds = e.getValue("kind").jsonArray.map { it.jsonPrimitive.content },
                expect = FIELDS.associateWith { f -> e[f]?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull } },
                abstainOk = o["abstain_ok"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }

    fun slots(timetableJson: String): List<CachedSlot> =
        Json.parseToJsonElement(timetableJson).jsonObject.getValue("slots").jsonArray.mapIndexed { i, s ->
            val o = s.jsonObject
            CachedSlot("g$i", "c", o.str("code")!!, o.str("code")!!, o.getValue("weekday").jsonPrimitive.content.toInt(), o.str("start")!!, o.str("end")!!, o.str("venue"), "Africa/Nairobi")
        }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

    private fun norm(field: String, v: String?): String? =
        v?.trim()?.let { if (field == "unit" || field == "venue") it.uppercase().filterNot(Char::isWhitespace) else if (field == "time") it.take(5) else it.take(10) }

    /** Score one reading (null: no reading) into [s]; returns whether the kind was right. */
    fun score(c: Case, out: UnderstandOut?, millis: Long, s: Score): Boolean {
        s.n++
        s.millis += millis
        val abstained = out == null || out.confidence < ACTS_AT
        if (abstained) s.abstained++
        val kindOk = (out?.kind in c.kinds) || (abstained && c.abstainOk)
        if (kindOk) s.kindRight++ else s.misses += "${c.id} [${c.split}] '${c.text.take(48)}': ${out?.kind} (${out?.confidence}) want ${c.kinds}"
        if (!kindOk && out != null && out.kind != "fyi" && out.confidence >= ACTS_AT) s.wrongConfident++
        val got = mapOf("unit" to out?.unit, "date" to out?.date, "time" to out?.time, "venue" to out?.venue)
        for (f in FIELDS) {
            val want = c.expect[f]
            if (want == "*") continue
            s.fieldsScored++
            if (norm(f, got[f]) == norm(f, want)) s.fieldsRight++
        }
        return kindOk
    }
}
