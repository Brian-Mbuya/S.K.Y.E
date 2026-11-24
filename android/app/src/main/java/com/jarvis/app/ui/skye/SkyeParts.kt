package com.jarvis.app.ui.skye

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A panel: a 1 dp edge in [edge], the fill inside, both cut. The canvas's card. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    edge: Color = T.edge,
    fill: Color = T.panel,
    corner: Dp = 10.dp,
    left: Dp = 1.dp,
    onClick: (() -> Unit)? = null,
    /** The edge all round (a chosen tile's is 2 dp, board Body). */
    edgeWidth: Dp = 1.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = cut(corner)
    Box(
        modifier
            .clip(shape)
            .background(edge)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(start = maxOf(left, edgeWidth), top = edgeWidth, end = edgeWidth, bottom = edgeWidth),
    ) {
        Box(Modifier.matchParentSize().clip(shape).background(fill))
        Box(Modifier.fillMaxWidth(), content = content)
    }
}

/** Skye's own card: the orange edge and the warm fill. */
@Composable
fun TipPanel(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) =
    Panel(modifier, edge = T.tipEdge, fill = T.tipBg, corner = 12.dp, content = content)

/** A label in mono capitals, tracked wide. */
@Composable
fun Kicker(text: String, color: Color = T.sub, modifier: Modifier = Modifier, size: Float = 11f) {
    Text(text.uppercase(), style = mono(size, color, 0.14f), modifier = modifier, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** A small turned square: Skye's mark beside what she says. */
@Composable
fun Diamond(color: Color = T.skye, size: Dp = 6.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).rotate(45f).background(color))
}

/** Filled orange: the button that does what Skye suggests. */
@Composable
fun SkyeButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, height: Dp = 40.dp) {
    Box(
        modifier.height(height).clip(cut(8.dp)).background(T.skye).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label.uppercase(), style = words(14f, T.onSkye, FontWeight.Bold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.06f, androidx.compose.ui.unit.TextUnitType.Em)), maxLines = 1)
    }
}

/** Filled blue (orange in dark): the main button of a screen. */
@Composable
fun PrimaryButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, height: Dp = 48.dp, enabled: Boolean = true) {
    Box(
        modifier
            .height(height)
            .clip(cut(10.dp))
            .background(if (enabled) T.accent else T.off)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label.uppercase(), style = words(15f, if (enabled) T.onAccent else T.sub, FontWeight.Bold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.06f, androidx.compose.ui.unit.TextUnitType.Em)), maxLines = 1)
    }
}

