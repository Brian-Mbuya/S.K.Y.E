package com.jarvis.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One thing NEEDS YOU shows (the UI brief §4c, roadmap M2): its limits are enforced here, when it is made, never left to
 * whoever wrote the words (a rule, a card, a model). The card shows [title] and [detail]; when either had to be cut,
 * [body] holds all of it and the sheet shows that.
 */
data class NeedsYouItem(
    val id: String,
    val kind: Kind,
    val title: String,
    val detail: String,
    val body: String? = null,
    val chips: List<String> = emptyList(),
    val actions: List<NeedAction> = emptyList(),
    val priority: Int = 0,
    val expiresAt: Long? = null,
    /** Where it comes from ("SKYE · MONEY") and when ("12:20"), over the sheet's title. */
    val source: String = "",
    val time: String = "",
    /** What Skye suggests, under the body in the sheet. */
    val suggested: List<String> = emptyList(),
) {
    enum class Kind { ALERT, QUESTION, PERSON, SYSTEM, SUGGESTION, COURSEWORK, CLASS_CHECK }

    companion object {
        const val TITLE_MAX = 60
        const val DETAIL_MAX = 140
        const val CHIPS_MAX = 3
        const val ACTIONS_MAX = 4
        const val LABEL_MAX = 10

        /** [s] in at most [max] characters, an ellipsis where it was cut. */
        fun cut(s: String, max: Int): String {
            val t = s.trim()
            return if (t.length <= max) t else t.take(max - 1).trimEnd() + "…"
        }

        /** An item within its limits: a title or detail too long is cut, and the whole of both goes to the body. */
        fun of(
            id: String,
            kind: Kind,
            title: String,
            detail: String = "",
            body: String? = null,
            chips: List<String> = emptyList(),
            actions: List<NeedAction> = emptyList(),
            priority: Int = 0,
            expiresAt: Long? = null,
            source: String = "",
            time: String = "",
            suggested: List<String> = emptyList(),
        ): NeedsYouItem {
            val shortTitle = cut(title, TITLE_MAX)
            val shortDetail = cut(detail, DETAIL_MAX)
            val clipped = shortTitle != title.trim() || shortDetail != detail.trim()
            val whole = listOfNotNull(title.trim().takeIf { clipped && shortTitle != title.trim() }, detail.trim().takeIf { clipped && it.isNotBlank() }, body?.trim()?.takeIf { it.isNotBlank() })
            return NeedsYouItem(
                id = id,
                kind = kind,
                title = shortTitle,
                detail = shortDetail,
                body = whole.joinToString("\n\n").ifBlank { null },
                chips = chips.filter { it.isNotBlank() }.take(CHIPS_MAX).map { cut(it, 24) },
                actions = actions.take(ACTIONS_MAX).map { it.copy(label = cut(it.label, LABEL_MAX)) },
                priority = priority,
                expiresAt = expiresAt,
                source = source,
                time = time,
                suggested = suggested,
            )
        }
    }
}

/** One answer on an item: [id] is what the screen hands back, [label] at most [NeedsYouItem.LABEL_MAX] characters. */
data class NeedAction(val id: String, val label: String, val primary: Boolean = false)

/**
 * An item ready to show: what it says, what each answer does, and anything the sheet draws beyond the words (a
 * question's options). The action [opens] names opens the sheet instead of answering in place: a question's "Answer"
 * on the card is a way to its options, which the sheet draws in [extra] — there it is not shown again (2026-10-22,
 * Brian: "the card has to be clicked to pop up but answer still does nothing").
 */
class NeedEntry(val item: NeedsYouItem, val onAction: (String) -> Unit, val extra: (@Composable (close: () -> Unit) -> Unit)? = null, val opens: String? = null) {
    /** What a tap on [a] does outside the sheet: open it, or answer. */
    fun tap(a: NeedAction, onOpen: () -> Unit) = if (a.id == opens) onOpen() else onAction(a.id)

    /** The answers the sheet pins: all but the one that only opens it. */
    val sheetActions: List<NeedAction> get() = item.actions.filter { it.id != opens }
}

