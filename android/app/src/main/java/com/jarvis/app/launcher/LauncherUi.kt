package com.jarvis.app.launcher

import android.graphics.Rect
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisType

/**
 * What an app's icon can do, wherever it is drawn — the dock, the drawer, FOR
 * NOW. The launcher wires these to the phone; the screen renderings leave them
 * empty, so every piece draws from its arguments alone.
 */
class AppActions(
    /** Open it; given where its icon is, the app grows out of it. */
    val open: (AppEntry, Rect?) -> Unit = { _, _ -> },
    val pin: (AppEntry, Boolean) -> Unit = { _, _ -> },
    val hide: (AppEntry, Boolean) -> Unit = { _, _ -> },
    val pinned: (AppEntry) -> Boolean = { false },
    val hidden: (AppEntry) -> Boolean = { false },
    /** Notifications it has waiting ([Badges]). */
    val badge: (AppEntry) -> Int = { 0 },
    /** Its own shortcuts, read when its menu opens. */
    val shortcuts: suspend (AppEntry) -> List<AppCatalog.Shortcut> = { emptyList() },
    val startShortcut: (AppCatalog.Shortcut) -> Unit = {},
    val info: (AppEntry) -> Unit = {},
    val uninstall: (AppEntry) -> Unit = {},
)

/** Text over his wallpaper keeps a soft shadow, as every launcher's does, so it reads on any picture. */
object LauncherText {
    val shadow = Shadow(color = Color.Black.copy(alpha = 0.7f), offset = Offset(0f, 1.5f), blurRadius = 6f)

    val label = TextStyle(fontSize = 11.5.sp, color = JarvisColors.Text.copy(alpha = 0.92f), fontFamily = JarvisType.Words)
    val labelOnWallpaper = label.copy(shadow = shadow)
    val section = TextStyle(fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Text.copy(alpha = 0.78f), shadow = shadow)
}

/**
 * Where an icon is, read only when it is tapped: kept out of Compose state, so
 * an icon sliding with its page never redraws anything.
 */
class IconPlace {
    var coordinates: LayoutCoordinates? = null

    fun rect(): Rect? =
        coordinates?.takeIf { it.isAttached }?.boundsInWindow()?.let { Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) }
}

/** An app's icon, with the number of notifications it has waiting at its corner. */
@Composable
fun AppIcon(app: AppEntry, size: Dp, badge: Int = 0, modifier: Modifier = Modifier) {
    Box(modifier.size(size)) {
        val icon = app.icon
        if (icon != null) {
            Image(icon, contentDescription = app.label, modifier = Modifier.fillMaxSize())
        } else {
            // No icon (a rendering, or an app that gave none): its initial on the ring's square.
            Box(
                Modifier.fillMaxSize().clip(RoundedCornerShape(size * 0.28f)).background(JarvisColors.Surface3).border(1.dp, JarvisColors.Hairline, RoundedCornerShape(size * 0.28f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(app.label.take(1).uppercase(), fontSize = (size.value * 0.4f).sp, fontFamily = JarvisType.Data, color = JarvisColors.AccentHot)
            }
        }
        val count = Badges.label(badge)
        if (count.isNotEmpty()) {
            Box(
                Modifier.align(Alignment.TopEnd)
                    .offset(x = 5.dp, y = (-4).dp)
                    .height(17.dp)
                    .widthIn(min = 17.dp)
                    .clip(RoundedCornerShape(50))
                    .background(JarvisColors.Accent)
                    .border(1.5.dp, JarvisColors.Background, RoundedCornerShape(50))
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(count, fontSize = 9.5.sp, lineHeight = 10.sp, fontWeight = FontWeight.Bold, fontFamily = JarvisType.Data, color = JarvisColors.OnAccent)
            }
        }
    }
}

/**
 * One app as a cell: its icon, its name under it, a tap to open it from where it
 * is, and a hold for its menu — its own shortcuts first, then pin, hide, info,
 * uninstall — with the little knock of a long press.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppCell(
    app: AppEntry,
    actions: AppActions,
    modifier: Modifier = Modifier,
    iconSize: Dp = 50.dp,
    label: Boolean = true,
    onWallpaper: Boolean = false,
    /** The one Enter would open: ringed in the accent. */
    highlight: Boolean = false,
) {
    val haptics = LocalHapticFeedback.current
    val place = remember { IconPlace() }
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .then(if (highlight) Modifier.border(1.dp, JarvisColors.Accent.copy(alpha = 0.8f), RoundedCornerShape(12.dp)) else Modifier)
                .combinedClickable(
                    onClick = { actions.open(app, place.rect()) },
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menu = true
                    },
                )
                .padding(vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppIcon(app, iconSize, actions.badge(app), Modifier.onGloballyPositioned { place.coordinates = it })
            if (label) {
                Text(
                    app.label,
                    style = if (onWallpaper) LauncherText.labelOnWallpaper else LauncherText.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp, start = 3.dp, end = 3.dp),
                )
            }
        }
        AppMenu(app, expanded = menu, actions = actions, onDismiss = { menu = false })
    }
}

