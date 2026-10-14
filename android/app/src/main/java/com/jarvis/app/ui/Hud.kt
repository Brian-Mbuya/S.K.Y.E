package com.jarvis.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ui.theme.JarvisType

/**
 * The redesign's parts (2026-10-14, Brian's canvas "Skye Launcher Redesign": "fewer words, one picture of the day").
 * Dark HUD, one colour per page, chamfered cards, mono labels, pill buttons. The colours are the canvas's own.
 */
object Hud {
    val Ground = Color(0xFF0A0908)
    val Text = Color(0xFFF3EEE7)
    val Muted = Color(0xFFA39A90)
    val Faint = Color(0xFF8E857B)
    val Line = Color(0xFF2B241D)
    val Line2 = Color(0xFF3A2E22)
    val Line3 = Color(0xFF1E1915)
    val Card = Color(0xFF14110E)
    val Tile = Color(0xFF1E1915)
    val Orange = Color(0xFFFF7A1A)
    val Red = Color(0xFFFF5A47)
    val Amber = Color(0xFFFFB547)
    val Pink = Color(0xFFFF6F8A)
    val Blue = Color(0xFF5AAEFF)
    val BlueLine = Color(0xFF24384A)
    val BlueCard = Color(0xFF10141A)
    val BlueAvatar = Color(0xFF18304A)
    val Teal = Color(0xFF3FD6C8)
    val TealLine = Color(0xFF1E3B38)
    val TealFill = Color(0xFF1A4A45)
    val Violet = Color(0xFFB794FF)
    val VioletLine = Color(0xFF33294A)
    val RedLine = Color(0xFF6A2A22)
    val RedCard = Color(0xFF170F0D)

    /** The canvas's cut corners: top-left and bottom-right. */
    fun chamfer(cut: Dp = 12.dp): androidx.compose.ui.graphics.Shape =
        object : androidx.compose.ui.graphics.Shape {
            override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density): androidx.compose.ui.graphics.Outline {
                val c = with(density) { cut.toPx() }
                val path =
                    androidx.compose.ui.graphics.Path().apply {
                        moveTo(c, 0f)
                        lineTo(size.width, 0f)
                        lineTo(size.width, size.height - c)
                        lineTo(size.width - c, size.height)
                        lineTo(0f, size.height)
                        lineTo(0f, c)
                        close()
                    }
                return androidx.compose.ui.graphics.Outline.Generic(path)
            }
        }

    fun mono(size: TextUnit, color: Color = Faint, spacing: TextUnit = 0.sp) = TextStyle(fontFamily = JarvisType.Data, fontSize = size, color = color, letterSpacing = spacing)

    fun words(size: TextUnit, color: Color = Text, weight: FontWeight = FontWeight.Normal) = TextStyle(fontFamily = JarvisType.Words, fontSize = size, color = color, fontWeight = weight)
}

/** A chamfered card: a 1-px edge in [edge], filled with [fill]. */
@Composable
fun HudCard(edge: Color, fill: Color, modifier: Modifier = Modifier, padding: Dp = 14.dp, content: @Composable () -> Unit) {
    val shape = Hud.chamfer()
    Box(modifier.fillMaxWidth().clip(shape).background(edge).padding(1.dp)) {
        Box(Modifier.fillMaxWidth().clip(shape).background(fill).padding(padding)) { content() }
    }
}

/** The canvas's buttons: a round pill, outlined in [tint], or filled. At least 40 dp tall. */
@Composable
fun HudPill(text: String, tint: Color, filled: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(20.dp))
            .then(if (filled) Modifier.background(tint) else Modifier.border(1.dp, tint, RoundedCornerShape(20.dp)))
            .clickable { onClick() }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Hud.words(13.sp, if (filled) Hud.Ground else tint, FontWeight.SemiBold), maxLines = 1)
    }
}

/** A page's title: the diamond in its colour, the name spaced wide, a mono note at the edge, then its line. */
@Composable
fun HudTitle(title: String, tint: Color, line: Color, right: String = "") {
    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(11.dp).rotate(45f).background(tint))
            Spacer(Modifier.width(14.dp))
            Text(title, style = Hud.words(28.sp, Hud.Text, FontWeight.SemiBold).copy(letterSpacing = 6.sp), modifier = Modifier.weight(1f))
            if (right.isNotBlank()) Text(right, style = Hud.mono(11.sp, tint, 2.sp), maxLines = 1)
        }
        Box(Modifier.fillMaxWidth().padding(top = 14.dp).height(1.dp).background(line))
    }
}

