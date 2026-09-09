package com.jarvis.app.ui.jarvis

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ui.JarvisIcons
import com.jarvis.app.ui.theme.JarvisColors

/**
 * The assistant, present on every screen without being in the way.
 *
 * Chat used to be the only door to Jarvis, which meant that standing on a
 * question and wanting to ask about it required leaving it, opening a different
 * tab, and describing what you had just been looking at. The orb removes that
 * round trip: it asks about wherever you already are.
 *
 * Small, edge-anchored, and it hides while the list underneath is moving — an
 * affordance that covers content is a worse trade than one you have to stop
 * scrolling to reach.
 */
@Composable
fun BoxScope.JarvisOrb(visible: Boolean, onClick: () -> Unit) {
    if (!visible) return
    Box(
        Modifier.align(Alignment.BottomEnd)
            .padding(end = 18.dp, bottom = 18.dp)
            .size(48.dp)
            .clip(CircleShape)
            .background(JarvisColors.Accent)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            JarvisIcons.Chat,
            contentDescription = "Ask Jarvis about this screen",
            tint = JarvisColors.OnAccent,
            modifier = Modifier.size(21.dp),
        )
    }
}

/**
 * The contextual sheet.
 *
 * The context line above the input is not decoration: it shows exactly what
 * Jarvis is being told about where the user is. Context they cannot inspect is
 * context they cannot trust, and the failure mode of an invisible contract is
 * an assistant confidently answering about the wrong question.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JarvisSheet(
    context: JarvisContext,
    state: OverlayUiState,
    suggestions: List<String>,
    onAsk: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!state.open) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draft by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = JarvisColors.Surface,
    ) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(JarvisColors.Accent))
                Spacer(Modifier.width(9.dp))
                Text(
                    "ASKING ABOUT",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 9.5.sp,
                    letterSpacing = 1.8.sp,
                    color = JarvisColors.TextFaint,
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    context.describe(),
                    style = MaterialTheme.typography.bodySmall,
                    color = JarvisColors.Accent,
                    modifier = Modifier.weight(1f),
                )
                if (state.turns.isNotEmpty()) {
                    TextButton(onClick = onDismiss) {
                        Text("Close", color = JarvisColors.TextMuted)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            if (state.turns.isNotEmpty()) {
                Column(
                    Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    state.turns.forEach { turn -> Turn(turn) }
                }
                Spacer(Modifier.height(16.dp))
            } else {
                // The lazy path: three taps that cover most of what gets asked
                // from this screen, phrased as the user would phrase it.
                suggestions.forEach { suggestion ->
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(12.dp))
                            .clickable { onAsk(suggestion) }
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Text(
                            suggestion,
                            style = MaterialTheme.typography.bodyMedium,
                            color = JarvisColors.Text,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            if (state.sending) {
                // The stage the server is actually in, not the word "thinking".
                // One line here rather than the Chat screen's trail: the sheet
                // is a glance, and a growing list would push the input down.
                Text(
                    state.progress.lastOrNull() ?: "Working on it…",
                    style = MaterialTheme.typography.bodySmall,
                    color = JarvisColors.TextFaint,
                )
                Spacer(Modifier.height(8.dp))
            }

            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(JarvisColors.Surface2)
                    .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(24.dp))
                    .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.foundation.text.BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                    textStyle =
                        MaterialTheme.typography.bodyMedium.copy(color = JarvisColors.Text),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(JarvisColors.Accent),
                    decorationBox = { inner ->
                        if (draft.isEmpty()) {
                            Text(
                                "Ask about this…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = JarvisColors.TextFaint,
                            )
                        }
                        inner()
                    },
                )
                TextButton(
                    onClick = {
                        val question = draft
                        draft = ""
                        onAsk(question)
                    },
                    enabled = draft.isNotBlank() && !state.sending,
                ) {
                    Text("Ask", color = JarvisColors.Accent, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun Turn(turn: OverlayTurn) {
    Column {
        Text(
            turn.question,
            style = MaterialTheme.typography.bodyMedium,
            color = JarvisColors.TextMuted,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            turn.answer,
            style = MaterialTheme.typography.bodyMedium,
            color = JarvisColors.Text,
        )
        // The mode is stated on every answer that is not a full one. An offline
        // paragraph that reads like a normal answer is a lie about what
        // happened, and the user has no other way to tell.
        if (turn.mode != AnswerMode.FULL) {
            Spacer(Modifier.height(8.dp))
            val (label, tint) =
                when (turn.mode) {
                    AnswerMode.LOCAL -> "FROM THE PHONE" to JarvisColors.Warn
                    AnswerMode.NEEDS_SERVER -> "NEEDS THE SERVER" to JarvisColors.Danger
                    AnswerMode.FULL -> "" to JarvisColors.Ok
                }
            Text(
                label,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 9.sp,
                letterSpacing = 1.6.sp,
                color = tint,
            )
        }
    }
}

/** Openers worth a tap, chosen by where the user is standing. */
fun suggestionsFor(context: JarvisContext): List<String> =
    when (context.screen) {
        "today" -> listOf("What should I do first?", "What's due this week?", "Plan my evening")
        "planner_block" ->
            listOf("Why this now?", "What happens if I skip this?", "Can I move this?")
        "unit_detail" ->
            listOf(
                "What comes up most in this unit?",
                "What am I weakest on here?",
                "What should I revise first?",
            )
        "question" ->
            listOf("Explain this question", "Why is this wrong?", "How is this usually marked?")
        "study" -> listOf("Which unit needs me most?", "What's unverified?")
        else -> listOf("What should I do first?", "What's due this week?")
    }
