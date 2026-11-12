package com.jarvis.app.capture

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.style.TextAlign
import com.jarvis.app.ui.theme.JarvisColors
import kotlinx.coroutines.delay

/**
 * "Tell Jarvis anything…" — the one field, fixed at the bottom of the one
 * screen (v5). The only way data gets in.
 *
 * The parse renders as chips under the field before anything is saved, so
 * what Enter will do is visible first. Coral is reserved for the live save
 * button; the rest is hairline.
 */
@Composable
fun CaptureBar(vm: CaptureViewModel, focus: Boolean = false) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    // Opened to be typed into (the assistant gesture, selected text): the cursor is in the field at once.
    val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(focus) { if (focus) runCatching { focusRequester.requestFocus() } }

    LaunchedEffect(state.saved) {
        if (state.saved != null) {
            delay(2200)
            vm.savedShown()
        }
    }

    Column(
        Modifier.fillMaxWidth()
            .background(JarvisColors.Background)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        if (state.asked != null) AnswerCard(state, onYes = vm::confirm, onClose = { keyboard?.hide(); vm.dismissAnswer() })
        Row(
            Modifier.fillMaxWidth().height(20.dp).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val saved = state.saved
            val parse = state.parse
            when {
                saved != null ->
                    Text(saved, color = JarvisColors.Ok, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                parse != null -> {
                    Text(
                        when (parse.kind) {
                            CaptureKind.DEADLINE -> "Deadline"
                            CaptureKind.REMINDER -> "Reminder"
                            CaptureKind.TASK -> "Task"
                            CaptureKind.REMOVE -> "Remove"
                        },
                        color = JarvisColors.Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    parse.unitCode?.let { Chip(it) }
                    parse.dayLabel?.let { Chip(it) }
                    parse.time?.let { Chip(String.format(java.util.Locale.ROOT, "%02d:%02d", it.hour, it.minute)) }
                    if (parse.kind == CaptureKind.REMOVE && parse.title.isNotBlank()) Chip("“${parse.title}”")
                    if (parse.dayLabel == null && parse.time == null && parse.kind != CaptureKind.REMOVE) Chip("no date")
                    if (parse.kind == CaptureKind.DEADLINE && parse.unitCode == null) Chip("no unit → task")
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(3.dp))
                .background(JarvisColors.Surface)
                .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(3.dp))
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("›", color = JarvisColors.Accent, fontSize = 18.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, modifier = Modifier.padding(end = 8.dp))
            Box(Modifier.weight(1f)) {
                if (state.text.isEmpty()) {
                    Text("Ask or tell Skye…", color = JarvisColors.TextFaint, fontSize = 15.sp)
                }
                BasicTextField(
                    value = state.text,
                    onValueChange = vm::onTextChange,
                    singleLine = true,
                    textStyle = TextStyle(color = JarvisColors.Text, fontSize = 15.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Words),
                    cursorBrush = SolidColor(JarvisColors.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { vm.commit(context) }),
                    // The keyboard goes when the field loses focus (device audit D8: closing an answer left the keyboard
                    // up and typing into nothing).
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).focusRequester(focusRequester).onFocusChanged { if (it.isFocused) vm.warm() else keyboard?.hide() },
                )
            }
            Spacer(Modifier.width(8.dp))
            val live = state.text.isNotBlank()
            Box(
                Modifier.size(38.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (live) JarvisColors.Accent else JarvisColors.Surface3)
                    .clickable(enabled = live) { vm.commit(context) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "+",
                    color = if (live) JarvisColors.OnAccent else JarvisColors.TextFaint,
                    fontSize = 19.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * The on-phone brain's answer (2026-10-07): what he asked in faint type, the answer under it,
 * and a "Yes" only when the executor holds an act for his say-so. Stays until closed.
 */
@Composable
fun AnswerCard(state: CaptureUiState, onYes: () -> Unit, onClose: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(JarvisColors.Surface)
            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(3.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                state.asked.orEmpty(),
                color = JarvisColors.TextFaint,
                fontSize = 12.sp,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            Text(
                "×",
                color = JarvisColors.TextFaint,
                fontSize = 18.sp,
                modifier = Modifier.clickable(onClick = onClose).padding(start = 12.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        if (state.thinking) {
            Text("Got it, reading it. Carry on, the answer lands here.", color = JarvisColors.Accent, fontSize = 14.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data)
        } else {
            Text(
                formatted(state.answer.orEmpty()),
                color = JarvisColors.Text,
                fontSize = 15.sp,
                fontFamily = com.jarvis.app.ui.theme.JarvisType.Words,
                modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
            )
            if (state.confirmToken != null || state.undo != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    if (state.undo != null) "Undo" else "Yes, do it",
                    color = JarvisColors.OnAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier =
                        Modifier.clip(RoundedCornerShape(3.dp))
                            .background(JarvisColors.Accent)
                            .clickable(onClick = onYes)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
    }
}

@Composable
private fun Chip(text: String) {
    Text(
        text,
        color = JarvisColors.TextMuted,
        fontSize = 11.sp,
        fontFamily = com.jarvis.app.ui.theme.JarvisType.Data,
        modifier =
            Modifier.border(1.dp, JarvisColors.Hairline, RoundedCornerShape(2.dp))
                .padding(horizontal = 8.dp, vertical = 1.dp),
    )
}

/**
 * An answer laid out for a phone (2026-10-29, Brian: "format it output properly"): "- " and "• " lines as bullets, "1." lines
 * kept, **bold** bold, a sentence run longer than two lines broken at its sentences, and a "^ " line (a source, a reason)
 * smaller and muted under the line above it. Nothing else is read as markup.
 */
internal fun formatted(text: String): androidx.compose.ui.text.AnnotatedString {
    val lines =
        text.trim().lines().flatMap { line ->
            val t = line.trim()
            // One long paragraph with no breaks of its own: a line per sentence or two.
            if (text.lines().size == 1 && t.length > 140) Regex("""(?<=[.!?])\s+(?=[A-Z])""").split(t) else listOf(t)
        }
    return androidx.compose.ui.text.buildAnnotatedString {
        lines.forEachIndexed { i, raw ->
            if (i > 0) append('\n')
            if (raw.startsWith("^ ")) {
                pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = 13.sp, color = com.jarvis.app.ui.Hud.Muted))
                append(raw.removePrefix("^ "))
                pop()
                return@forEachIndexed
            }
            val bullet = Regex("""^[-•*]\s+""").find(raw)
            val body = if (bullet != null) { append("•  "); raw.substring(bullet.range.last + 1) } else raw
            var at = 0
            for (m in Regex("""\*\*(.+?)\*\*""").findAll(body)) {
                append(body.substring(at, m.range.first))
                pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
                append(m.groupValues[1])
                pop()
                at = m.range.last + 1
            }
            append(body.substring(at))
        }
    }
}