/** The top item, in full: the source, the title, the detail, the chips, and its first two answers. A tap opens the sheet. */
@Composable
fun NeedsYouCard(e: NeedEntry, onOpen: () -> Unit) {
    val i = e.item
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(Hud.Card).border(1.dp, Hud.Line, RoundedCornerShape(6.dp)).clickable { onOpen() }.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (i.source.isNotBlank()) Text(i.source.uppercase(), style = Hud.label(11.sp, Hud.Orange), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(i.title, style = Hud.words(19.sp, Hud.Text, FontWeight.SemiBold).copy(lineHeight = 24.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (i.detail.isNotBlank()) Text(i.detail, style = Hud.words(14.sp, Hud.Muted).copy(lineHeight = 19.sp), maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (i.chips.isNotEmpty()) Chips(i.chips)
        val shown = i.actions.take(2)
        if (shown.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                shown.forEach { a -> NeedButton(a, Modifier.weight(1f)) { e.tap(a, onOpen) } }
            }
        }
    }
}

/** The second item, one compact row: its title and a way in. */
@Composable
fun NeedsYouRow(e: NeedEntry, onOpen: () -> Unit) {
    val i = e.item
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(6.dp)).background(Hud.Card).border(1.dp, Hud.Line, RoundedCornerShape(6.dp)).clickable { onOpen() }.padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(i.title, style = Hud.words(15.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (i.detail.isNotBlank()) Text(i.detail, style = Hud.words(12.sp, Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        i.actions.firstOrNull { it.primary }?.let { a -> NeedButton(a, Modifier) { e.tap(a, onOpen) } } ?: Text("›", style = Hud.words(20.sp, Hud.Muted))
    }
}

/**
 * The sheet an item opens into (the canvas's "Needs You · expanded"): its source and time, the title, the chips, the
 * body — which scrolls inside the sheet, so a long one never pushes HOME around — what Skye suggests, and its answers:
 * the first two pinned at the bottom, any others above them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NeedsYouSheet(e: NeedEntry, onClose: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = state,
        containerColor = Color(0xFF14100C),
        scrimColor = Color.Black.copy(alpha = 0.72f),
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        dragHandle = { Box(Modifier.padding(top = 10.dp).width(40.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF4A3A2E))) },
    ) { NeedsYouSheetContent(e, onClose) }
}

/** The sheet's insides, apart from the sheet itself (so a screen test can draw it). */
@Composable
fun NeedsYouSheetContent(e: NeedEntry, onClose: () -> Unit) {
    val i = e.item
    Column(Modifier.fillMaxWidth().heightIn(max = 720.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(i.source.uppercase(), style = Hud.label(11.sp, Hud.Orange), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (i.time.isNotBlank()) Text("  ${i.time}", style = Hud.label(11.sp, Hud.Faint), maxLines = 1)
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(44.dp).clickable { onClose() }, contentAlignment = Alignment.Center) { Text("✕", style = Hud.words(18.sp, Hud.Muted)) }
        }
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(i.title, style = Hud.words(24.sp, Hud.Text, FontWeight.SemiBold).copy(lineHeight = 30.sp))
            if (i.chips.isNotEmpty()) Chips(i.chips)
            val words = i.body ?: i.detail
            words.split("\n\n").filter { it.isNotBlank() }.forEach { Text(com.jarvis.app.capture.formatted(it), style = Hud.words(16.sp, Color(0xFFD9D1C7)).copy(lineHeight = 25.6.sp)) }
            e.extra?.invoke(onClose)
            if (i.suggested.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(Color(0xFF1B1510)).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("SUGGESTED", style = Hud.label(11.sp, Hud.Muted))
                    i.suggested.forEach { Text(it, style = Hud.words(15.sp, Hud.Text).copy(lineHeight = 22.sp)) }
                }
            }
            val pinned = e.sheetActions.take(2)
            e.sheetActions.drop(2).forEach { a -> NeedButton(a, Modifier.fillMaxWidth()) { onClose(); e.onAction(a.id) } }
            if (pinned.isEmpty()) Spacer(Modifier.height(4.dp))
        }
        val pinned = e.sheetActions.take(2)
        if (pinned.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF2A1F17)))
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 28.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // The main answer last, on the right, filled.
                pinned.sortedBy { it.primary }.forEach { a -> NeedButton(a, Modifier.weight(1f), tall = true) { onClose(); e.onAction(a.id) } }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(chips: List<String>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        chips.forEach { c -> Text(c.uppercase(), style = Hud.mono(12.sp, Color(0xFFD9D1C7)), modifier = Modifier.border(1.dp, Color(0xFF3A2A1E), RoundedCornerShape(4.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) }
    }
}

/** An answer: 44 dp at least, 4 dp corners; the main one filled in signal orange, the others outlined. */
@Composable
private fun NeedButton(a: NeedAction, modifier: Modifier, tall: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier
            .heightIn(min = if (tall) 48.dp else 44.dp)
            .clip(RoundedCornerShape(4.dp))
            .then(if (a.primary) Modifier.background(Hud.Orange) else Modifier.background(Hud.Tile).border(1.dp, Hud.Line2, RoundedCornerShape(4.dp)))
            .clickable { onClick() }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(a.label, style = Hud.words(if (tall) 16.sp else 14.sp, if (a.primary) Color(0xFF0B0907) else Hud.Text, if (a.primary) FontWeight.SemiBold else FontWeight.Medium), maxLines = 1)
    }
}