/** The long-press menu: the app's own shortcuts (as the home app, Jarvis may read them), then what Jarvis does with it. */
@Composable
fun AppMenu(app: AppEntry, expanded: Boolean, actions: AppActions, onDismiss: () -> Unit) {
    var shortcuts by remember(app.key) { mutableStateOf<List<AppCatalog.Shortcut>>(emptyList()) }
    LaunchedEffect(expanded, app.key) {
        if (expanded) shortcuts = runCatching { actions.shortcuts(app) }.getOrDefault(emptyList())
    }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, containerColor = JarvisColors.Surface2) {
        Text(
            app.label.uppercase(),
            fontSize = 10.sp,
            fontFamily = JarvisType.Data,
            letterSpacing = 1.8.sp,
            color = JarvisColors.TextFaint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp).widthIn(max = 220.dp),
        )
        shortcuts.forEach { s ->
            DropdownMenuItem(
                text = { MenuText(s.label) },
                leadingIcon = {
                    val icon = s.icon
                    if (icon != null) Image(icon, contentDescription = null, modifier = Modifier.size(22.dp)) else Spacer(Modifier.size(22.dp))
                },
                onClick = {
                    onDismiss()
                    actions.startShortcut(s)
                },
            )
        }
        if (shortcuts.isNotEmpty()) HorizontalDivider(color = JarvisColors.HairlineSoft, modifier = Modifier.padding(vertical = 2.dp))
        val pinned = actions.pinned(app)
        val hidden = actions.hidden(app)
        DropdownMenuItem(text = { MenuText(if (pinned) "Unpin from dock" else "Pin to dock") }, onClick = { onDismiss(); actions.pin(app, !pinned) })
        DropdownMenuItem(text = { MenuText(if (hidden) "Show again" else "Hide") }, onClick = { onDismiss(); actions.hide(app, !hidden) })
        DropdownMenuItem(text = { MenuText("App info") }, onClick = { onDismiss(); actions.info(app) })
        // A system app cannot be uninstalled; the menu does not pretend otherwise.
        if (!app.system) DropdownMenuItem(text = { MenuText("Uninstall", JarvisColors.Danger) }, onClick = { onDismiss(); actions.uninstall(app) })
    }
}