/** A small mono heading inside a page ("LAST NIGHT", "PULSE"). */
@Composable
fun HudLabel(text: String, tint: Color = Hud.Faint, modifier: Modifier = Modifier) {
    Text(text, style = Hud.mono(11.sp, tint, 3.sp), modifier = modifier)
}

/** The row of page names at the bottom of every page: the one he is on underlined in its colour. */
@Composable
fun HudTabs(current: Int, inbox: Int, onPage: (Int) -> Unit, modifier: Modifier = Modifier) {
    val tabs = listOf("INBOX" to Hud.Blue, "BODY" to Hud.Teal, "HOME" to Hud.Text, "TODAY" to Hud.Orange, "WEEK" to Hud.Violet)
    Row(modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        tabs.forEachIndexed { i, (name, tint) ->
            val on = i == current
            Column(Modifier.clickable { onPage(i) }.padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.padding(top = 14.dp, bottom = 8.dp)) {
                    Text(name, style = Hud.mono(11.sp, if (on) tint else Hud.Faint, 2.sp))
                    if (i == 0 && inbox > 0) Text(" $inbox", style = Hud.mono(11.sp, Hud.Blue, 2.sp))
                }
                Box(Modifier.width(36.dp).height(2.dp).background(if (on) tint else Color.Transparent))
            }
        }
    }
}

/** A bar on a time line: [from]..[to] (minutes along [span]) filled in [fill] with an edge in [edge], ticks under it. */
@Composable
fun HudSpan(span: Int, from: Int, to: Int, fill: Color, edge: Color, ticks: List<Pair<Int, String>>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(22.dp).padding(top = 8.dp)) {
            val w = size.width
            val h = 14.dp.toPx()
            drawRect(Hud.Card, Offset(0f, 0f), androidx.compose.ui.geometry.Size(w, h))
            drawRect(Hud.Line, Offset(0f, 0f), androidx.compose.ui.geometry.Size(w, h), style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
            val a = (from.coerceIn(0, span) / span.toFloat()) * w
            val b = (to.coerceIn(0, span) / span.toFloat()) * w
            if (b > a) {
                drawRect(fill, Offset(a, 0f), androidx.compose.ui.geometry.Size(b - a, h))
                drawRect(edge, Offset(a, 0f), androidx.compose.ui.geometry.Size(b - a, h), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f))
            }
        }
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(16.dp)) {
            val w = maxWidth
            ticks.forEach { (at, label) ->
                val f = (at / span.toFloat()).coerceIn(0f, 1f)
                // The last label ends at the edge; the others start at their mark.
                val x = if (f >= 0.99f) w - (label.length * 6).dp else w * f
                Text(label, style = Hud.mono(10.sp), modifier = Modifier.padding(start = x.coerceAtLeast(0.dp)), maxLines = 1, overflow = TextOverflow.Clip)
            }
        }
    }
}

/** A row's trailing tag: "AT HILLSIDE", "LEAVE 12:45" (filled), "CLASH". */
@Composable
fun HudTag(text: String, tint: Color, filled: Boolean = false) {
    Text(
        text,
        style = Hud.mono(10.sp, if (filled) Hud.Ground else tint, 1.sp),
        modifier = Modifier.then(if (filled) Modifier.background(tint) else Modifier.border(1.dp, tint.copy(alpha = 0.5f))).padding(horizontal = 8.dp, vertical = 4.dp),
        maxLines = 1,
    )
}

/** A thin rule between a page's sections. */
@Composable
fun HudRule(color: Color = Hud.Line3, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(color))
}

/** A round initial for a person. */
@Composable
fun HudAvatar(name: String, tint: Color, fill: Color) {
    Box(Modifier.size(36.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
        val c = name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.let { if (it.isDigit()) '#' else it } ?: '#'
        Text(c.toString(), style = Hud.words(15.sp, tint, FontWeight.SemiBold))
    }
}
