package com.jarvis.app.ui.skye

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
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
fun NeedsCard(e: NeedEntry, index: Int, of: Int, onHide: () -> Unit, modifier: Modifier = Modifier, onNext: (() -> Unit)? = null) {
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
            // Kicker, count and × on top; the words full width under them; the answer below (2026-12-01: beside a wide
            // button the words were squeezed into a narrow column and the kicker cut to "SKYE …").
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Kicker(kicker, t.skyeText, Modifier.weight(1f))
                // "2/4 ›": a tap shows the next card without setting this one aside.
                if (of > 1) Text("$index/$of ›", style = mono(12f, t.skyeText), modifier = Modifier.clip(cut(4.dp)).clickable(role = Role.Button, enabled = onNext != null) { onNext?.invoke() }.semantics { contentDescription = "Next card, $index of $of" }.padding(horizontal = 8.dp, vertical = 10.dp))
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
            // Every word of it, a tap away: three lines each on the card, "more" opens the rest in place, so a long card
            // never pushes the Tell bar and the dock off HOME (2026-12-01).
            var full by remember(e.item.id) { mutableStateOf(false) }
            var cut by remember(e.item.id) { mutableStateOf(false) }
            val lines = if (full) Int.MAX_VALUE else 2
            // What "more" opens: the rest of the words, and the why that is not already on the card (G6).
            val more = e.item.body?.takeIf { it.isNotBlank() && it != e.item.detail }.orEmpty()
            val hasMore = cut || more.isNotBlank() || others.isNotEmpty()
            // Opened, the words scroll inside the card, so the answer and "less" stay in reach.
            Column(Modifier.heightIn(max = if (full) 150.dp else 400.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(chosen?.let { e.doneTitle(it) }?.takeIf { it.isNotBlank() } ?: e.item.title, style = words(16f, t.text, FontWeight.SemiBold, 1.25f), maxLines = lines, overflow = TextOverflow.Ellipsis, onTextLayout = { if (it.hasVisualOverflow) cut = true }, modifier = Modifier.padding(end = 6.dp))
                if (e.item.detail.isNotBlank()) Text(e.item.detail, style = words(13f, t.sub, lineHeight = 1.35f), maxLines = lines, overflow = TextOverflow.Ellipsis, onTextLayout = { if (it.hasVisualOverflow) cut = true }, modifier = Modifier.padding(end = 6.dp))
                if (full && more.isNotBlank()) Text(more, style = words(13f, t.sub, lineHeight = 1.45f), modifier = Modifier.padding(end = 6.dp))
            }
            // "more" and the answer on one row, so the card stays short (2026-12-01: a long news card pushed the dock off HOME).
            if ((hasMore && chosen == null) || (primary != null && !answering && chosen == null)) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (hasMore && chosen == null) LinkText(if (full) "less" else "more", { full = !full; why = full }, color = t.skyeText, size = 14f)
                    Spacer(Modifier.weight(1f))
                    if (primary != null && !answering && chosen == null) SkyeButton(if (choosing) "CLOSE" else primary.label, onClick = {
                        when {
                            e.choices.isNotEmpty() -> choosing = !choosing
                            primary.id == e.opens -> answering = true
                            // An action with a said-back state (CAP AT 210/DAY): done here, with Undo.
                            e.doneTitle(primary.id).isNotBlank() -> { e.onAction(primary.id); chosen = primary.id }
                            else -> e.onAction(primary.id)
                        }
                    })
                }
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
            if (why) {
                if (others.isNotEmpty()) {
                    FlowRow(Modifier.padding(top = 4.dp, end = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        others.forEach { a: NeedAction -> ChoiceButton(a.label, onClick = { e.onAction(a.id) }) }
                    }
                }
            }
        }
    }
}
