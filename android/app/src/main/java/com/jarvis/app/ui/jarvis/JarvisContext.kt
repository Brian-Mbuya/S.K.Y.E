package com.jarvis.app.ui.jarvis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What the user is looking at, as identifiers.
 *
 * The contract that lets "why is this wrong?" work while standing on COSC 464 →
 * RSA → 2024 → Question 3 without saying any of it out loud. Jarvis resolves
 * these ids through the tools he already has.
 *
 * **Ids and one label, never content.** No document text, no question body, no
 * list of what is on screen. The temptation is real — pasting the visible
 * question would make the first demo look better — and it is exactly how a
 * prompt quietly grows to hold an unreviewed slice of the app. The server
 * mirrors this type with `extra="forbid"`, so a field added here without being
 * added there is rejected whole rather than silently dropped: the boundary
 * fails loudly on the way in.
 *
 * [unitCode] is the one human-readable field, and it is a label ("COSC 464") so
 * a reply can name the unit without a lookup.
 */
@Serializable
data class JarvisContext(
    /** A short slug: "today", "study", "unit_detail", "question". */
    val screen: String,
    @SerialName("unit_id") val unitId: String? = null,
    @SerialName("unit_code") val unitCode: String? = null,
    @SerialName("topic_id") val topicId: String? = null,
    @SerialName("document_id") val documentId: String? = null,
    @SerialName("question_id") val questionId: String? = null,
    @SerialName("planner_block_id") val plannerBlockId: String? = null,
    @SerialName("selected_item_id") val selectedItemId: String? = null,
) {
    /**
     * What the assistant sheet shows above the input, so the user can see
     * exactly what Jarvis is being told — and correct it if it is wrong.
     *
     * Context the user cannot inspect is context they cannot trust.
     */
    fun describe(): String =
        buildList {
                unitCode?.let { add(it) }
                if (questionId != null) add("this question")
                else if (documentId != null) add("this document")
                else if (topicId != null) add("this topic")
                if (plannerBlockId != null) add("this block")
            }
            .joinToString(" · ")
            .ifBlank { readableScreen() }

    private fun readableScreen(): String =
        when (screen) {
            "today" -> "Today"
            "study" -> "Study"
            "unit_detail" -> "this unit"
            "question" -> "this question"
            else -> screen.replace('_', ' ')
        }
}
