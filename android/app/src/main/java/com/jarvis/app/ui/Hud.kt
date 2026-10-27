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
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ui.theme.JarvisType
import kotlin.math.cos
import kotlin.math.sin

/**
 * The redesign's parts (2026-10-14, Brian's canvas "Skye Launcher Redesign": "fewer words, one picture of the day";
 * tokens from the canvas "Skye UI Redesign", roadmap M2, 2026-10-22: "signal orange is earned"). Dark HUD, one colour per
 * page, chamfered cards, mono labels, pill buttons. Signal orange only for now, next, needs action and early starts.
 */
object Hud {
    val Ground = Color(0xFF000000)
    val Text = Color(0xFFF2EDE6)
    val Muted = Color(0xFFA89F95)
    val Faint = Color(0xFF8F867C)
    val Disabled = Color(0xFF6E655C)

    /** Hairlines: [Line] between things, [Line3] the faint rule, [Line2] a control's border. */
    val Line = Color(0xFF33241A)
    val Line2 = Color(0xFF4A321F)
    val Line3 = Color(0xFF221911)

    /** Cards sit on the surface at 92% so the frame's lines never run behind text. */
    val Card = Color(0xEB14100C)
    val Tile = Color(0xFF221911)

    /** The handle above the dock: the only hint that up opens every app (redesign v2). */
    val Handle = Color(0xFF4A3A2A)
    val Orange = Color(0xFFFF7A1A)
    /** Bad news only: [Red] for bars, [RedText] for words. */
    val Red = Color(0xFFFF5A4A)
    val RedText = Color(0xFFFF7A6E)
    val Amber = Color(0xFFFFB547)
    val Blue = Color(0xFF5AAEFF)
    val BlueLine = Color(0xFF24384A)
    val BlueCard = Color(0xFF10141A)
    val BlueAvatar = Color(0xFF18304A)
    val Teal = Color(0xFF3FD6C6)
    val TealLine = Color(0xFF1E3B38)
    val TealFill = Color(0xFF2A8C82)
    val Violet = Color(0xFFB49CFF)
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

    /** Michroma: page titles, course codes, hero numbers — never a sentence. */
    fun display(size: TextUnit, color: Color = Text, spacing: TextUnit = 0.sp) = TextStyle(fontFamily = JarvisType.Display, fontSize = size, color = color, letterSpacing = spacing)

    /** A label: JetBrains Mono, small, tracked wide (0.12–0.15 em). Labels only, never sentences. */
    fun label(size: TextUnit = 11.sp, color: Color = Faint) = TextStyle(fontFamily = JarvisType.Data, fontSize = size, color = color, letterSpacing = (size.value * 0.14f).sp)
}

/**
 * Where content may sit on the frame (the canvas brief §1): clear of the side rails and their glowing dots. The bottom is
 * the dock and the search bar, which sit below the pages already.
 */
object SafeArea {
    /** Content starts here (Brian's spec, 2026-10-27): under the tab strip, 12dp clear of its underline. Was 64dp. */
    val Top = 116.dp

    /** The tab strip's top edge and height. */
    val Strip = 60.dp
    val StripHeight = 44.dp
    val Side = 48.dp

    /** The black over the frame image, so its orange stays dimmer than any live signal. */
    const val FRAME_DIM = 0.30f

    /** How tall the fade is where a page scrolls out under the dock. */
    val Fade = 28.dp
}

/**
 * Content starts [SafeArea.Top] below the screen's top edge (never under the status bar), less [own]: the space the
 * page's own header already leaves above itself.
 */
@Composable
fun Modifier.safeTop(own: Dp = 0.dp): Modifier {
    val bar = androidx.compose.foundation.layout.WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    return this.padding(top = maxOf(SafeArea.Top - own, bar))
}

