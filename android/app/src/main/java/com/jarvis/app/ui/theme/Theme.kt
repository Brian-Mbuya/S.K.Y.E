package com.jarvis.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jarvis.app.R

/**
 * The Jarvis palette, v7 (2026-09-25): techy orange.
 *
 * Brian: "theme is techy orange … Iron Man's JARVIS, Alexa, Muse." The
 * research and the principles are in `docs/design/JARVIS_INTERFACE.md`.
 *
 * One accent, and it still always means *you, now*: the lead, the ring, the
 * button that does it. Cyan (the workshop holograms, orange's complement)
 * says linked / fine; amber says watch it; red says over. Everything else is
 * warm ink on warm black — the ground is tinted toward the accent so the
 * orange sits in it rather than on it.
 *
 * Dark only, deliberately: a private assistant used at night and in lecture
 * halls.
 */
object JarvisColors {
    val Accent = Color(0xFFFF7A1A)
    val AccentHot = Color(0xFFFFA24D)
    val AccentDeep = Color(0xFFB34700)
    val OnAccent = Color(0xFF1A0C02)
    val Glow = Color(0x40FF7A1A)

    val Background = Color(0xFF070605)
    val Surface = Color(0xFF0F0C0A)
    val Surface2 = Color(0xFF16120F)
    val Surface3 = Color(0xFF1F1915)

    val Hairline = Color(0xFF3A2C22)
    val HairlineSoft = Color(0xFF2B211A)

    val Text = Color(0xFFF5EEE7)
    val TextMuted = Color(0xFFABA197)
    val TextFaint = Color(0xFF8A8076)

    val Ok = Color(0xFF35E0D0)
    val Warn = Color(0xFFFFC04D)
    val Danger = Color(0xFFFF4530)
}

/**
 * Type, v7: Chakra Petch for words — squared, technical, still readable at 13 sp
 * — and Share Tech Mono for anything measured (times, counts, telemetry). Both
 * are SIL Open Font License faces, bundled (licences under `assets/licenses`),
 * so the look does not depend on the phone's own font.
 */
object JarvisType {
    val Words: FontFamily =
        FontFamily(
            Font(R.font.chakra_petch_regular, FontWeight.Normal),
            Font(R.font.chakra_petch_medium, FontWeight.Medium),
            Font(R.font.chakra_petch_semibold, FontWeight.SemiBold),
            Font(R.font.chakra_petch_bold, FontWeight.Bold),
        )
    val Data: FontFamily = FontFamily(Font(R.font.share_tech_mono_regular, FontWeight.Normal))
}

/** Spacing and radii, in one place, so screens stop inventing their own. */
object JarvisSpacing {
    val Screen = 18.dp
    val Gap = 8.dp
    val CardPadding = 14.dp
    val SectionTop = 22.dp
}

/**
 * The crosshair brackets — drawn just inside the bounds. Kept from v6 for the
 * few places that frame a proposal.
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

/**
 * A faint dot matrix — the HUD's ground texture. The points are worked out once
 * per size and drawn in one call: a circle each, a long page is thousands of
 * draw calls a frame, and the launcher felt it.
 */
fun Modifier.dotMatrix(color: Color = Color(0x12FF7A1A), step: Dp = 14.dp, radius: Dp = 0.9.dp): Modifier =
    this.drawWithCache {
        val st = step.toPx()
        val points = ArrayList<Offset>()
        var y = st / 2
        while (y < size.height) {
            var x = st / 2
            while (x < size.width) {
                points += Offset(x, y)
                x += st
            }
            y += st
        }
        val width = radius.toPx() * 2
        onDrawBehind { drawPoints(points, PointMode.Points, color, strokeWidth = width, cap = StrokeCap.Round) }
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

/** Every Material text style in Chakra Petch, so a bare `Text` is already in the look. */
private val JarvisTypography: Typography =
    Typography().let { t ->
        fun TextStyle.words() = copy(fontFamily = JarvisType.Words)
        t.copy(
            displayLarge = t.displayLarge.words(),
            displayMedium = t.displayMedium.words(),
            displaySmall = t.displaySmall.words(),
            headlineLarge = t.headlineLarge.words(),
            headlineMedium = t.headlineMedium.words(),
            headlineSmall = t.headlineSmall.words(),
            titleLarge = t.titleLarge.words(),
            titleMedium = t.titleMedium.words(),
            titleSmall = t.titleSmall.words(),
            bodyLarge = t.bodyLarge.words(),
            bodyMedium = t.bodyMedium.words(),
            bodySmall = t.bodySmall.words(),
            labelLarge = t.labelLarge.words(),
            labelMedium = t.labelMedium.words(),
            labelSmall = t.labelSmall.words(),
        )
    }

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkScheme, typography = JarvisTypography, content = content)
}
