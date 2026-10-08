package com.jarvis.app.surfaces

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import com.jarvis.app.brain.LockFace

/**
 * Jarvis on the lock screen (2026-09-25: "can we also customize the lock
 * screen?"), opt-in from Settings.
 *
 * Android lets no app replace the lock screen — its clock, notifications and
 * shortcuts are the phone's. What it does let an app set is the lock screen's
 * wallpaper, so that is what this draws: today's classes with their rooms,
 * what comes next, and the week's tests, low on the screen where the phone's
 * clock is not. It is redrawn only when what it says changes (a new day, a new
 * room), never on a timer. Turning it off clears it, and the lock screen shows
 * his home wallpaper again — the picture he chose is never lost to it.
 */
object LockScreen {
    private const val PREFS = "jarvis_lock"

    private const val GROUND_TOP = 0xFF0C0907.toInt()
    private const val GROUND = 0xFF070605.toInt()
    private const val ORANGE = 0xFFFF7A1A.toInt()
    private const val ORANGE_HOT = 0xFFFFA24D.toInt()
    private const val HAIRLINE = 0xFF3A2C22.toInt()
    private const val TEXT = 0xFFF5EEE7.toInt()
    private const val MUTED = 0xFFABA197.toInt()
    private const val FAINT = 0xFF8A8076.toInt()

    /** Classes shown before "+N more"; a lock screen is a glance. */
    const val MAX_ROWS = 5

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean("on", false)

    /** On: the next tick draws it. */
    fun enable(context: Context) {
        prefs(context).edit().putBoolean("on", true).remove("key").apply()
    }

    /** Off: the lock screen goes back to showing his home wallpaper. */
    fun disable(context: Context) {
        prefs(context).edit().putBoolean("on", false).remove("key").apply()
        runCatching { WallpaperManager.getInstance(context).clear(WallpaperManager.FLAG_LOCK) }
    }

