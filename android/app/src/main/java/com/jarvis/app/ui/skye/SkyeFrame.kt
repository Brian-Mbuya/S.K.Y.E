package com.jarvis.app.ui.skye

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp

/**
 * The shared background of every page (canvas "Frame · shared background"): the grid, the glow from the top, the cut
 * outline with its side notches, the corner brackets and the side rails, the pulsing bar at the top. The side labels
 * (BODY ‹ / › TASKS) are the swipe's names and, tapped, go there. The ticks at the bottom say which of the four pages
 * this is. Drawn on the canvas's 390 × 844 grid, stretched to the phone.
 */
@Composable
fun SkyeFrame(
    left: String? = null,
    right: String? = null,
    page: Int = -1,
    onLeft: (() -> Unit)? = null,
    onRight: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val t = T
    val measurer = rememberTextMeasurer()
    val pulse by rememberInfiniteTransition(label = "frame").animateFloat(1f, 0.45f, infiniteRepeatable(tween(1500), RepeatMode.Reverse), label = "bar")
    val labelStyle = mono(10f, t.label, 0.2f, androidx.compose.ui.text.font.FontWeight.Medium)
    BoxWithConstraints(modifier.fillMaxSize().background(t.bg)) {
        val w = maxWidth
        val h = maxHeight
        Canvas(Modifier.fillMaxSize()) {
            val sx = size.width / 390f
            val sy = size.height / 844f
            fun p(x: Float, y: Float) = Offset(x * sx, y * sy)
            fun path(vararg pts: Pair<Float, Float>, close: Boolean = false) =
                Path().apply {
                    pts.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * sx, y * sy) else lineTo(x * sx, y * sy) }
                    if (close) close()
                }
            // grid
            val step = 32f * sx
            var gx = 0f
            while (gx < size.width) {
                drawLine(t.grid, Offset(gx, 0f), Offset(gx, size.height), 1f)
                gx += step
            }
            var gy = 0f
            while (gy < size.height) {
                drawLine(t.grid, Offset(0f, gy), Offset(size.width, gy), 1f)
                gy += step
            }
            // the glow from the top
            drawRect(Brush.radialGradient(listOf(t.glow, t.glow.copy(alpha = 0f)), center = Offset(size.width / 2f, 0f), radius = size.width * 0.9f), size = Size(size.width, 420f * sy))
            val hair = Stroke(width = 1.dp.toPx())
            // the outline
            drawPath(
                path(14f to 64f, 14f to 38f, 38f to 14f, 138f to 14f, 148f to 24f, 242f to 24f, 252f to 14f, 352f to 14f, 376f to 38f, 376f to 356f, 360f to 372f, 360f to 472f, 376f to 488f, 376f to 806f, 352f to 830f, 252f to 830f, 242f to 820f, 148f to 820f, 138f to 830f, 38f to 830f, 14f to 806f, 14f to 488f, 30f to 472f, 30f to 372f, 14f to 356f, close = true),
                t.line.copy(alpha = t.lineOp),
                style = hair,
            )
            // corner brackets
            val acc = t.line.copy(alpha = t.accentOp)
            drawPath(path(22f to 96f, 22f to 44f, 44f to 22f, 104f to 22f), acc, style = hair)
            drawPath(path(368f to 96f, 368f to 44f, 346f to 22f, 286f to 22f), acc, style = hair)
            drawPath(path(22f to 748f, 22f to 800f, 44f to 822f, 104f to 822f), acc, style = hair)
            drawPath(path(368f to 748f, 368f to 800f, 346f to 822f, 286f to 822f), acc, style = hair)
            // rails and notch dots
            for ((x, y) in listOf(6f to 210f, 6f to 606f, 382f to 210f, 382f to 606f)) drawRect(acc, p(x, y), Size(2f * sx, 36f * sy))
            for ((x, y) in listOf(30f to 372f, 30f to 472f, 360f to 372f, 360f to 472f)) drawCircle(acc, 2.dp.toPx(), p(x, y))
            // dot patches
            dots(t.line.copy(alpha = t.dotOp), p(306f, 46f), Size(44f * sx, 34f * sy), 12f * sx)
            dots(t.line.copy(alpha = t.dotOp), p(40f, 748f), Size(44f * sx, 34f * sy), 12f * sx)
            // the bar at the top, breathing; the one at the bottom, and the chevron that says "up"
            drawRect(t.hi.copy(alpha = pulse), p(175f, 7f), Size(40f * sx, 3f * sy))
            drawRect(t.hi, p(175f, 834f), Size(40f * sx, 3f * sy))
            drawPath(path(188f to 829f, 195f to 825f, 202f to 829f), t.label, style = Stroke(1.5.dp.toPx()))
            // the side chevrons and their names
            val chev = Stroke(1.5.dp.toPx())
            if (left != null) {
                drawPath(path(21f to 386f, 14f to 392f, 21f to 398f), t.label, style = chev)
                val m = measurer.measure(left, labelStyle)
                rotate(-90f, p(16f, 440f)) { drawText(m, topLeft = p(16f, 440f) - Offset(m.size.width / 2f, m.size.height / 2f)) }
            }
            if (right != null) {
                drawPath(path(369f to 386f, 376f to 392f, 369f to 398f), t.label, style = chev)
                val m = measurer.measure(right, labelStyle)
                rotate(90f, p(374f, 440f)) { drawText(m, topLeft = p(374f, 440f) - Offset(m.size.width / 2f, m.size.height / 2f)) }
            }
            // which page
            if (page >= 0) {
                for (k in 0..3) drawRect(if (k == page) t.hi else t.frameOff, p(161f + k * 18f, 806f), Size(12f * sx, 2f * sy))
            }
        }
        // The side names are doors too: a tap there is the swipe.
        if (left != null && onLeft != null) {
            Box(Modifier.offset(0.dp, h * (356f / 844f)).size(w * (44f / 390f), h * (132f / 844f)).clickable(role = Role.Button, onClick = onLeft).semantics { contentDescription = "Go to ${left.lowercase()}" })
        }
        if (right != null && onRight != null) {
            Box(Modifier.offset(w - w * (44f / 390f), h * (356f / 844f)).size(w * (44f / 390f), h * (132f / 844f)).clickable(role = Role.Button, onClick = onRight).semantics { contentDescription = "Go to ${right.lowercase()}" })
        }
    }
}

private fun DrawScope.dots(color: androidx.compose.ui.graphics.Color, at: Offset, area: Size, step: Float) {
    translate(at.x, at.y) {
        var y = 2f
        while (y < area.height) {
            var x = 2f
            while (x < area.width) {
                drawCircle(color, 1.dp.toPx(), Offset(x, y))
                x += step
            }
            y += step
        }
    }
}

/** The frame's side names as doors (a tap is the swipe), drawn above the pages so the pages cannot take the tap. */
@Composable
fun SkyeDoors(left: String?, right: String?, onLeft: () -> Unit, onRight: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        if (left != null) {
            Box(Modifier.offset(0.dp, h * (356f / 844f)).size(w * (36f / 390f), h * (132f / 844f)).clickable(role = Role.Button, onClick = onLeft).semantics { contentDescription = "Go to ${left.lowercase()}" })
        }
        if (right != null) {
            Box(Modifier.offset(w - w * (36f / 390f), h * (356f / 844f)).size(w * (36f / 390f), h * (132f / 844f)).clickable(role = Role.Button, onClick = onRight).semantics { contentDescription = "Go to ${right.lowercase()}" })
        }
    }
}
