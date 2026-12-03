package com.jarvis.app.ui.skye

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.R

/**
 * Skye's look, from Brian's canvas "Skye Final Prototype" (2026-11-20): light is white and blue, dark is black and
 * orange. Signal orange is Skye herself in both: a card she raises, the button that does what she suggests. Three ring
 * colours, one per side page: c1 tasks, c2 money, c3 body. Every value here is the canvas's own hex.
 */
@Immutable
data class SkyePalette(
    val dark: Boolean,
    val bg: Color,
    val text: Color,
    val sub: Color,
    val edge: Color,
    val panel: Color,
    val accent: Color,
    val accentText: Color,
    val onAccent: Color,
    val skye: Color,
    val skyeText: Color,
    val onSkye: Color,
    val c1: Color,
    val c2: Color,
    val c3: Color,
    val k1: Color,
    val k2: Color,
    val k3: Color,
    val track: Color,
    val tick: Color,
    val tipEdge: Color,
    val tipBg: Color,
    val iconBg: Color,
    val iconFg: Color,
    val dotOff: Color,
    val warn: Color,
    val warnBg: Color,
    val good: Color,
    val off: Color,
    val sel: Color,
    val choice: Color,
    val sleep: Color,
    /** BODY's heart tile and line (board Body: D3164A / FF5C7A). */
    val heart: Color = Color(0xFFD3164A),
    val sleepOff: Color,
    val steps: Color,
    val stepsOff: Color,
    val bar: Color,
    // the frame
    val glow: Color,
    val grid: Color,
    val line: Color,
    val lineOp: Float,
    val accentOp: Float,
    val dotOp: Float,
    val hi: Color,
    val label: Color,
    val frameOff: Color,
)

object SkyeColors {
    val Light =
        SkyePalette(
            dark = false,
            bg = Color(0xFFEBF0F7), text = Color(0xFF0E1B2C), sub = Color(0xFF4A5A70), edge = Color(0xFFC6D2E4),
            panel = Color(0xFFFFFFFF), accent = Color(0xFF1F5EFF), accentText = Color(0xFF1747C2), onAccent = Color.White,
            skye = Color(0xFFFF6A13), skyeText = Color(0xFFA54200), onSkye = Color(0xFF0E1B2C),
            c1 = Color(0xFF1F5EFF), c2 = Color(0xFFFF6A13), c3 = Color(0xFF253B66),
            k1 = Color(0xFF1747C2), k2 = Color(0xFFA54200), k3 = Color(0xFF253B66),
            track = Color(0xFFDCE4F0), tick = Color(0x331F5EFF), tipEdge = Color(0xBFFF6A13), tipBg = Color(0xFFFFFFFF),
            iconBg = Color(0xFFE8EFFC), iconFg = Color(0xFF1747C2), dotOff = Color(0xFFC9D6EA),
            warn = Color(0xFFC62828), warnBg = Color(0xFFFDEEEE), good = Color(0xFF253B66), off = Color(0xFFE1E8F3),
            sel = Color(0xFFE4ECFF), choice = Color.White,
            sleep = Color(0xFF1F5EFF), sleepOff = Color(0xFFC7D6FF), steps = Color(0xFF253B66), stepsOff = Color(0xFFC9D1DE),
            bar = Color(0xFFB8CDF5),
            glow = Color(0x1A1F5EFF), grid = Color(0x121F5EFF), line = Color(0xFF1F5EFF), lineOp = 0.42f, accentOp = 0.7f,
            dotOp = 0.35f, hi = Color(0xFFFF6A13), label = Color(0xFF4566AD), frameOff = Color(0xFFD5E0F0),
        )
    val Dark =
        SkyePalette(
            dark = true,
            bg = Color(0xFF060709), text = Color(0xFFF2F4F7), sub = Color(0xFFA2AAB5), edge = Color(0xFF25282E),
            panel = Color(0xE60E1014), accent = Color(0xFFFF6A13), accentText = Color(0xFFFF8A3D), onAccent = Color(0xFF0B0B0D),
            skye = Color(0xFFFF6A13), skyeText = Color(0xFFFF8A3D), onSkye = Color(0xFF0B0B0D),
            c1 = Color(0xFFE9EDF2), c2 = Color(0xFFFF6A13), c3 = Color(0xFFFFB26B),
            k1 = Color(0xFFE9EDF2), k2 = Color(0xFFFF8A3D), k3 = Color(0xFFFFB26B),
            track = Color(0xFF1E2126), tick = Color(0x38FF6A13), tipEdge = Color(0xB3FF6A13), tipBg = Color(0xF01E0E05),
            iconBg = Color(0xFF121418), iconFg = Color(0xFFFF8A3D), dotOff = Color(0xFF3A3F47),
            warn = Color(0xFFFF6B6B), warnBg = Color(0xF22A0A0C), good = Color(0xFF7FE0C0), off = Color(0xFF1E2126),
            sel = Color(0xFF16191E), choice = Color(0xFF1B1F26),
            heart = Color(0xFFFF5C7A), sleep = Color(0xFFC9CFFF), sleepOff = Color(0xFF3B3F5C), steps = Color(0xFFFFB26B), stepsOff = Color(0xFF5A4130),
            bar = Color(0xFF3A3F48),
            glow = Color(0x12FF6A13), grid = Color(0x08FF6A13), line = Color(0xFFFF6A13), lineOp = 0.28f, accentOp = 0.45f,
            dotOp = 0.22f, hi = Color(0xFFFF6A13), label = Color(0xFFC9733F), frameOff = Color(0xFF2B2F36),
        )
}

