package com.jarvis.app.ai

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * What the P4 is doing, as the Dell says it (`GET /learning/p4`, read-only, never loads a model), kept on the phone with
 * when it was read (2026-10-19, Brian's pack, briefs 03 and 05: "replace 'processing' with the precise state plus its
 * age"). HOME's rail shows the short word; Settings the whole line. An old reading says how old it is, never passes for
 * now.
 */
object P4State {
    private const val PREFS = "p4_state"

    data class Read(val verdict: String, val waiting: Int, val lastReadDay: String?, val at: Long)

    fun keep(context: Context, body: JsonObject, now: Long = System.currentTimeMillis()) {
        val days = runCatching { body["days"]?.jsonObject }.getOrNull()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("verdict", body["verdict"]?.jsonPrimitive?.contentOrNull ?: "unknown")
            .putInt("waiting", days?.get("waiting")?.jsonPrimitive?.intOrNull ?: 0)
            .putString("last_read_day", days?.get("last_read_day")?.jsonPrimitive?.contentOrNull)
            .putLong("at", now)
            .apply()
    }

    fun read(context: Context): Read? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = p.getLong("at", 0L).takeIf { it > 0 } ?: return null
        return Read(p.getString("verdict", "unknown") ?: "unknown", p.getInt("waiting", 0), p.getString("last_read_day", null), at)
    }

    /** "IDLE", "QUEUED 2", "MODEL DOWN", "OFF": one word for HOME. */
    fun word(r: Read): String =
        when (r.verdict) {
            "idle" -> "IDLE"
            "work-waiting" -> "QUEUED ${r.waiting}"
            "ollama-down" -> "MODEL DOWN"
            "guardian-stale", "no-guardian" -> "OFF"
            else -> r.verdict.uppercase()
        }

    /** "12m", "3h", "2d": how old the reading is. */
    fun age(at: Long, now: Long = System.currentTimeMillis()): String {
        val m = ((now - at).coerceAtLeast(0L) / 60_000L)
        return when {
            m < 60 -> "${m}m"
            m < 48 * 60 -> "${m / 60}h"
            else -> "${m / 1440}d"
        }
    }

    /** The whole line, for Settings: "P4 queued: 2 days to read · last read Fri 16 Oct · checked 12m ago". */
    fun line(r: Read, now: Long = System.currentTimeMillis()): String {
        val what =
            when (r.verdict) {
                "idle" -> "P4 idle: nothing waiting"
                "work-waiting" -> "P4 queued: ${r.waiting} day${if (r.waiting == 1) "" else "s"} to read at its next window"
                "ollama-down" -> "P4 waiting: its model server is down"
                "guardian-stale", "no-guardian" -> "P4 off: its guardian isn't running"
                else -> "P4 ${r.verdict}"
            }
        return what + (r.lastReadDay?.let { " · last read $it" } ?: "") + " · checked ${age(r.at, now)} ago"
    }
}