/** A white (dark: graphite) choice with a hairline: one of two answers. */
@Composable
fun ChoiceButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, compact: Boolean = false) {
    // Compact: the board's small inline choices (Tasks' clash row: 13 px text, 40 px tall).
    Panel(modifier.heightIn(min = if (compact) 40.dp else 44.dp), edge = if (selected) T.accent else T.edge, fill = if (selected) T.sel else T.choice, corner = 8.dp, onClick = onClick) {
        Text(label, style = words(if (compact) 13f else 14f, T.text), modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 10.dp, vertical = if (compact) 4.dp else 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** An underlined word that does something small: Undo, Why, Hide. */
@Composable
fun LinkText(label: String, onClick: () -> Unit, color: Color = T.accentText, modifier: Modifier = Modifier, size: Float = 13f) {
    Text(
        label,
        style = words(size, color, FontWeight.SemiBold).copy(textDecoration = TextDecoration.Underline),
        modifier = modifier.heightIn(min = 32.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
    )
}

/** Plain bold words that act: "Not now". */
@Composable
fun QuietButton(label: String, onClick: () -> Unit, color: Color = T.skyeText, modifier: Modifier = Modifier) {
    Box(modifier.heightIn(min = 42.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(label, style = words(14f, color, FontWeight.SemiBold), maxLines = 1)
    }
}

/** Two (or more) side by side, the chosen one filled: TODAY | WEEK. */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Panel(modifier, corner = 10.dp) {
        Row(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, o ->
                val on = i == selected
                Box(
                    Modifier.weight(1f).height(40.dp).background(if (on) T.accent else T.panel).clickable(role = Role.Tab) { onSelect(i) }.semantics { contentDescription = o },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(o.uppercase(), style = mono(11.5f, if (on) T.onAccent else T.sub, 0.07f), maxLines = 1)
                }
            }
        }
    }
}

/** A square icon in its tinted box, cut: the settings and close buttons. */
@Composable
fun IconBox(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 44.dp, iconSize: Dp = 20.dp) {
    Box(
        modifier.size(size).clip(cut(9.dp)).background(T.iconBg).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Image(icon, contentDescription = null, modifier = Modifier.size(iconSize), colorFilter = ColorFilter.tint(T.iconFg))
    }
}

/** A switch row: words on the left, the canvas's square track on the right. */
@Composable
fun ToggleRow(label: String, sub: String, on: Boolean, onToggle: () -> Unit, last: Boolean = false) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(role = Role.Switch, onClick = onToggle).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = words(15f, T.text, FontWeight.SemiBold))
                if (sub.isNotBlank()) Text(sub, style = words(12f, T.sub, lineHeight = 1.35f))
            }
            Switch(on)
        }
        if (!last) Box(Modifier.fillMaxWidth().height(1.dp).background(T.edge))
    }
}

@Composable
fun Switch(on: Boolean) {
    Box(Modifier.width(44.dp).height(24.dp).clip(cut(5.dp)).background(if (on) T.accent else T.off).padding(3.dp), contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(Modifier.size(18.dp).clip(cut(4.dp)).background(if (on) androidx.compose.ui.graphics.Color.White else T.sub))
    }
}

/** A thin rule between rows. */
@Composable
fun Hairline(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(T.edge))

/** The canvas's stroke icons, from their SVG paths (24 × 24). */
object SkyeIcons {
    private fun icon(name: String, d: String, stroke: Float = 1.8f): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(PathParser().parsePathString(d).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = stroke, strokeLineCap = StrokeCap.Square, strokeLineJoin = StrokeJoin.Miter, fill = null)
            .build()

    val Sliders = icon("sliders", "M4 7h10M18 7h2M4 17h4M12 17h8M14 5h4v4h-4zM8 15h4v4H8z")
    val Arrow = icon("arrow", "M5 12h13M13 6l6 6-6 6", 2.2f)
    val Close = icon("close", "M6 6l12 12M18 6L6 18", 2f)
    val Down = icon("down", "M6 9l6 6 6-6", 2f)
    val Back = icon("back", "M15 5l-7 7 7 7", 2f)
    val Search = icon("search", "M4 11a7 7 0 1 0 14 0a7 7 0 1 0-14 0M20 20l-4-4", 2f)
    val Lock = icon("lock", "M5 11h14v10H5zM8 11V7h8v4", 2f)
    val Camera = icon("camera", "M4 8h4l2-3h4l2 3h4v11H4zM9 13a3 3 0 1 0 6 0a3 3 0 1 0-6 0")
    val Check = icon("check", "M5 12l5 5 9-10", 2.4f)
    val Phone = icon("phone", "M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4h-2A16 16 0 0 1 3 6V4z")
    val Messages = icon("messages", "M4 5h16v11H9l-5 4z")
    val Browser = icon("browser", "M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0-17 0M3.5 12h17M12 3.5c3 3.5 3 13.5 0 17M12 3.5c-3 3.5-3 13.5 0 17")
    val Files = icon("files", "M3 6h7l2 2h9v11H3z")
    val Plus = icon("plus", "M12 5v14M5 12h14", 2f)
}

/** Sections of a column, spaced as the canvas spaces them. */
@Composable
fun Gap(h: Dp) = Box(Modifier.height(h))
