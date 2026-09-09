package com.jarvis.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * The Jarvis palette. One accent, and it always means something.
 *
 * Sampled from the coral in the Windows quick-settings panel rather than Iron
 * Man's cyan. Orange is the only saturated colour in the app, which is what
 * makes it readable as signal: if the highlight is everywhere, it highlights
 * nothing. [Glow] is reserved for state that is live right now — a running
 * block, a countdown — and nothing else.
 *
 * The canvas is warm graphite, not black. A coral accent on true black reads as
 * cheap, and a hairline border disappears against it entirely.
 *
 * Dark only, deliberately. This is a private assistant used at a desk at night
 * and on a phone in a lecture hall; a light variant would be a second design to
 * maintain and neither of those moments wants one.
 */
object JarvisColors {
    val Accent = Color(0xFFFF7A4D)
    val AccentHot = Color(0xFFFF9466)
    val AccentDeep = Color(0xFFC4552E)
    val OnAccent = Color(0xFF2A1108)
    val Glow = Color(0x57FF7A4D)

    val Background = Color(0xFF0B0A09)
    val Surface = Color(0xFF141210)
    val Surface2 = Color(0xFF1C1917)
    val Surface3 = Color(0xFF262119)

    val Hairline = Color(0x24FFA882)
    val HairlineSoft = Color(0x12FFA882)

    val Text = Color(0xFFF5EFEA)
    val TextMuted = Color(0xFFB9ADA4)
    val TextFaint = Color(0xFF7C726A)

    val Ok = Color(0xFF6FD08C)
    val Warn = Color(0xFFE8B84B)
    val Danger = Color(0xFFF0664F)
}

/** Spacing and radii, in one place, so screens stop inventing their own. */
object JarvisSpacing {
    val Screen = 20.dp
    val Gap = 8.dp
    val CardPadding = 14.dp
    val SectionTop = 26.dp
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
        outline = JarvisColors.Hairline,
        outlineVariant = JarvisColors.HairlineSoft,
        error = JarvisColors.Danger,
        onError = JarvisColors.OnAccent,
    )

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkScheme, content = content)
}