@Composable
private fun MenuText(text: String, color: Color = JarvisColors.Text) {
    Text(text, fontSize = 14.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * The dock (v8): his five apps (pinned, or his most used until he pins) on a
 * faint plate, and the square that opens every app. The same on both home
 * pages; a swipe up on it opens the drawer, as a swipe up anywhere on HOME does.
 */
@Composable
fun Dock(apps: List<AppEntry>, actions: AppActions, onDrawer: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(JarvisColors.Background.copy(alpha = 0.38f))
            .border(1.dp, JarvisColors.Text.copy(alpha = 0.08f), RoundedCornerShape(22.dp))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        apps.take(AppCatalog.DOCK_SIZE).forEach { app -> AppCell(app, actions, Modifier.weight(1f), iconSize = 48.dp, label = false) }
        repeat((AppCatalog.DOCK_SIZE - apps.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
        Box(Modifier.weight(1f).padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(JarvisColors.Background.copy(alpha = 0.55f))
                    .border(1.dp, JarvisColors.Accent.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
                    .clickable { onDrawer() },
                contentAlignment = Alignment.Center,
            ) {
                AppsGlyph(JarvisColors.Accent)
            }
        }
    }
}

/** "Every app": a three-by-three of points, in the accent. */
@Composable
private fun AppsGlyph(color: Color) {
    Canvas(Modifier.size(18.dp)) {
        val step = size.width / 3f
        val r = 1.9.dp.toPx()
        for (row in 0 until 3) for (col in 0 until 3) drawCircle(color, r, Offset(step * col + step / 2f, step * row + step / 2f))
    }
}

/** A dash per page, the current one long and in the accent. */
@Composable
fun PageDots(count: Int, current: Int, modifier: Modifier = Modifier) {
    if (count < 2) return
    // Five pages: each dash in its page's colour (INBOX sky, BODY teal, HOME, TODAY orange, WEEK violet).
    val tints =
        if (count == 5) listOf(com.jarvis.app.ui.PageTint.Inbox, com.jarvis.app.ui.PageTint.Body, JarvisColors.Text, com.jarvis.app.ui.PageTint.Today, com.jarvis.app.ui.PageTint.Week)
        else List(count) { JarvisColors.Accent }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            val on = i == current
            val width by animateDpAsState(if (on) 18.dp else 6.dp, label = "page")
            Box(Modifier.height(4.dp).width(width).clip(RoundedCornerShape(2.dp)).background(if (on) tints[i] else tints[i].copy(alpha = 0.38f)))
        }
    }
}

/**
 * The one field (v8): every app, or a line for Jarvis. On the home screen it is
 * a pill that opens the drawer's search; the drawer's is the field itself, at
 * the bottom where the thumb is — and the keyboard only ever comes up when he
 * taps it.
 */
@Composable
fun SearchPill(onClick: () -> Unit, modifier: Modifier = Modifier, onCommands: (() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(JarvisColors.Background.copy(alpha = 0.6f))
            .border(1.dp, JarvisColors.Text.copy(alpha = 0.12f), RoundedCornerShape(24.dp))
            .clickable { onClick() }
            .padding(start = 4.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The ›: every command Jarvis takes (2026-10-09).
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).clickable { (onCommands ?: onClick)() }, contentAlignment = Alignment.Center) {
            Text("›", fontSize = 19.sp, fontFamily = JarvisType.Data, color = JarvisColors.Accent)
        }
        Text(SEARCH_HINT, fontSize = 15.sp, color = JarvisColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}

const val SEARCH_HINT = "Search apps, or tell Jarvis"

/** The drawer's field: the same pill, typed into. Enter does [onGo]; ✕ clears it. */
@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, onGo: () -> Unit, focus: FocusRequester, onFocused: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(JarvisColors.Surface2)
            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(24.dp))
            .padding(start = 4.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The ›: every command Jarvis takes, or back to the apps (2026-10-09).
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).clickable { onQuery(if (query.trim() == "/") "" else "/") }, contentAlignment = Alignment.Center) {
            Text(if (query.trim() == "/") "‹" else "›", fontSize = 19.sp, fontFamily = JarvisType.Data, color = JarvisColors.Accent)
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text(SEARCH_HINT, fontSize = 15.sp, color = JarvisColors.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // The field keeps its own text (2026-10-12): it showed the view model's, which arrives a frame
            // late, so fast typing lost letters ("browse the internet for informat"). What comes back from
            // outside — a clear after Enter, the › menu — still lands, unless it is our own text catching up.
            var local by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(query, androidx.compose.ui.text.TextRange(query.length))) }
            val sent = remember { mutableSetOf<String>() }
            if (query == local.text) {
                sent.clear()
            } else if (query !in sent) {
                local = androidx.compose.ui.text.input.TextFieldValue(query, androidx.compose.ui.text.TextRange(query.length))
                sent.clear()
            }
            BasicTextField(
                value = local,
                onValueChange = {
                    val changed = it.text != local.text
                    local = it
                    if (changed) {
                        sent += it.text
                        onQuery(it.text)
                    }
                },
                singleLine = true,
                textStyle = TextStyle(color = JarvisColors.Text, fontSize = 15.sp, fontFamily = JarvisType.Words),
                cursorBrush = SolidColor(JarvisColors.Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onGo() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { onFocused(it.isFocused) },
            )
        }
        if (query.isNotEmpty()) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).clickable { onQuery("") }, contentAlignment = Alignment.Center) {
                Text("✕", fontSize = 14.sp, color = JarvisColors.TextMuted)
            }
        }
    }
}
