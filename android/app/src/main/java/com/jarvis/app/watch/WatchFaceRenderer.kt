package com.jarvis.app.watch

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import com.jarvis.app.brain.ClockCorner
import com.jarvis.app.brain.FaceModel
import com.jarvis.app.brain.FaceRow
import com.jarvis.app.brain.WatchFace
import com.jarvis.app.notifications.NotificationChannels
import java.io.File

/**
 * Paints a [FaceModel] as the Watch 5 Max's 240 × 296 custom background (v2,
 * 2026-09-25), in the phone's techy orange: a warm-black ground, a hairline
 * frame with orange brackets, the data face for what is measured.
 *
 * oraimo's custom dial draws its own clock over the picture, top right or
 * bottom right — so that corner stays empty, and "JARVIS · WEEK OF 05 OCT"
 * sits beside it. The week's classes take the rest, one line each, sized down
 * until every one fits (never cut off); the week's tests are marked, and said
 * again at the foot.
 *
 * Jarvis sends it over the link itself (2026-09-29, the protocol oraimo uses, proven
 * from the Dell against his watch): [push] on the button, [pushIfDue] when a new week
 * or room redraws it. oraimo health → Watch faces → Custom → this picture stays the
 * fallback when the watch is not linked.
 */
object WatchFaceRenderer {
    // The v7 palette (techy orange): the same tokens as the phone's theme.
    private const val GROUND = 0xFF070605.toInt()
    private const val ORANGE = 0xFFFF7A1A.toInt()
    private const val ORANGE_HOT = 0xFFFFA24D.toInt()
    private const val HAIRLINE = 0xFF3A2C22.toInt()
    private const val TEXT = 0xFFF5EEE7.toInt()
    private const val MUTED = 0xFFABA197.toInt()
    private const val FAINT = 0xFF8A8076.toInt()

    private const val PREFS = "jarvis_face"

    /** The corner oraimo's clock takes: this much of the width, this much of the height. */
    const val CLOCK_W = 124f
    const val CLOCK_H = 112f

    private const val MARGIN = 22f

    /** Largest to smallest: the first size at which every class fits is the one used. */
    private val SIZES = listOf(14f, 13f, 12f, 11f)

    /** [words] and [data] are the phone's faces (Chakra Petch, Share Tech Mono); the platform's stand in without them. */
    fun render(m: FaceModel, words: Typeface = Typeface.SANS_SERIF, data: Typeface = Typeface.MONOSPACE): Bitmap {
        val w = WatchFace.WIDTH.toFloat()
        val h = WatchFace.HEIGHT.toFloat()
        val bmp = Bitmap.createBitmap(WatchFace.WIDTH, WatchFace.HEIGHT, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(GROUND)
        frame(c, w, h)

        fun paint(size: Float, color: Int, face: Typeface = data, bold: Boolean = false, right: Boolean = false) =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textSize = size
                typeface = Typeface.create(face, if (bold) Typeface.BOLD else Typeface.NORMAL)
                textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
                letterSpacing = if (face == data) 0.06f else 0f
            }

        // Beside the clock: who, and which week (so a face from last week says so).
        val top = m.corner == ClockCorner.TOP_RIGHT
        val band = if (top) 0f else h - CLOCK_H
        c.drawCircle(MARGIN + 3f, band + 33f, 3.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ORANGE })
        c.drawText("JARVIS", MARGIN + 12f, band + 37f, paint(11f, MUTED))
        c.drawText("WEEK OF", MARGIN, band + 60f, paint(10f, FAINT))
        c.drawText(m.week.removePrefix("WEEK OF ").trim(), MARGIN, band + 83f, paint(19f, TEXT, words, bold = true))

