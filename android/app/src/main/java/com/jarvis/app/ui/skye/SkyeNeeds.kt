package com.jarvis.app.ui.skye

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarvis.app.ui.NeedAction
import com.jarvis.app.ui.NeedEntry

/** Answers that put a card away rather than act on it: the × does the first of these the card has. */
private val SET_ASIDE = listOf("later", "skip", "snooze", "OK", "done", "noted", "not")

/**
 * NEEDS YOU (canvas Home, the orange card): "SKYE · NEEDS YOU · 1 OF 2", what it is, the one thing to do, × to put it
 * away, and "Why am I seeing this?" with the rest of what Skye knows and any other answers. A question with more answers
 * than fit shows them as choices.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NeedsCard(e: NeedEntry, index: Int, of: Int, onHide: () -> Unit, modifier: Modifier = Modifier) {
    val t = T
    var why by remember(e.item.id) { mutableStateOf(false) }
    var answering by remember(e.item.id) { mutableStateOf(false) }
    var picked by remember(e.item.id) { mutableStateOf(listOf<String>()) }
    // v3 H4: PICK ONE opens its choices on the card; a choice is said back with Undo, and › moves on.
    var choosing by remember(e.item.id) { mutableStateOf(false) }
    var chosen by remember(e.item.id) { mutableStateOf<String?>(null) }
    val primary = e.item.actions.firstOrNull { it.primary } ?: e.item.actions.lastOrNull()
    val aside = SET_ASIDE.firstNotNullOfOrNull { id -> e.item.actions.firstOrNull { it.id == id && it != primary } }
    val others = e.item.actions.filter { it != primary && it != aside }
    // The count on its own, so the source is never cut to "SKYE · MONEY · 1 …" (2026-12-01).
    val kicker = e.item.source.ifBlank { "SKYE" }.let { if (it == "SKYE" || it == "SKYE · NOW") "SKYE · NEEDS YOU" else it }
    TipPanel(modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 14.dp, top = 12.dp, end = 8.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Kicker(kicker, t.skyeText, Modifier.weight(1f, fill = false))
                        if (of > 1) Text("$index/$of", style = mono(11f, t.sub))
                    }
                    // Every word of it, never cut (2026-12-01: "KSh 2,515 today, share was" ended there).
                    Text(chosen?.let { e.doneTitle(it) }?.takeIf { it.isNotBlank() } ?: e.item.title, style = words(16f, t.text, FontWeight.SemiBold, 1.25f))
                    if (e.item.detail.isNotBlank()) Text(e.item.detail, style = words(13f, t.sub, lineHeight = 1.35f))
                }
                if (primary != null && !answering && chosen == null) {
                    SkyeButton(if (choosing) "CLOSE" else primary.label, onClick = {
                        when {
                            e.choices.isNotEmpty() -> choosing = !choosing
                            primary.id == e.opens -> answering = true
                            // An action with a said-back state (CAP AT 210/DAY): done here, with Undo.
                            e.doneTitle(primary.id).isNotBlank() -> { e.onAction(primary.id); chosen = primary.id }
                            else -> e.onAction(primary.id)
                        }
                    })
                }
                Box(
                    Modifier.size(40.dp).clip(cut(6.dp)).clickable(role = Role.Button) {
                        when {
                            chosen != null -> { e.onAction("next"); onHide() }
                            aside != null -> e.onAction(aside.id)
                            else -> onHide()
                        }
                    }.semantics { contentDescription = if (chosen != null) "Next" else aside?.label ?: "Not now" },
                    contentAlignment = Alignment.Center,
                ) { Text(if (chosen != null) "›" else "×", style = words(20f, t.skyeText)) }
            }
            if (choosing && chosen == null) {
                Column(Modifier.padding(top = 4.dp, end = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    e.choices.forEach { c -> ChoiceButton(c.label, onClick = { e.onAction(c.id); chosen = c.id; choosing = false }, modifier = Modifier.fillMaxWidth()) }
                }
            }
            chosen?.let { id ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(e.doneText(id), style = words(14f, t.text, lineHeight = 1.35f), modifier = Modifier.weight(1f))
                    LinkText("Undo", { e.onAction("undo:$id"); chosen = null })
                }
            }
            val q = e.question
            if (answering && q != null) {
                val many = q.kind == com.jarvis.app.brain.Questions.Kind.MANY
                FlowRow(Modifier.padding(top = 4.dp, end = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (q.options + if (q.id.startsWith("film.")) emptyList() else listOf("Doesn't apply")).forEach { o ->
                        ChoiceButton(o, selected = o in picked, onClick = {
                            when {
                                o == "Doesn't apply" -> e.onAnswer?.invoke(listOf(com.jarvis.app.brain.Questions.NONE))
                                !many -> e.onAnswer?.invoke(listOf(o))
                                o in picked -> picked = picked - o
                                else -> picked = (picked + o).takeLast(q.max)
                            }
                        })
                    }
                }
                if (many) SkyeButton(if (picked.isEmpty()) "Pick up to ${q.max}" else "Answer · ${picked.size}", onClick = { if (picked.isNotEmpty()) e.onAnswer?.invoke(picked) }, modifier = Modifier.padding(top = 4.dp))
            }
            // The detail is the source line under the title (v3 G7); Why holds only what is not already on the card (G6).
            val more = e.item.body?.takeIf { it.isNotBlank() && it != e.item.detail }.orEmpty()
            if (chosen == null && (more.isNotBlank() || others.isNotEmpty())) {
                LinkText(if (why) "Hide why" else "Why am I seeing this?", { why = !why }, color = t.skyeText)
            }
            if (why) {
                if (more.isNotBlank()) Text(more, style = words(13f, t.sub, lineHeight = 1.45f), modifier = Modifier.padding(end = 6.dp))
                if (others.isNotEmpty()) {
                    FlowRow(Modifier.padding(top = 4.dp, end = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        others.forEach { a: NeedAction -> ChoiceButton(a.label, onClick = { e.onAction(a.id) }) }
                    }
                }
            }
        }
    }
}
