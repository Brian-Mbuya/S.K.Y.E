package com.jarvis.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.Receipts
import java.time.Instant
import java.time.ZoneId

/**
 * "I did 3 things today ›" (expression design §3): what she did on her own since this morning, with her DID face. Never pushed,
 * never a card that asks anything: a quiet line that proves she is working. A tap lists them, newest first.
 */
@Composable
fun ReceiptsLine(refreshKey: Any? = null) {
    val app = LocalContext.current.applicationContext as JarvisApp
    var items by remember { mutableStateOf(emptyList<Receipts.Receipt>()) }
    LaunchedEffect(refreshKey) {
        val since = java.time.LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val dao = app.container.database.eventDao()
        items = runCatching { Receipts.of(Receipts.TYPES.flatMap { dao.ofType(it, since) }) }.getOrDefault(emptyList())
    }
    if (items.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable { open = true }, verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(52.dp), verticalAlignment = Alignment.CenterVertically) { SkyeMark(SkyeState.DID, Hud.Teal) }
        val n = items.size
        Text(
            if (n == 1) "I did one thing: ${items[0].text}" else "I did $n things today",
            style = Hud.words(13.sp, Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        if (n > 1) Text("  ›", style = Hud.mono(11.sp, Hud.Faint))
    }
    if (open) {
        val zone = ZoneId.systemDefault()
        val e =
            NeedEntry(
                NeedsYouItem.of("receipts", NeedsYouItem.Kind.SYSTEM, "What I did today", source = "SKYE"),
                onAction = {},
                extra = { _ ->
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items.forEach { r ->
                            Row(verticalAlignment = Alignment.Top) {
                                val t = Instant.ofEpochMilli(r.at).atZone(zone)
                                Text("%02d:%02d".format(t.hour, t.minute), style = Hud.mono(12.sp, Hud.Faint), modifier = Modifier.width(52.dp))
                                Text(r.text, style = Hud.words(15.sp, Hud.Text))
                            }
                        }
                    }
                },
            )
        NeedsYouSheet(e) { open = false }
    }
}
