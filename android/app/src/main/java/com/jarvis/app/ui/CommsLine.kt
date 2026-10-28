package com.jarvis.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.brain.Certainty
import com.jarvis.app.brain.RecScope
import com.jarvis.app.brain.Recommendation

private fun accentOf(scope: RecScope): Color =
    when (scope) {
        RecScope.TASKS -> Hud.Orange
        RecScope.MONEY -> Hud.Violet
        RecScope.BODY -> Hud.Teal
    }

/**
 * The Comms Line (Brian's spec §8): one 44dp line at the bottom of a tab, above the dock, with Skye's top recommendation
 * for that tab. Near-black, a 1dp top border in the tab's accent at 55%, a small diamond, SKYE, the title, and "1/2" (or
 * "1/2 · 1↑" when one is on HOME). Tap: the sheet. Swipe left or right: the next or previous. Swipe down: snooze 3 h.
 * A new item gets one 300ms scanline sweep; nothing loops.
 */
@Composable
internal fun CommsLine(items: List<Recommendation>, onHome: Int, scope: RecScope, actions: HomeActions, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    var at by remember(items.map { it.id }) { mutableIntStateOf(0) }
    val rec = items[at.coerceIn(0, items.lastIndex)]
    var open by remember { mutableStateOf(false) }
    val accent = accentOf(scope)
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(rec.id) {
        sweep.snapTo(0f)
        sweep.animateTo(1f, tween(300))
    }
    Row(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .background(Color(0xFF0C0A08).copy(alpha = 0.96f))
            .drawBehind {
                drawRect(accent.copy(alpha = 0.55f), Offset.Zero, Size(size.width, 1.dp.toPx()))
                if (sweep.value in 0.01f..0.99f) drawRect(accent.copy(alpha = 0.35f), Offset(size.width * sweep.value - 2.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
            }
            .clickable { open = true }
            .pointerInput(items.size) {
                var dx = 0f
                detectHorizontalDragGestures(onDragEnd = {
                    if (dx < -60f) at = (at + 1) % items.size else if (dx > 60f) at = (at - 1 + items.size) % items.size
                    dx = 0f
                }) { _, d -> dx += d }
            }
            .pointerInput(rec.id) {
                var dy = 0f
                detectVerticalDragGestures(onDragEnd = {
                    if (dy > 60f) actions.recHide(rec, false)
                    dy = 0f
                }) { _, d -> dy += d }
            }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).rotate(45f).background(accent))
        Spacer(Modifier.width(8.dp))
        Text("SKYE", style = Hud.label(10.sp, accent))
        Spacer(Modifier.width(10.dp))
        Text(rec.title, style = Hud.words(14.sp, Hud.Text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Text("${at + 1}/${items.size}" + if (onHome > 0) " · $onHome↑" else "", style = Hud.mono(11.sp, Hud.Muted))
    }
    if (open) RecSheet(rec, "FROM ${scope.name} · ${at + 1}/${items.size}", accent, actions) { open = false }
}

/** The sheet a tap opens: where it is from, the title, why, the evidence, how sure, its answers, Snooze and Not useful. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecSheet(rec: Recommendation, from: String, accent: Color, actions: HomeActions, onClose: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = state,
        containerColor = Color(0xFF14100C),
        scrimColor = Color.Black.copy(alpha = 0.72f),
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(from, style = Hud.label(10.sp, accent))
            Text(rec.title, style = Hud.words(20.sp, Hud.Text))
            if (rec.why.isNotBlank()) Text(rec.why, style = Hud.words(15.sp, Hud.Muted))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rec.evidence.forEach { e -> Text(e, style = Hud.mono(10.sp, Hud.Text), modifier = Modifier.border(1.dp, Hud.Line, RoundedCornerShape(3.dp)).padding(horizontal = 6.dp, vertical = 3.dp)) }
            }
            Text(
                when (rec.certainty) {
                    Certainty.CERTAIN -> "CERTAIN"
                    Certainty.LIKELY -> "LIKELY"
                    Certainty.GUESS -> "A GUESS"
                },
                style = Hud.label(10.sp, Hud.Faint),
            )
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rec.actions.forEach { a ->
                    SheetButton(a.label, accent, filled = true) {
                        actions.recAct(rec, a)
                        onClose()
                    }
                }
                SheetButton("Snooze", accent) {
                    actions.recHide(rec, false)
                    onClose()
                }
                SheetButton("Not useful", accent) {
                    actions.recHide(rec, true)
                    onClose()
                }
            }
        }
    }
}

@Composable
private fun SheetButton(label: String, accent: Color, filled: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(4.dp)).background(if (filled) accent else Color.Transparent).border(1.dp, if (filled) accent else Hud.Line, RoundedCornerShape(4.dp)).clickable { onClick() }.padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = Hud.words(14.sp, if (filled) Hud.Ground else Hud.Text)) }
}