/** Light, dark, or the phone's own setting (Settings › LOOK and the welcome's last step). */
enum class Look { LIGHT, DARK, AUTO }

/**
 * What he chose for the look, kept on the phone. Held in snapshot state so a change in Settings redraws every screen at
 * once, the old sheets too (they read [com.jarvis.app.ui.theme.JarvisColors], which follows this).
 */
object SkyePrefs {
    private const val PREFS = "skye_look"
    var look by mutableStateOf(Look.AUTO)
        private set

    /** 0 small, 1 default, 2 large, 3 largest. */
    var textSize by mutableStateOf(1)
        private set

    /** The phone is in dark mode; set by [SkyeTheme] each composition, read by code with no composition. */
    var systemDark by mutableStateOf(true)

    var welcomed by mutableStateOf(true)
        private set

    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // A new phone starts light; dark is one tap away in the welcome and Settings (2026-12-01).
        look = runCatching { Look.valueOf(p.getString("look", Look.LIGHT.name)!!) }.getOrDefault(Look.LIGHT)
        textSize = p.getInt("text", 1).coerceIn(0, 3)
        welcomed = p.getBoolean("welcomed", false)
        loaded = true
    }

    fun setLook(context: Context, value: Look) {
        look = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("look", value.name).apply()
    }

    fun setTextSize(context: Context, value: Int) {
        textSize = value.coerceIn(0, 3)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("text", textSize).apply()
    }

    fun setWelcomed(context: Context, value: Boolean = true) {
        welcomed = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("welcomed", value).apply()
    }

    val dark: Boolean get() = when (look) { Look.LIGHT -> false; Look.DARK -> true; Look.AUTO -> systemDark }

    val palette: SkyePalette get() = if (dark) SkyeColors.Dark else SkyeColors.Light

    val scale: Float get() = when (textSize) { 0 -> 0.9f; 2 -> 1.12f; 3 -> 1.25f; else -> 1f }
}

val LocalSkye = staticCompositionLocalOf { SkyeColors.Light }

/** The look for everything under it: the palette he chose, the fonts, the text size. */
@Composable
fun SkyeTheme(content: @Composable () -> Unit) {
    SkyePrefs.systemDark = isSystemInDarkTheme()
    val p = SkyePrefs.palette
    CompositionLocalProvider(LocalSkye provides p, content = content)
}

/** The palette in use, inside [SkyeTheme]. */
val T: SkyePalette
    @Composable get() = LocalSkye.current

object SkyeType {
    val Chakra: FontFamily =
        FontFamily(
            Font(R.font.chakra_petch_regular, FontWeight.Normal),
            Font(R.font.chakra_petch_medium, FontWeight.Medium),
            Font(R.font.chakra_petch_semibold, FontWeight.SemiBold),
            Font(R.font.chakra_petch_bold, FontWeight.Bold),
        )
    val Mono: FontFamily =
        FontFamily(
            Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
            Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
            Font(R.font.jetbrains_mono_bold, FontWeight.Bold),
        )
}

/** Chakra Petch at [size] (scaled by his text size), the canvas's words. */
fun words(size: Float, color: Color, weight: FontWeight = FontWeight.Normal, lineHeight: Float = 0f): TextStyle {
    val s = size * SkyePrefs.scale
    return TextStyle(fontFamily = SkyeType.Chakra, fontSize = s.sp, color = color, fontWeight = weight, lineHeight = if (lineHeight > 0f) (s * lineHeight).sp else TextUnit.Unspecified)
}

/** JetBrains Mono, tracked by [track] em: labels, times, sums. */
fun mono(size: Float, color: Color, track: Float = 0f, weight: FontWeight = FontWeight.Normal): TextStyle {
    val s = size * SkyePrefs.scale
    return TextStyle(fontFamily = SkyeType.Mono, fontSize = s.sp, color = color, letterSpacing = (s * track).sp, fontWeight = weight)
}

/** The canvas's cut corners: top-left and bottom-right, [cut] deep. */
fun cut(cut: Dp = 10.dp): Shape = CutShape(cut)

private class CutShape(private val cut: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val c = with(density) { cut.toPx() }.coerceAtMost(minOf(size.width, size.height) / 2f)
        val path =
            Path().apply {
                moveTo(c, 0f)
                lineTo(size.width, 0f)
                lineTo(size.width, size.height - c)
                lineTo(size.width - c, size.height)
                lineTo(0f, size.height)
                lineTo(0f, c)
                close()
            }
        return Outline.Generic(path)
    }

    override fun equals(other: Any?): Boolean = other is CutShape && other.cut == cut

    override fun hashCode(): Int = cut.hashCode()
}
