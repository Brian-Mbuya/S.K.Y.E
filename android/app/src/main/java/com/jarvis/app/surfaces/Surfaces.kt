package com.jarvis.app.surfaces

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import com.jarvis.app.MainActivity
import com.jarvis.app.R
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.ui.Commitment
import com.jarvis.app.ui.Headlines
import com.jarvis.app.watch.WatchLine
import java.time.format.DateTimeFormatter

/**
 * Jarvis outside the app (2026-09-23: "make the UI and the UX like an extension
 * of the apps' UI … a big part of my life without even noticing it").
 *
 * Three of the phone's own surfaces carry the same line the home screen and
 * the wrist carry, from the same [JarvisContext]:
 *  - the live line in the shade and on the lock screen ([com.jarvis.app.watch.WatchLinkService]);
 *  - a home-screen widget — the next thing, what it asks, and the three after it;
 *  - a quick-settings tile — the next thing, one swipe down from anywhere.
 *
 * The worker [publish]es after every tick; the surfaces read the last snapshot
 * when the system asks them to draw. Nothing here decides anything.
 */
object Surfaces {
    private const val PREFS = "jarvis_surfaces"
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    data class Snapshot(val title: String, val text: String, val label: String, val lines: List<String>)

    fun snapshot(ctx: JarvisContext): Snapshot {
        val (title, text) = WatchLine.hud(ctx)
        val iv = ctx.classIntervention?.takeIf { it.speaks }
        val label =
            when {
                iv != null -> iv.status.replace('_', ' ')
                ctx.nextClass?.state?.name == "IN_CLASS" -> "NOW"
                else -> "NEXT"
            }
        val lines =
            runCatching {
                Headlines.upcoming(ctx.slots, ctx.reminders, ctx.deadlines, ctx.now, ctx.routine, ctx.place, ctx.changes, ctx.plan)
                    .filter { it.start.isAfter(ctx.now) && it.kind != Commitment.Kind.ROUTINE }
                    .drop(1)
                    .take(3)
                    .map { c ->
                        val day = if (c.start.toLocalDate() == ctx.now.toLocalDate()) "" else c.start.dayOfWeek.name.take(3) + " "
                        "$day${c.start.format(CLOCK)}  ${c.title}"
                    }
            }.getOrDefault(emptyList())
        return Snapshot(title, text, label, lines)
    }

    /** Remember the snapshot and redraw every surface that shows it. */
    fun publish(context: Context, ctx: JarvisContext) {
        val s = snapshot(ctx)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("title", s.title)
            .putString("text", s.text)
            .putString("label", s.label)
            .putString("lines", s.lines.joinToString("\n"))
            .apply()
        runCatching { NowWidget.redraw(context) }
        runCatching { TileService.requestListeningState(context, ComponentName(context, NowTile::class.java)) }
    }

    fun last(context: Context): Snapshot {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Snapshot(
            title = p.getString("title", null) ?: "Jarvis",
            text = p.getString("text", null) ?: "Open Jarvis once to wake it.",
            label = p.getString("label", null) ?: "NEXT",
            lines = p.getString("lines", null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty(),
        )
    }

    fun openApp(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            0x4A41,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}

/** The home-screen widget: NEXT, the thing, what it asks, and the three after it. */
class NowWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, views(context))
    }

    companion object {
        fun views(context: Context): RemoteViews {
            val s = Surfaces.last(context)
            return RemoteViews(context.packageName, R.layout.widget_now).apply {
                setTextViewText(R.id.widget_label, s.label)
                setTextViewText(R.id.widget_title, s.title)
                setTextViewText(R.id.widget_text, s.text)
                setTextViewText(R.id.widget_lines, s.lines.joinToString("\n").ifBlank { "Nothing else ahead." })
                setOnClickPendingIntent(R.id.widget_root, Surfaces.openApp(context))
            }
        }

        fun redraw(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, NowWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
        }
    }
}

/** The quick-settings tile: the next thing, a swipe down from anywhere; a tap opens Jarvis. */
class NowTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val s = Surfaces.last(this)
        qsTile?.apply {
            label = if (Build.VERSION.SDK_INT >= 29) "Jarvis" else s.title.take(24)
            if (Build.VERSION.SDK_INT >= 29) subtitle = s.title.take(40)
            contentDescription = "${s.title}. ${s.text}"
            icon = Icon.createWithResource(this@NowTile, R.drawable.ic_stat_jarvis)
            state = Tile.STATE_ACTIVE
            updateTile()
        }
    }

    @Suppress("DEPRECATION")
    override fun onClick() {
        super.onClick()
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(Surfaces.openApp(this))
        } else {
            startActivityAndCollapse(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
