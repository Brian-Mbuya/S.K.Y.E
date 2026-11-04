package com.jarvis.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ai.FilmBook
import com.jarvis.app.brain.FilmPick
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * TODAY's films line (2026-11-04): folded to one line under the day; open, the week's slots, how his list did against the
 * bar, today's surprise, and his mood to pick by. A tap on a title says he is watching it. Read from what the phone keeps,
 * so it opens with the Dell off.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilmLine() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Text(
        if (open) "Hide films" else "Films ›",
        style = Hud.words(13.sp, Hud.Faint),
        modifier = Modifier.padding(top = 18.dp, start = 4.dp).clickable { open = !open },
    )
    if (!open) return
    val slate = remember { FilmBook.slate(context) }
    if (slate == null) {
        Text("Nothing from the Dell yet. The first search takes a few nights.", style = Hud.words(14.sp, Hud.Text), modifier = Modifier.padding(top = 6.dp, start = 4.dp))
        return
    }
    val today = LocalDate.now()
    val slots = remember { FilmBook.plan(context) }
    Column(Modifier.padding(top = 6.dp, start = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("THIS WEEK")
        if (slots.isEmpty()) {
            Text("No free stretch this week.", style = Hud.words(14.sp, Hud.Muted))
        } else {
            slots.forEach { s ->
                val day = if (s.date == today) "Today" else s.date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
                val free = if (s.freeDay) "free day" else "evening"
                Text("$day ${s.start} · up to ${s.minutes / 60} h ${"%02d".format(s.minutes % 60)} · $free", style = Hud.words(14.sp, Hud.Text))
            }
        }
        FilmBook.listLine(slate.list)?.let { line ->
            Heading("YOUR LIST")
            Text(line, style = Hud.words(14.sp, Hud.Text))
        }
        Heading("THE SEARCH")
        Text("${slate.status.judged} of ${slate.status.pool} read by the P4", style = Hud.words(14.sp, Hud.Text))
        remember { FilmBook.surprise(context, today) }?.let { t ->
            Heading("TODAY'S SURPRISE")
            Text("${t.title} · ${t.year ?: "?"} · %.1f".format(t.rating), style = Hud.words(14.sp, Hud.Text))
            if (t.pitch.isNotBlank()) Text(t.pitch, style = Hud.words(13.sp, Hud.Muted))
        }
        Heading("HOW ARE YOU NOW?")
        var mood by remember { mutableStateOf<FilmPick.Mood?>(null) }
        var watching by remember { mutableStateOf(FilmBook.watching(context)?.title) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FilmPick.Mood.entries.forEach { m -> Chip(m.said, m == mood) { mood = m } }
        }
        mood?.let { m ->
            val minutes = slots.firstOrNull { it.date == today }?.minutes ?: NOW_MINUTES
            val picks = remember(m) { FilmBook.picks(context, m, minutes) }
            if (picks.isEmpty()) Text("Nothing judged fits yet.", style = Hud.words(14.sp, Hud.Muted))
            picks.forEach { p ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(Hud.Tile).clickable {
                        FilmBook.start(context, p.title, m.said)
                        watching = p.title.title
                    }.padding(12.dp),
                ) {
                    Text(FilmBook.describe(p), style = Hud.words(14.sp, Hud.Text))
                }
            }
        }
        watching?.let { Text("Watching $it. Skye will ask how it was.", style = Hud.words(13.sp, Hud.Orange)) }
    }
}

/** With no slot today, a pick assumes an evening's worth. */
private const val NOW_MINUTES = 180

@Composable
private fun Heading(text: String) {
    Text(text, style = Hud.label(10.sp, Hud.Faint))
}

@Composable
private fun Chip(text: String, on: Boolean, onTap: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(4.dp))
            .then(if (on) Modifier.background(Hud.Orange) else Modifier.background(Hud.Tile).border(1.dp, Hud.Line2, RoundedCornerShape(4.dp)))
            .clickable(onClick = onTap)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Hud.words(14.sp, if (on) Hud.Ground else Hud.Text))
    }
}