/** A page that scrolls inside the safe area fades out over its last [SafeArea.Fade] rather than being cut by the dock. */
fun Modifier.fadeBottom(height: Dp = SafeArea.Fade): Modifier =
    this
        .graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            val h = height.toPx().coerceAtMost(size.height)
            drawRect(
                androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - h, endY = size.height),
                topLeft = Offset(0f, size.height - h),
                size = androidx.compose.ui.geometry.Size(size.width, h),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
            )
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
            // The title is never the one that gives way: the note at the edge shrinks and ends in "…" instead.
            Text(title, style = Hud.display(22.sp, Hud.Text, 1.5.sp), maxLines = 1, softWrap = false)
            Spacer(Modifier.width(12.dp))
            // Two short lines rather than a clipped one (2026-10-27: "WATCH LINKED · …" hid when it last synced).
            Text(right, style = Hud.label(11.sp, tint), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
        }
        Box(Modifier.fillMaxWidth().padding(top = 14.dp).height(1.dp).background(line))
    }
}

/** A small mono heading inside a page ("LAST NIGHT", "PULSE"). */
@Composable
fun HudLabel(text: String, tint: Color = Hud.Faint, modifier: Modifier = Modifier) {
    Text(text, style = Hud.mono(11.sp, tint, 3.sp), modifier = modifier)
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

/**
 * The sky as it is (2026-10-15, Brian: "make it actually show what's happening"): a sun, a sun behind a cloud, a cloud,
 * fog, rain falling, a storm; drops under a dry sky when rain is likely later today.
 */
@Composable
internal fun WeatherGlyph(kind: String, rain: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier.size(18.dp)) {
        val w = size.width
        val stroke = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
        val sun = Hud.Amber
        val cloud = Hud.Muted
        fun drawSun(c: Offset, r: Float) {
            drawCircle(sun, r, c, style = stroke)
            for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                drawLine(sun, Offset(c.x + (r * 1.45f * cos(a)).toFloat(), c.y + (r * 1.45f * sin(a)).toFloat()), Offset(c.x + (r * 1.9f * cos(a)).toFloat(), c.y + (r * 1.9f * sin(a)).toFloat()), 1.4.dp.toPx(), StrokeCap.Round)
            }
        }
        fun drawCloud(top: Float) {
            drawCircle(cloud, w * 0.2f, Offset(w * 0.38f, top + w * 0.22f), style = stroke)
            drawCircle(cloud, w * 0.16f, Offset(w * 0.64f, top + w * 0.28f), style = stroke)
            drawLine(cloud, Offset(w * 0.18f, top + w * 0.44f), Offset(w * 0.82f, top + w * 0.44f), 1.5.dp.toPx(), StrokeCap.Round)
        }
        fun drawDrops(top: Float, tint: Color) {
            listOf(0.32f, 0.52f, 0.72f).forEach { x -> drawLine(tint, Offset(w * x, top), Offset(w * (x - 0.06f), top + w * 0.2f), 1.4.dp.toPx(), StrokeCap.Round) }
        }
        when (kind) {
            "sun", "" -> {
                drawSun(Offset(w / 2, if (rain) w * 0.36f else w / 2), w * 0.2f)
                if (rain) drawDrops(w * 0.76f, Hud.Blue)
            }
            "partly" -> {
                drawSun(Offset(w * 0.34f, w * 0.3f), w * 0.14f)
                drawCloud(w * 0.3f)
                if (rain) drawDrops(w * 0.82f, Hud.Blue)
            }
            "fog" -> listOf(0.35f, 0.55f, 0.75f).forEach { y -> drawLine(cloud, Offset(w * 0.15f, w * y), Offset(w * 0.85f, w * y), 1.5.dp.toPx(), StrokeCap.Round) }
            "rain" -> {
                drawCloud(0f)
                drawDrops(w * 0.62f, Hud.Blue)
            }
            "storm" -> {
                drawCloud(0f)
                drawLine(Hud.Amber, Offset(w * 0.55f, w * 0.55f), Offset(w * 0.42f, w * 0.75f), 1.6.dp.toPx(), StrokeCap.Round)
                drawLine(Hud.Amber, Offset(w * 0.42f, w * 0.75f), Offset(w * 0.6f, w * 0.75f), 1.6.dp.toPx(), StrokeCap.Round)
                drawLine(Hud.Amber, Offset(w * 0.6f, w * 0.75f), Offset(w * 0.48f, w * 0.97f), 1.6.dp.toPx(), StrokeCap.Round)
            }
            else -> {
                drawCloud(w * 0.12f)
                if (rain) drawDrops(w * 0.72f, Hud.Blue)
            }
        }
    }
}

