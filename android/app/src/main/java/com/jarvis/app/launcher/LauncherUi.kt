package com.jarvis.app.launcher

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisType

/**
 * The dock: his five apps (pinned, or his most used until he pins), and the
 * crosshair that opens every app. A swipe up anywhere on it opens the drawer.
 */
@Composable
fun Dock(apps: List<AppEntry>, onOpen: (AppEntry) -> Unit, onDrawer: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 6.dp)
            .pointerInput(Unit) { detectVerticalDragGestures { _, drag -> if (drag < -12) onDrawer() } },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        apps.take(AppCatalog.DOCK_SIZE).forEach { app ->
            AppIcon(app, size = 44, modifier = Modifier.clickable { onOpen(app) })
        }
        repeat((AppCatalog.DOCK_SIZE - apps.size).coerceAtLeast(0)) { Spacer(Modifier.size(44.dp)) }
        // Every app: the same rounded square as the icons, outlined in the accent (v7).
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, JarvisColors.AccentDeep, RoundedCornerShape(12.dp)).clickable { onDrawer() },
            contentAlignment = Alignment.Center,
        ) {
            Text("⋯", fontSize = 20.sp, color = JarvisColors.Accent)
        }
    }
}

@Composable
private fun AppIcon(app: AppEntry, size: Int, modifier: Modifier = Modifier) {
    Box(modifier.size(size.dp), contentAlignment = Alignment.Center) {
        val icon = app.icon
        if (icon != null) {
            Image(icon, contentDescription = app.label, modifier = Modifier.size(size.dp))
        } else {
            Text(app.label.take(1).uppercase(), fontSize = 18.sp, fontFamily = JarvisType.Data, color = JarvisColors.TextMuted)
        }
    }
}

/**
 * Every app, as Jarvis sorts them: what he uses most, the rest, what he has
 * not opened in three weeks (folded), what he hid (folded). A search that
 * matches nothing becomes a line for Jarvis.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppDrawer(
    apps: List<AppEntry>,
    dock: List<String>,
    hidden: Set<String>,
    onOpen: (AppEntry) -> Unit,
    onClose: () -> Unit,
    onPin: (AppEntry, Boolean) -> Unit,
    onHide: (AppEntry, Boolean) -> Unit,
    onTellJarvis: (String) -> Unit,
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var showRare by remember { mutableStateOf(false) }
    var showHidden by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val sections = AppCatalog.sections(apps, hidden, System.currentTimeMillis(), query)
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Column(
        Modifier.fillMaxSize()
            .background(JarvisColors.Background)
            .statusBarsPadding()
            .pointerInput(Unit) { detectVerticalDragGestures { _, drag -> if (drag > 40) onClose() } },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("+", fontSize = 12.sp, fontFamily = JarvisType.Data, color = JarvisColors.Accent)
            Spacer(Modifier.width(7.dp))
            Text("APPS · ${apps.size - hidden.size}", fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.TextMuted, modifier = Modifier.weight(1f))
            Text("CLOSE", fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.TextFaint, modifier = Modifier.clickable { onClose() }.padding(8.dp))
        }
        // The search: first match on Enter; nothing matched, and Enter tells Jarvis instead.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp).border(1.dp, JarvisColors.Hairline, RoundedCornerShape(2.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("›", fontSize = 17.sp, fontFamily = JarvisType.Data, color = JarvisColors.Accent, modifier = Modifier.padding(end = 8.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text("Search apps — or tell Jarvis", fontSize = 15.sp, color = JarvisColors.TextFaint)
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = JarvisColors.Text, fontSize = 15.sp),
                    cursorBrush = SolidColor(JarvisColors.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions =
                        KeyboardActions(onGo = {
                            val first = (sections.used + sections.rest + sections.rare).firstOrNull()
                            if (first != null) onOpen(first) else if (query.isNotBlank()) onTellJarvis(query)
                        }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 40.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (query.isNotBlank() && sections.used.isEmpty() && sections.rest.isEmpty() && sections.rare.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "No app called “$query”. Enter tells Jarvis instead.",
                        fontSize = 13.sp,
                        color = JarvisColors.TextFaint,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 14.dp).clickable { onTellJarvis(query) },
                    )
                }
            }
            section("YOU USE", sections.used, dock, hidden, onOpen, onPin, onHide, context)
            section(if (query.isBlank()) "EVERYTHING ELSE" else "MATCHES", sections.rest, dock, hidden, onOpen, onPin, onHide, context)
            if (sections.rare.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Header("NOT OPENED IN ${AppCatalog.RARE_DAYS} DAYS · ${sections.rare.size}", if (showRare) "FOLD" else "SHOW") { showRare = !showRare }
                }
                if (showRare) appItems(sections.rare, dock, hidden, onOpen, onPin, onHide, context)
            }
            if (sections.hidden.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Header("HIDDEN · ${sections.hidden.size}", if (showHidden) "FOLD" else "SHOW") { showHidden = !showHidden }
                }
                if (showHidden) appItems(sections.hidden, dock, hidden, onOpen, onPin, onHide, context)
            }
        }
    }
}

private fun LazyGridScope.section(
    title: String,
    apps: List<AppEntry>,
    dock: List<String>,
    hidden: Set<String>,
    onOpen: (AppEntry) -> Unit,
    onPin: (AppEntry, Boolean) -> Unit,
    onHide: (AppEntry, Boolean) -> Unit,
    context: android.content.Context,
) {
    if (apps.isEmpty()) return
    item(span = { GridItemSpan(maxLineSpan) }) { Header(title, "") {} }
    appItems(apps, dock, hidden, onOpen, onPin, onHide, context)
}

private fun LazyGridScope.appItems(
    apps: List<AppEntry>,
    dock: List<String>,
    hidden: Set<String>,
    onOpen: (AppEntry) -> Unit,
    onPin: (AppEntry, Boolean) -> Unit,
    onHide: (AppEntry, Boolean) -> Unit,
    context: android.content.Context,
) {
    items(apps, key = { "${it.key}#${apps.hashCode()}" }) { app -> AppCell(app, app.key in dock, app.key in hidden, onOpen, onPin, onHide, context) }
}

@Composable
private fun Header(title: String, action: String, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 9.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.8.sp, color = JarvisColors.TextFaint)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(JarvisColors.HairlineSoft))
        if (action.isNotBlank()) {
            Text(action, fontSize = 9.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.Accent, modifier = Modifier.clickable { onAction() }.padding(start = 10.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppCell(
    app: AppEntry,
    pinned: Boolean,
    isHidden: Boolean,
    onOpen: (AppEntry) -> Unit,
    onPin: (AppEntry, Boolean) -> Unit,
    onHide: (AppEntry, Boolean) -> Unit,
    context: android.content.Context,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(2.dp)).combinedClickable(onClick = { onOpen(app) }, onLongClick = { menu = true }).padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppIcon(app, size = 42)
            Text(
                app.label,
                fontSize = 11.sp,
                color = if (isHidden) JarvisColors.TextFaint else JarvisColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp),
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = JarvisColors.Surface2) {
            DropdownMenuItem(text = { Text(if (pinned) "Unpin from dock" else "Pin to dock") }, onClick = { menu = false; onPin(app, !pinned) })
            DropdownMenuItem(text = { Text(if (isHidden) "Show again" else "Hide") }, onClick = { menu = false; onHide(app, !isHidden) })
            DropdownMenuItem(text = { Text("App info") }, onClick = { menu = false; AppCatalog.details(context, app) })
            DropdownMenuItem(text = { Text("Uninstall") }, onClick = { menu = false; AppCatalog.uninstall(context, app) })
        }
    }
}
