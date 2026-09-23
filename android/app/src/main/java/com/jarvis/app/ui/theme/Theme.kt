package com.jarvis.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The Jarvis palette, v6 (2026-09-23): "a new futuristic techy minimal look …
 * like an extension of the apps' UI".
 *
 * Taken from the phone it lives on. His wallpaper is near-black with red-pink
 * crosshairs and a dot matrix; so is Jarvis now — one signal colour, the same
 * crosshair as the only ornament, and the phone's own typeface for words (so
 * Jarvis reads like part of the phone, not an app dropped onto it). Monospace
 * is for what is measured: times, counts, telemetry.
 *
 * One accent, and it always means *you, now*: the live thing, the next thing,
 * the button that does it. Mint says linked/good, amber says watch it, the
 * orange-red says over. Everything else is ink on black.
 *
 * Dark only, deliberately: a private assistant used at night and in lecture
 * halls; a light variant would be a second design nobody asked for.
 */
object JarvisColors {
    val Accent = Color(0xFFFF2E63)
    val AccentHot = Color(0xFFFF5C87)
    val AccentDeep = Color(0xFFB0173F)
    val OnAccent = Color(0xFF16040A)
    val Glow = Color(0x40FF2E63)

    val Background = Color(0xFF060609)
    val Surface = Color(0xFF0C0C11)
    val Surface2 = Color(0xFF121218)
    val Surface3 = Color(0xFF1B1B23)

    val Hairline = Color(0x2EFFFFFF)
    val HairlineSoft = Color(0x14FFFFFF)

    val Text = Color(0xFFF1F1F4)
    val TextMuted = Color(0xFFA3A3B0)
    val TextFaint = Color(0xFF6E6E7C)

    val Ok = Color(0xFF3EE0A0)
    val Warn = Color(0xFFFFC04D)
    val Danger = Color(0xFFFF6A3D)
}

/** Type: the phone's own face for words; mono for what is measured. */
object JarvisType {
    val Words: FontFamily = FontFamily.Default
    val Data: FontFamily = FontFamily.Monospace
}

/** Spacing and radii, in one place, so screens stop inventing their own. */
object JarvisSpacing {
    val Screen = 18.dp
    val Gap = 8.dp
    val CardPadding = 14.dp
    val SectionTop = 22.dp
}

/**
 * The crosshair brackets — the one ornament, drawn just inside the bounds.
 * The same mark his wallpaper is made of.
 */
fun Modifier.brackets(color: Color, len: Dp = 12.dp, stroke: Dp = 1.2.dp): Modifier =
    this.drawBehind {
        val l = len.toPx()
        val s = stroke.toPx()
        val w = size.width
        val h = size.height
        val i = s / 2
        drawLine(color, Offset(i, i), Offset(l, i), s)
        drawLine(color, Offset(i, i), Offset(i, l), s)
        drawLine(color, Offset(w - i, i), Offset(w - l, i), s)
        drawLine(color, Offset(w - i, i), Offset(w - i, l), s)
        drawLine(color, Offset(i, h - i), Offset(l, h - i), s)
        drawLine(color, Offset(i, h - i), Offset(i, h - l), s)
        drawLine(color, Offset(w - i, h - i), Offset(w - l, h - i), s)
        drawLine(color, Offset(w - i, h - i), Offset(w - i, h - l), s)
    }

/** A faint dot matrix, for the one panel that is "live" — texture, not decoration. */
fun Modifier.dotMatrix(color: Color = Color(0x10FFFFFF), step: Dp = 10.dp, radius: Dp = 0.9.dp): Modifier =
    this.drawBehind {
        val st = step.toPx()
        val r = radius.toPx()
        var y = st / 2
        while (y < size.height) {
            var x = st / 2
            while (x < size.width) {
                drawCircle(color, r, Offset(x, y))
                x += st
            }
            y += st
        }
    }

/** A dashed hairline — for what might happen (a proposal), not what will. */
fun Modifier.dashedTop(color: Color): Modifier =
    this.drawBehind {
        drawLine(color, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
    }

private val DarkScheme =
    darkColorScheme(
        primary = JarvisColors.Accent,
        onPrimary = JarvisColors.OnAccent,
        primaryContainer = JarvisColors.AccentDeep,
        onPrimaryContainer = JarvisColors.Text,
        secondary = JarvisColors.TextMuted,
        onSecondary = JarvisColors.Background,
        secondaryContainer = JarvisColors.Surface2,
        onSecondaryContainer = JarvisColors.Text,
        tertiary = JarvisColors.AccentHot,
        onTertiary = JarvisColors.OnAccent,
        tertiaryContainer = JarvisColors.Surface3,
        onTertiaryContainer = JarvisColors.Text,
        background = JarvisColors.Background,
        onBackground = JarvisColors.Text,
        surface = JarvisColors.Surface,
        onSurface = JarvisColors.Text,
        surfaceVariant = JarvisColors.Surface2,
        onSurfaceVariant = JarvisColors.TextMuted,
        surfaceContainer = JarvisColors.Surface2,
        surfaceContainerHigh = JarvisColors.Surface3,
        surfaceContainerHighest = JarvisColors.Surface3,
        surfaceContainerLow = JarvisColors.Surface,
        outline = JarvisColors.Hairline,
        outlineVariant = JarvisColors.HairlineSoft,
        error = JarvisColors.Danger,
        onError = JarvisColors.OnAccent,
    )

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkScheme, content = content)
}
