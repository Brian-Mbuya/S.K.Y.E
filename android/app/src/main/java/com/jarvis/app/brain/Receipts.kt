package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow

/**
 * What Skye did on her own, said in her words (2026-11-17, expression design §3, docs/design/2026-11-17-skye-expression.md).
 * Jarvis's best line is "I've taken the liberty": acting quietly and owning it. Read from the event log she already keeps, so a
 * receipt can never claim a thing she did not record. His own acts (via "him", "bar", "command") are not hers.
 */
object Receipts {
    data class Receipt(val at: Long, val text: String, val kind: Kind)

    enum class Kind { TASK, CLASS, PLACE, HEALED }

    private val MESSAGE_SOURCES = setOf("message", "chat plan", "chat ask")

    /** The event types a receipt can come from: read only these, never the whole day's log. */
    val TYPES = listOf(EventType.TASK_CREATED, EventType.CLASS_CONFIRMED, EventType.PLACE_NAMED, EventType.RECOVERY_VERIFIED)

    fun of(rows: List<EventRow>, limit: Int = 12): List<Receipt> =
        rows.mapNotNull(::one).sortedByDescending { it.at }.distinctBy { it.text }.take(limit)

    private fun one(row: EventRow): Receipt? =
        when (row.type) {
            EventType.TASK_CREATED -> {
                val from = EventFields.string(row, "from")
                val title = EventFields.string(row, "title")?.takeIf { it.isNotBlank() }
                if (from !in MESSAGE_SOURCES || title == null) null
                else {
                    val who = EventFields.string(row, "with")?.takeIf { it.isNotBlank() }
                    Receipt(row.at, "Made a task from " + (who?.let { "$it's chat" } ?: "a message") + ": " + title, Kind.TASK)
                }
            }
            EventType.CLASS_CONFIRMED ->
                if (EventFields.string(row, "via") != "model") null
                else {
                    val unit = row.refId?.removePrefix("class:")?.substringBefore(':')?.takeIf { it.isNotBlank() } ?: "a class"
                    val where = EventFields.string(row, "in")?.takeIf { it.isNotBlank() }
                    Receipt(row.at, "Marked $unit as on" + (where?.let { ", from $it" } ?: ""), Kind.CLASS)
                }
            EventType.PLACE_NAMED -> {
                val via = EventFields.string(row, "via")
                val label = EventFields.string(row, "label")?.takeIf { it.isNotBlank() }
                if (via == "him" || label == null) null else Receipt(row.at, "Named a place: $label", Kind.PLACE)
            }
            EventType.RECOVERY_VERIFIED -> {
                val check = EventFields.string(row, "check")?.lowercase()?.replace('_', ' ')
                Receipt(row.at, "Fixed something myself" + (check?.let { ": $it" } ?: ""), Kind.HEALED)
            }
            else -> null
        }
}