    /** Draw and set it when what it says has changed; true when a new picture went on. */
    fun refresh(context: Context, face: LockFace): Boolean {
        if (!enabled(context)) return false
        val key = face.toString().hashCode()
        if (prefs(context).getInt("key", 0) == key) return false
        val (w, h) = size(context)
        val words = runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.chakra_petch_semibold) }.getOrNull() ?: Typeface.SANS_SERIF
        val data = runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.share_tech_mono_regular) }.getOrNull() ?: Typeface.MONOSPACE
        val picture = render(face, w, h, words, data)
        runCatching { WallpaperManager.getInstance(context).setBitmap(picture, null, true, WallpaperManager.FLAG_LOCK) }.getOrElse { return false }
        prefs(context).edit().putInt("key", key).apply()
        return true
    }

    /** The screen, portrait, in real pixels (the lock screen has no bars to leave out). */
    private fun size(context: Context): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        runCatching {
            @Suppress("DEPRECATION")
            context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealMetrics(metrics)
        }
        val w = metrics.widthPixels.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val h = metrics.heightPixels.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        return minOf(w, h) to maxOf(w, h)
    }

    /**
     * The picture: the phone's own clock keeps the top; Jarvis's day sits low,
     * above the shortcuts — "JARVIS · TUE 06 OCT", today's classes (time, unit,
     * room; a test that day in the accent), what comes next, the week's tests.
     */
    fun render(face: LockFace, w: Int, h: Int, words: Typeface = Typeface.SANS_SERIF, data: Typeface = Typeface.MONOSPACE): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val u = w / 100f
        val fw = w.toFloat()
        val fh = h.toFloat()
        // The ground: warm black, a little lighter at the top where the phone's clock sits,
        // an ember of the accent low on the left where the day is written.
        c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, fh, intArrayOf(GROUND_TOP, GROUND, GROUND), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP) })
        c.drawPaint(Paint().apply { shader = RadialGradient(fw * 0.1f, fh * 0.78f, fw * 0.9f, intArrayOf(0x33FF7A1A, 0x00FF7A1A), null, Shader.TileMode.CLAMP) })
        // The HUD's dot matrix, faint.
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x14FF7A1A }
        var y = 1.3f * u
        while (y < fh) {
            var x = 1.3f * u
            while (x < fw) {
                c.drawCircle(x, y, 0.1f * u, dot)
                x += 2.6f * u
            }
            y += 2.6f * u
        }

        fun fit(text: String, p: Paint, width: Float): String {
            if (width <= 0f) return ""
            if (p.measureText(text) <= width) return text
            var cut = text
            while (cut.isNotEmpty() && p.measureText("$cut…") > width) cut = cut.dropLast(1)
            return if (cut.isBlank()) "" else cut.trimEnd() + "…"
        }

        fun paint(size: Float, color: Int, face: Typeface = data, right: Boolean = false) =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textSize = size
                typeface = face
                textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
                letterSpacing = if (face == data) 0.06f else 0f
            }

        val m = 7f * u
        val row = 8.2f * u
        val shown = face.today.take(MAX_ROWS)
        val more = face.today.size - shown.size
        // Laid out from the bottom up, so it ends just above the phone's shortcuts.
        val lines = (if (shown.isEmpty()) 1 else shown.size) + (if (more > 0) 1 else 0)
        val blockH = 6f * u + 3f * u + lines * row + (if (face.next != null) 11f * u else 0f) + face.tests.size * 6.2f * u
        var top = fh * 0.85f - blockH
        top = top.coerceAtLeast(fh * 0.42f)

        // JARVIS · TUE 06 OCT
        c.drawCircle(m + 0.8f * u, top + 2.2f * u, 0.9f * u, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ORANGE })
        val kicker = paint(3.1f * u, ORANGE)
        c.drawText("JARVIS", m + 3f * u, top + 3.3f * u, kicker)
        c.drawText("· TODAY · ${face.day}", m + 3f * u + kicker.measureText("JARVIS ") , top + 3.3f * u, paint(3.1f * u, MUTED))
        var yy = top + 6f * u
        c.drawLine(m, yy, fw - m, yy, Paint().apply {
            color = HAIRLINE
            strokeWidth = 0.25f * u
        })
        yy += 3f * u
        if (shown.isEmpty()) {
            yy += row * 0.72f
            c.drawText("No classes today.", m, yy, paint(5f * u, MUTED, words))
            yy += row * 0.28f
        }
        for (r in shown) {
            yy += row * 0.72f
            c.drawText(r.time, m, yy, paint(4.8f * u, TEXT))
            // Name and room share the line: the room gets at most two-fifths of it, the name the rest, each cut
            // with an ellipsis — never drawn over each other (2026-10-08: "Gamenights that are Kool" ran into its venue).
            val namePaint = paint(5.2f * u, if (r.test) ORANGE_HOT else TEXT, words)
            val venuePaint = paint(4.2f * u, MUTED, right = true)
            val room = (fw - m) - (m + 17f * u)
            val venue = fit(r.venue, venuePaint, room * 0.4f)
            val gap = if (venue.isEmpty()) 0f else 2.5f * u
            c.drawText(fit(r.unit, namePaint, room - venuePaint.measureText(venue) - gap), m + 17f * u, yy, namePaint)
            if (venue.isNotEmpty()) c.drawText(venue, fw - m, yy, venuePaint)
            if (r.test) c.drawCircle(m - 2.6f * u, yy - 1.6f * u, 0.8f * u, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ORANGE })
            yy += row * 0.28f
        }
        if (more > 0) {
            yy += row * 0.72f
            c.drawText("+$more more", m, yy, paint(3.6f * u, FAINT))
            yy += row * 0.28f
        }
        face.next?.let { next ->
            yy += 5f * u
            c.drawText("NEXT", m, yy, paint(2.8f * u, FAINT))
            yy += 5f * u
            c.drawText(next, m, yy, paint(3.8f * u, TEXT))
            yy += 1f * u
        }
        for (t in face.tests) {
            yy += 6.2f * u
            c.drawText("◆ $t", m, yy, paint(3.8f * u, ORANGE))
        }
        return bmp
    }
}
