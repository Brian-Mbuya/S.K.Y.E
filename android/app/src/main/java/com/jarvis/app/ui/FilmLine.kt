package com.jarvis.app.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ai.FilmBook
import java.time.ZonedDateTime

/**
 * HOME on a day with a film slot, and only then: when, and what Skye has ready (2026-11-04, Brian: "an automated jarvis-like
 * system, which works without me even noticing but feeling it, and how do i feel that when i have to look for it"). Nothing
 * to open and no section to find: at the slot, NEEDS YOU asks his mood and the pick is made for it.
 */
@Composable
fun FilmHomeLine() {
    val ahead = FilmBook.today(LocalContext.current, ZonedDateTime.now()) ?: return
    Row(Modifier.fillMaxWidth().padding(top = 14.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("FILM", style = Hud.label(10.sp, Hud.Orange), modifier = Modifier.width(52.dp))
        Text(ahead, style = Hud.words(14.sp, Hud.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
