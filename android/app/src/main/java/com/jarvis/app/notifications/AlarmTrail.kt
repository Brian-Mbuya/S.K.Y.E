package com.jarvis.app.notifications

import android.content.Context

/**
 * Each alarm's trail, step by step (2026-10-19, Brian's pack, brief 01 B: "do not log scheduled=true merely because
 * an intent was sent"): asked → armed (checked with the OS, and how) or not armed → fired (how late) → rang or held
 * quiet → dismissed / snoozed / missed. Which authority rings it is a step too: the Clock app (confirmed there) or
 * Skye. Settings shows the recent ones and the dump prints them, so a missed alarm says where it stopped.
 *
 * Plain preferences, written synchronously: the scheduler and the receiver are not coroutines, and a receiver must
 * finish fast. A step repeated with the same detail (every sync re-arms) moves its time, it does not pile up.
 */
object AlarmTrail {
    const val ASKED = "asked"
    const val ARMED = "armed"
    const val NOT_ARMED = "not armed"
    const val CLOCK_CONFIRMED = "in the Clock app"
    const val CLOCK_MISSING = "not in the Clock app, Skye rings it"
    const val FIRED = "fired"
    const val RANG = "rang"
    const val HELD_QUIET = "buzzed the watch (quiet place)"
    const val NO_PERMISSION = "not shown: notifications are off"
    const val DISMISSED = "dismissed"
    const val SNOOZED = "snoozed"
    const val MISSED = "missed"

    data class Step(val step: String, val at: Long, val detail: String)

    data class Alarm(val id: String, val title: String, val due: Long, val steps: List<Step>) {
        val last: Step? get() = steps.lastOrNull()
    }

    private const val PREFS = "alarm_trail"
    private const val KEEP_MS = 7L * 24 * 60 * 60_000L
    private const val PER_ALARM = 16

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** [step] for alarm [id] now. [title] and [due] are kept with it the first time they are known. */
    fun note(context: Context, id: String, step: String, detail: String = "", title: String? = null, due: Long? = null, now: Long = System.currentTimeMillis()) {
        runCatching {
            val p = prefs(context)
            val old = decode(id, p.getString(id, null))
            val steps = old?.steps.orEmpty()
            val next =
                if (steps.lastOrNull()?.let { it.step == step && it.detail == detail } == true) steps.dropLast(1) + Step(step, now, detail)
                else (steps + Step(step, now, detail)).takeLast(PER_ALARM)
            val a = Alarm(id, title ?: old?.title.orEmpty(), due ?: old?.due ?: 0L, next)
            val edit = p.edit().putString(id, encode(a))
            // Old trails go: a week is enough to answer "why didn't it ring?".
            if (p.all.size > 120) p.all.forEach { (k, v) -> decode(k, v as? String)?.takeIf { now - (it.last?.at ?: 0L) > KEEP_MS }?.let { edit.remove(k) } }
            edit.apply()
        }
    }

    fun of(context: Context, id: String): Alarm? = runCatching { decode(id, prefs(context).getString(id, null)) }.getOrNull()

    /** Alarms with a step since [sinceMs], the latest first. */
    fun recent(context: Context, sinceMs: Long): List<Alarm> =
        runCatching { prefs(context).all.mapNotNull { (k, v) -> decode(k, v as? String) }.filter { (it.last?.at ?: 0L) >= sinceMs }.sortedByDescending { it.last?.at ?: 0L } }
            .getOrDefault(emptyList())

    /** One line per alarm: "Test alarm 21:58 · armed (exact, checked) · fired 3 s late · rang · dismissed". */
    fun line(a: Alarm, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        fun hm(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).let { "%02d:%02d".format(it.hour, it.minute) }
        val due = if (a.due > 0) " " + hm(a.due) else ""
        return a.title.ifBlank { "Alarm" } + due + " · " + a.steps.joinToString(" · ") { s -> s.step + (if (s.detail.isNotBlank()) " (${s.detail})" else "") }
    }

    // id\u001ftitle\u001fdue then one step per line: step\u001fat\u001fdetail
    private const val SEP = '\u001f'

    internal fun encode(a: Alarm): String =
        (listOf("${a.title.replace(SEP, ' ').replace('\n', ' ')}$SEP${a.due}") + a.steps.map { "${it.step}$SEP${it.at}$SEP${it.detail.replace(SEP, ' ').replace('\n', ' ')}" }).joinToString("\n")

    internal fun decode(id: String, raw: String?): Alarm? {
        raw ?: return null
        val lines = raw.split('\n')
        val head = lines.first().split(SEP)
        val steps = lines.drop(1).mapNotNull { l -> l.split(SEP).takeIf { it.size == 3 }?.let { Step(it[0], it[1].toLongOrNull() ?: return@mapNotNull null, it[2]) } }
        return Alarm(id, head.getOrNull(0).orEmpty(), head.getOrNull(1)?.toLongOrNull() ?: 0L, steps)
    }
}