        // The week: everything but the clock's band, full width.
        val area = if (top) RectF(MARGIN, CLOCK_H + 10f, w - MARGIN, h - MARGIN) else RectF(MARGIN, MARGIN, w - MARGIN, h - CLOCK_H - 8f)
        val tests = m.tests.take(MAX_TESTS)
        val fit = fit(m.rows, tests.size, area, data)
        val size = fit.size
        val line = size * LINE
        val cw = paint(size, TEXT).measureText("0")
        val unitCols = (m.rows.maxOfOrNull { it.unit.length } ?: 3).coerceAtLeast(3)
        val timeX = area.left + 4 * cw
        val unitX = area.left + 10 * cw
        val venueX = unitX + (unitCols + 1) * cw
        val venueCols = ((area.right - venueX) / cw).toInt().coerceAtLeast(0)
        var y = area.top + size
        if (fit.rows.isEmpty()) {
            c.drawText("NO CLASSES THIS WEEK", area.left, y, paint(12f, MUTED))
        }
        val hair = Paint().apply {
            color = HAIRLINE
            strokeWidth = 1f
        }
        fit.rows.forEachIndexed { i, r ->
            if (r.day.isNotEmpty() && i > 0) c.drawLine(area.left, y - size - 1f, area.right, y - size - 1f, hair)
            if (r.day.isNotEmpty()) c.drawText(r.day, area.left, y, paint(size, ORANGE))
            c.drawText(r.time, timeX, y, paint(size, TEXT))
            c.drawText(r.unit, unitX, y, paint(size, if (r.test) ORANGE_HOT else TEXT, bold = r.test))
            if (venueCols > 0) c.drawText(r.venue.take(venueCols), venueX, y, paint(size, MUTED))
            // A test that day: a mark in the margin, where the eye starts the line.
            if (r.test) c.drawCircle(area.left - 8f, y - size * 0.35f, 2.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ORANGE })
            y += line
        }
        if (fit.more > 0) {
            c.drawText("+${fit.more} MORE", area.left, y, paint(size, FAINT))
        }
        // The week's tests at the foot, in the accent.
        var ty = area.bottom - (tests.size - 1) * size * TEST_LINE
        for (t in tests) {
            c.drawText(t, area.left, ty, paint(size * 0.95f, ORANGE))
            ty += size * TEST_LINE
        }
        return bmp
    }

    private const val LINE = 1.34f
    private const val TEST_LINE = 1.3f
    private const val MAX_TESTS = 2

    /** The classes drawn, the text size, and how many did not fit (said as "+N MORE"). */
    private data class Fit(val rows: List<FaceRow>, val size: Float, val more: Int)

    /**
     * The largest size at which every class fits the area — height, and the
     * widest line's width. At the smallest, whatever still does not fit is
     * counted rather than cut mid-line.
     */
    private fun fit(rows: List<FaceRow>, tests: Int, area: RectF, face: Typeface): Fit {
        fun capacity(size: Float): Int {
            val testH = if (tests > 0) tests * size * TEST_LINE + 6f else 0f
            return ((area.height() - testH) / (size * LINE)).toInt().coerceAtLeast(1)
        }
        val unitCols = (rows.maxOfOrNull { it.unit.length } ?: 3).coerceAtLeast(3)
        val venueCols = rows.maxOfOrNull { it.venue.length } ?: 0
        val chars = 10 + unitCols + 1 + venueCols
        for (size in SIZES) {
            val cw = Paint().apply {
                textSize = size
                typeface = face
                letterSpacing = 0.06f
            }.measureText("0")
            if (rows.size <= capacity(size) && chars * cw <= area.width()) return Fit(rows, size, 0)
        }
        val size = SIZES.last()
        val cap = capacity(size)
        return if (rows.size <= cap) Fit(rows, size, 0) else Fit(rows.take(cap - 1), size, rows.size - (cap - 1))
    }

    private fun frame(c: Canvas, w: Float, h: Float) {
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val inset = 10f
        line.color = HAIRLINE
        line.strokeWidth = 1f
        c.drawRoundRect(RectF(inset, inset, w - inset, h - inset), 10f, 10f, line)
        line.color = ORANGE
        line.strokeWidth = 2f
        val arm = 18f
        for ((x, y, dx, dy) in listOf(Quad(inset, inset, 1f, 1f), Quad(w - inset, inset, -1f, 1f), Quad(inset, h - inset, 1f, -1f), Quad(w - inset, h - inset, -1f, -1f))) {
            c.drawLine(x, y, x + dx * arm, y, line)
            c.drawLine(x, y, x, y + dy * arm, line)
        }
    }

    // --- keeping it, sharing it ---------------------------------------------------------

    /** Where the face is kept: the app's cache, shared through the FileProvider. */
    fun file(context: Context): File = File(File(context.cacheDir, "watch").apply { mkdirs() }, "jarvis_face.png")

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Where he put the clock in oraimo's editor; the face keeps that corner clear. */
    fun corner(context: Context): ClockCorner =
        runCatching { ClockCorner.valueOf(prefs(context).getString("corner", null) ?: ClockCorner.TOP_RIGHT.name) }.getOrDefault(ClockCorner.TOP_RIGHT)

    fun setCorner(context: Context, corner: ClockCorner) {
        prefs(context).edit().putString("corner", corner.name).apply()
    }

    /**
     * Redraw the face if what it says has changed — a new week, a timetable
     * change, an accepted room — and remember that it has, across restarts, so
     * [nudgeIfDue] can say so once. True when a new image was written.
     */
    fun refresh(context: Context, m: FaceModel): Boolean {
        val key = m.toString().hashCode()
        val f = file(context)
        if (prefs(context).getInt("key", 0) == key && f.exists()) {
            // Drawn by a build that did not keep it in the photos: put it there once.
            if (prefs(context).getString("photo_uri", null) == null) runCatching { saveToPhotos(context, m.week) }
            return false
        }
        val words = runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.chakra_petch_bold) }.getOrNull() ?: Typeface.SANS_SERIF
        val data = runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.share_tech_mono_regular) }.getOrNull() ?: Typeface.MONOSPACE
        runCatching { f.outputStream().use { render(m, words, data).compress(Bitmap.CompressFormat.PNG, 100, it) } }.getOrElse { return false }
        prefs(context).edit().putInt("key", key).putBoolean("pending", true).apply()
        runCatching { saveToPhotos(context, m.week) }
        return true
    }

    /**
     * The face, in his photos too (2026-09-29, Brian: "sending over today's clock face on the
     * watch is hectic"). oraimo health takes no share — its custom dial only picks from the
     * gallery — so Jarvis's share sheet led nowhere and he had to save the picture himself.
     * Now every new face lands in Pictures/Jarvis as the newest photo (the last one Jarvis put
     * there is removed), so it is first in oraimo's picker. Android 10+; older phones share.
     */
    fun saveToPhotos(context: Context, week: String = ""): android.net.Uri? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        val resolver = context.contentResolver
        val p = prefs(context)
        p.getString("photo_uri", null)?.let { old -> runCatching { resolver.delete(android.net.Uri.parse(old), null, null) } }
        val name = "Jarvis watch face" + week.removePrefix("WEEK OF").trim().takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty() + ".png"
        val values =
            android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/Jarvis")
                put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
            }
        val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        val written = runCatching { resolver.openOutputStream(uri)?.use { out -> file(context).inputStream().use { it.copyTo(out) } } }.isSuccess
        if (!written) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        p.edit().putString("photo_uri", uri.toString()).apply()
        return uri
    }

    /**
     * This week's face as the watch's file ([Moyoung.faceFile]): the picture at the layout's size,
     * then its thumbnail, as the watch said in [layout] (240 × 296 and 140 × 163 on his). Null when
     * no face has been drawn yet, or the watch wants a compressed file Jarvis does not make.
     */
    fun faceFile(context: Context, layout: Moyoung.Reply.Layout?): ByteArray? {
        val f = file(context)
        if (!f.exists()) return null
        if (layout != null && layout.compression != 0xFF) return null
        val w = layout?.width ?: WatchFace.WIDTH
        val h = layout?.height ?: WatchFace.HEIGHT
        val tw = layout?.thumbWidth ?: THUMB_W
        val th = layout?.thumbHeight ?: THUMB_H
        val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath) ?: return null
        fun pixels(width: Int, height: Int): IntArray {
            if (width <= 0 || height <= 0) return IntArray(0)
            val sized = if (bmp.width == width && bmp.height == height) bmp else Bitmap.createScaledBitmap(bmp, width, height, true)
            return IntArray(width * height).also { sized.getPixels(it, 0, width, 0, 0, width, height) }
        }
        return Moyoung.faceFile(pixels(w, h), pixels(tw, th))
    }

    /** His watch's thumbnail (the face picker's preview), when the watch has not said. */
    private const val THUMB_W = 140
    private const val THUMB_H = 163

    /**
     * A new face goes onto the wrist by itself (2026-09-29, Brian: "sending over today's clock face
     * is hectic"): when the week or a room changed and the watch is linked, Jarvis sends it over
     * the link. At most one try an hour; a success clears the pending note, a failure leaves the
     * old nudge (his photos, oraimo) in place. Returns what happened, or null when nothing was due.
     */
    suspend fun pushIfDue(context: Context, watch: BleWatchProvider, nowMs: Long = System.currentTimeMillis()): String? {
        val p = prefs(context)
        val drawn = p.getInt("key", 0)
        if (drawn == 0 || drawn == p.getInt("pushed_key", 0) || !p.getBoolean("auto_push", true) || !watch.linked) return null
        if (nowMs - p.getLong("push_tried_at", 0L) < 60 * 60_000L) return null
        p.edit().putLong("push_tried_at", nowMs).apply()
        return push(context, watch)
    }

    /** Draw nothing new; send the face Jarvis has now. Words for whoever asked. */
    suspend fun push(context: Context, watch: BleWatchProvider): String {
        val p = prefs(context)
        val drawn = p.getInt("key", 0)
        val layout = watch.faceLayout()
        val bytes = faceFile(context, layout) ?: return if (layout != null && layout.compression != 0xFF) "The watch wants a compressed picture (type ${layout.compression}); use oraimo for now." else "No face drawn yet."
        val said = watch.sendFace(bytes)
        if (said.startsWith("Done")) {
            markShared(context)
            p.edit().putInt("pushed_key", drawn).apply()
        }
        p.edit().putString("push_said", said).apply()
        return said
    }

    /** The last push did not land (the nudge to use oraimo stays on until one does). */
    fun pushFailed(context: Context): Boolean = prefs(context).getString("push_said", null)?.startsWith("Done") == false

    /** Whether a new face goes on by itself (Settings; on unless he turns it off). */
    fun autoPush(context: Context): Boolean = prefs(context).getBoolean("auto_push", true)

    fun setAutoPush(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("auto_push", on).apply()
    }

    /** oraimo health, the app that puts a custom dial on the watch. */
    const val ORAIMO = "com.transsion.oraimohealth"

    /** The three taps left once the face is in his photos, said wherever the button is. */
    const val HOW = "In oraimo health: Watch faces → Custom → the Jarvis picture (newest in your photos) → Apply."

    /**
     * "Put it on the watch": the face is in his photos already; open oraimo health straight
     * away. Without oraimo (or on a phone too old for the photos), the share sheet as before.
     */
    fun putOnWatchIntent(context: Context): Intent {
        val inPhotos = prefs(context).getString("photo_uri", null) != null
        val oraimo = context.packageManager.getLaunchIntentForPackage(ORAIMO)
        return if (inPhotos && oraimo != null) oraimo.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED) else shareIntent(context)
    }

    /**
     * The face on his wrist is a picture he shared; when the one Jarvis has drawn
     * says something different, one quiet notification says so — in the day,
     * once, never more than daily — and a tap shares it. Only once he uses the
     * face ([markShared]) or has a watch linked.
     */
    fun nudgeIfDue(context: Context, hour: Int, watchLinked: Boolean, nowMs: Long = System.currentTimeMillis()) {
        val p = prefs(context)
        if (!p.getBoolean("pending", false)) return
        if (!(watchLinked || p.getLong("shared_at", 0L) > 0L)) return
        if (hour !in 8..20 || nowMs - p.getLong("nudged_at", 0L) < 20 * 60 * 60_000L) return
        val open = PendingIntent.getActivity(context, 0x4A46, putOnWatchIntent(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val share = PendingIntent.getActivity(context, 0x4A47, shareIntent(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val inPhotos = p.getString("photo_uri", null) != null
        val text = if (inPhotos) "It's in your photos already. Tap to open oraimo health. $HOW" else "Your classes and rooms as they stand. Tap to share it to oraimo health → Custom."
        val n =
            NotificationCompat.Builder(context, NotificationChannels.FACE)
                .setSmallIcon(com.jarvis.app.R.drawable.ic_stat_jarvis)
                .setContentTitle("This week's watch face is ready")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .addAction(0, "Share instead", share)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFY_ID, n) }
            .onSuccess { p.edit().putLong("nudged_at", nowMs).putBoolean("pending", false).apply() }
    }

    /** He shared the face: nothing is pending any more, and later ones may be offered. */
    fun markShared(context: Context) {
        prefs(context).edit().putLong("shared_at", System.currentTimeMillis()).putBoolean("pending", false).apply()
        runCatching { NotificationManagerCompat.from(context).cancel(NOTIFY_ID) }
    }

    private const val NOTIFY_ID = 0x4A46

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
