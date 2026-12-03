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
    // The final design's colours (2026-11-21): light white + blue, dark black + orange, as he picks.
    val Accent: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.accent
    val AccentHot: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.skye
    val AccentDeep: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.accentText
    val OnAccent: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.onAccent
    val Glow: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.tick

    val Background: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.bg
    val Surface: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.panel
    val Surface2: Color get() = if (com.jarvis.app.ui.skye.SkyePrefs.palette.dark) Color(0xFF121418) else Color.White
    val Surface3: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.sel

    val Hairline: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.edge
    val HairlineSoft: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.edge

    val Text: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.text
    val TextMuted: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.sub
    val TextFaint: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.sub

    val Ok: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.good
    val Warn: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.skyeText
    val Danger: Color get() = com.jarvis.app.ui.skye.SkyePrefs.palette.warn
}

/**
 * Type, the final design's two families (2026-11-21): Chakra Petch for everything he reads and for titles, JetBrains
 * Mono for times, labels and sums. Both SIL Open Font License, bundled (licences under `assets/licenses`).
 */
object JarvisType {
    val Words: FontFamily get() = com.jarvis.app.ui.skye.SkyeType.Chakra
    val Data: FontFamily get() = com.jarvis.app.ui.skye.SkyeType.Mono
    val Display: FontFamily get() = com.jarvis.app.ui.skye.SkyeType.Chakra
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

/** Material's colours from the look in use: its dialogs and sheets match the final design. */
private fun scheme(): androidx.compose.material3.ColorScheme =
    (if (com.jarvis.app.ui.skye.SkyePrefs.dark) darkColorScheme() else androidx.compose.material3.lightColorScheme()).copy(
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
    com.jarvis.app.ui.skye.SkyePrefs.load(androidx.compose.ui.platform.LocalContext.current)
    com.jarvis.app.ui.skye.SkyePrefs.systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    MaterialTheme(colorScheme = scheme(), typography = JarvisTypography, content = content)
}
