package com.jarvis.app.watch

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.FileProvider
import com.jarvis.app.brain.FaceModel
import com.jarvis.app.brain.WatchFace
import java.io.File

/**
 * Paints a [FaceModel] as the Watch 5 Max's 240 × 296 custom background (§17
 * step 1), in the instrument look of `scripts/watch/make_jarvis_face.py`:
 * graphite, hairlines, coral only for the frame's brackets, the live dot and the
 * leave time. The middle band stays clear — the watch draws its clock there.
 *
 * Getting it onto the wrist today is one share: oraimo health → Watch faces →
 * Custom → this image. Jarvis pushing it on its own waits on JieLi RCSP
 * (docs/JARVIS_ON_WATCH.md), which is not in this build.
 */
object WatchFaceRenderer {
    // The v7 palette (techy orange): the same tokens as the phone's theme.
    private const val GRAPHITE = 0xFF070605.toInt()
    private const val CORAL = 0xFFFF7A1A.toInt()
    private const val HAIRLINE = 0xFF3A2C22.toInt()
    private const val TEXT = 0xFFF5EEE7.toInt()
    private const val MUTED = 0xFF8A8076.toInt()

    @Volatile private var lastSaved: FaceModel? = null

    /** [words] and [data] are the phone's faces (Chakra Petch, Share Tech Mono); the platform's stand in without them. */
    fun render(m: FaceModel, words: Typeface = Typeface.SANS_SERIF, data: Typeface = Typeface.MONOSPACE): Bitmap {
        val w = WatchFace.WIDTH.toFloat()
        val h = WatchFace.HEIGHT.toFloat()
        val bmp = Bitmap.createBitmap(WatchFace.WIDTH, WatchFace.HEIGHT, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(GRAPHITE)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        // The frame: a hairline box, coral brackets at the corners.
        val inset = 10f
        line.color = HAIRLINE
        line.strokeWidth = 1f
        c.drawRoundRect(RectF(inset, inset, w - inset, h - inset), 10f, 10f, line)
        line.color = CORAL
        line.strokeWidth = 2f
        val arm = 18f
        for ((x, y, dx, dy) in listOf(Quad(inset, inset, 1f, 1f), Quad(w - inset, inset, -1f, 1f), Quad(inset, h - inset, 1f, -1f), Quad(w - inset, h - inset, -1f, -1f))) {
            c.drawLine(x, y, x + dx * arm, y, line)
            c.drawLine(x, y, x, y + dy * arm, line)
        }
        val mono = data
        fun text(s: String, x: Float, y: Float, size: Float, color: Int, face: Typeface = mono, bold: Boolean = false, right: Boolean = false) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textSize = size
                typeface = Typeface.create(face, if (bold) Typeface.BOLD else Typeface.NORMAL)
                textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
                letterSpacing = if (face == mono) 0.08f else 0f
            }
            c.drawText(s, x, y, p)
        }
        // The kicker, with the live dot.
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (m.alert) CORAL else MUTED }
        c.drawCircle(26f, 33f, 3.5f, dot)
        text(m.kicker, 36f, 37f, 11f, MUTED)
        text(m.status, w - 22f, 56f, 10f, if (m.alert) CORAL else MUTED, right = true)
        // What is next — above the clock band.
        text(m.nextTitle, 22f, 80f, 18f, TEXT, words, bold = true)
        text(m.nextDetail, 22f, 98f, 11f, MUTED, data)
        m.leave?.let { text(it, 22f, 206f, 14f, CORAL, bold = true) }
        // The day arc along the foot: how much of the waking day has gone.
        line.color = HAIRLINE
        line.strokeWidth = 3f
        c.drawLine(22f, 236f, w - 22f, 236f, line)
        line.color = CORAL
        c.drawLine(22f, 236f, 22f + (w - 44f) * m.dayProgress.toFloat(), 236f, line)
        if (m.footer.isNotBlank()) text(m.footer, 22f, 260f, 10f, MUTED)
        return bmp
    }

    /** Where the face is kept: the app's cache, shared through the FileProvider. */
    fun file(context: Context): File = File(File(context.cacheDir, "watch").apply { mkdirs() }, "jarvis_face.png")

    /** Redraw the face if what it says has changed; true when a new image was written. */
    fun refresh(context: Context, m: FaceModel): Boolean {
        if (m == lastSaved && file(context).exists()) return false
        val f = file(context)
        val words = runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.chakra_petch_bold) }.getOrNull() ?: Typeface.SANS_SERIF
        val data = runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.share_tech_mono_regular) }.getOrNull() ?: Typeface.MONOSPACE
        runCatching { f.outputStream().use { render(m, words, data).compress(Bitmap.CompressFormat.PNG, 100, it) } }.getOrElse { return false }
        lastSaved = m
        return true
    }

    /** "Share" the face — pick oraimo health, then Watch faces → Custom. */
    fun shareIntent(context: Context): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file(context))
        return Intent(Intent.ACTION_SEND)
            .setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .let { Intent.createChooser(it, "Jarvis watch face").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    }

    private data class Quad(val x: Float, val y: Float, val dx: Float, val dy: Float)
}
