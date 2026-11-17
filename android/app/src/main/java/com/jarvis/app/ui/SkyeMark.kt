package com.jarvis.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Skye's face (2026-11-17, Brian: "leave voice out since it's robotic but still give Skye a proper way for expression"; design
 * in docs/design/2026-11-17-skye-expression.md). The diamond she already wore on the Comms Line, now on every line she speaks,
 * and its look says her state without words. Only THINKING moves for longer than an arrival; NEEDS and DID pulse once.
 */
enum class SkyeState {
    /** Nothing needs him. */
    CALM,

    /** Working on something he asked; breathes until the work stops. */
    THINKING,

    /** A decision only he can make. */
    NEEDS,

    /** She acted (an alarm set, an item moved). */
    DID,

    /** She is guessing and says so: a hollow mark. */
    UNSURE,
    ;

    companion object
}

/** How a certainty reads on her face: a guess is hollow, anything firmer is solid. */
fun SkyeState.Companion.of(certainty: com.jarvis.app.brain.Certainty): SkyeState =
    if (certainty == com.jarvis.app.brain.Certainty.GUESS) SkyeState.UNSURE else SkyeState.CALM

@Composable
fun SkyeMark(state: SkyeState, accent: Color = Hud.Orange, size: Dp = 7.dp, modifier: Modifier = Modifier) {
    val glow = remember { Animatable(1f) }
    LaunchedEffect(state) {
        glow.snapTo(1f)
        when (state) {
            SkyeState.THINKING -> glow.animateTo(0.35f, infiniteRepeatable(tween(1000), RepeatMode.Reverse))
            SkyeState.NEEDS, SkyeState.DID -> {
                glow.animateTo(0.3f, tween(180))
                glow.animateTo(1f, tween(320))
            }
            else -> Unit
        }
    }
    val color = if (state == SkyeState.DID) Hud.Teal else accent
    val shape = Modifier.size(size).rotate(45f).alpha(glow.value)
    if (state == SkyeState.UNSURE) Box(modifier.then(shape).border(1.dp, color))
    else Box(modifier.then(shape).background(color))
}
