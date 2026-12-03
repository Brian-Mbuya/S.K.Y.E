package com.jarvis.app.ui.skye

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarvis.app.launcher.AppEntry
import kotlinx.coroutines.launch

/** What a hold on an app offers: the phone's own app info, uninstall, and hiding it from the drawer. */
class DrawerActions(
    val open: (AppEntry) -> Unit,
    val info: (AppEntry) -> Unit,
    val uninstall: (AppEntry) -> Unit,
    val hide: (AppEntry) -> Unit,
    val pin: (AppEntry) -> Unit = {},
)

/** The drawer's grid: 5 × 6, or 4 × 5 at large text (board AppDrawerLarge, v3 D2). */
object DrawerGrid {
    fun cols(fontScale: Float) = if (fontScale >= 1.3f) 4 else 5
    fun rows(fontScale: Float) = if (fontScale >= 1.3f) 5 else 6

    /** A to Z, or most used first (minutes in the foreground over two weeks); a search keeps the ones that match. */
    fun order(apps: List<AppEntry>, query: String, mostUsed: Boolean): List<AppEntry> {
        val q = query.trim().lowercase()
        val list = if (q.isEmpty()) apps else apps.filter { it.label.lowercase().contains(q) }
        return if (mostUsed) list.sortedWith(compareByDescending<AppEntry> { it.minutes }.thenBy { it.label.lowercase() }) else list.sortedBy { it.label.lowercase() }
    }
}

/**
 * The app drawer (boards AppDrawer, AppDrawerDark, AppDrawerLarge; v3 D1–D3), like Microsoft Launcher: full screen, no
 * frame and no grid behind it; the search at the top (the keyboard only on a tap, filtering as he types, "No app called
 * “x”" when nothing matches) with the ⋮ menu beside it (A to Z, Most used, Hide apps); the apps' own icons as they are,
 * no tile, one line of name under each, 5 × 6 a page (4 × 5 at large text), pages side to side, the page dots under
 * them. A swipe down closes it (the launcher). Enter on a search with no app sends the line to Skye.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SkyeDrawer(
    apps: List<AppEntry>,
    query: String,
    onQuery: (String) -> Unit,
    actions: DrawerActions,
    onClose: () -> Unit,
    onTell: (String) -> Unit,
    focus: FocusRequester,
    insets: PageInsets,
) {
    val t = T
    val fontScale = LocalDensity.current.fontScale
    val cols = DrawerGrid.cols(fontScale)
    val rows = DrawerGrid.rows(fontScale)
    val large = cols == 4
    var mostUsed by rememberSaveable { mutableStateOf(false) }
    var hiding by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val shown = remember(apps, query, mostUsed) { DrawerGrid.order(apps, query, mostUsed) }
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 20.dp
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 12.dp
    Column(Modifier.fillMaxSize().background(t.bg).padding(top = top, bottom = bottom)) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Panel(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Image(SkyeIcons.Search, null, Modifier.size(18.dp), colorFilter = ColorFilter.tint(t.sub))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) Text("Search", style = words(16f, t.sub))
                        BasicTextField(
                            value = query,
                            onValueChange = onQuery,
                            singleLine = true,
                            textStyle = words(16f, t.text),
                            cursorBrush = SolidColor(t.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { if (shown.size == 1) actions.open(shown[0]) else if (shown.isEmpty() && query.isNotBlank()) onTell(query) }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Search apps" },
                        )
                    }
                }
            }
            Box {
                Box(Modifier.size(40.dp, 48.dp).clickable(role = Role.Button) { menu = !menu }.semantics { contentDescription = "App options" }, contentAlignment = Alignment.Center) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) { repeat(3) { Box(Modifier.size(4.dp).clip(CircleShape).background(t.sub)) } }
                }
                DropdownMenu(menu, { menu = false }, Modifier.background(t.panel)) {
                    DropdownMenuItem({ Text(if (!mostUsed) "✓ A to Z" else "A to Z", style = words(15f, t.text)) }, { mostUsed = false; menu = false })
                    DropdownMenuItem({ Text(if (mostUsed) "✓ Most used" else "Most used", style = words(15f, t.text)) }, { mostUsed = true; menu = false })
                    // Hide apps: while on, a tap on an app hides it instead of opening it.
                    DropdownMenuItem({ Text(if (hiding) "✓ Hide apps" else "Hide apps", style = words(15f, t.text)) }, { hiding = !hiding; menu = false })
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 18.dp)) {
            val perPage = cols * rows
            val pages = shown.chunked(perPage).ifEmpty { listOf(emptyList()) }
            val pager = rememberPagerState { pages.size }
            val scope = rememberCoroutineScope()
            Column(Modifier.fillMaxSize()) {
                HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { it }) { p ->
                    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                        pages[p].chunked(cols).forEach { line ->
                            Row(Modifier.fillMaxWidth().height(if (large) 120.dp else 106.dp)) {
                                line.forEach { a -> AppCell(a, actions, large, hiding, Modifier.weight(1f)) }
                                repeat(cols - line.size) { Box(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                if (pages.size > 1) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        pages.indices.forEach { i ->
                            val on = i == pager.currentPage
                            Box(
                                Modifier.size(28.dp, 32.dp).clickable(role = Role.Tab) { scope.launch { pager.animateScrollToPage(i) } }.semantics { contentDescription = "Page ${i + 1} of ${pages.size}" },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (on) Box(Modifier.size(8.dp).background(t.accent)) else Box(Modifier.size(6.dp).clip(CircleShape).background(t.off))
                            }
                        }
                    }
                }
            }
            if (shown.isEmpty() && query.isNotBlank()) {
                Text("No app called “${query.trim()}”", style = words(15f, t.sub), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 40.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppCell(a: AppEntry, actions: DrawerActions, large: Boolean, hiding: Boolean, modifier: Modifier) {
    val t = T
    var menu by remember { mutableStateOf(false) }
    val icon = if (large) 60.dp else 52.dp
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth().combinedClickable(role = Role.Button, onClick = { if (hiding) actions.hide(a) else actions.open(a) }, onLongClick = { menu = true }).semantics { contentDescription = a.label },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // The app's own icon, as it is: no tile, no chamfer, no tint (v3 D3). Only an app with no icon gets a letter.
            Box(Modifier.size(icon), contentAlignment = Alignment.Center) {
                if (a.icon != null) Image(a.icon, null, Modifier.size(icon))
                else Box(Modifier.size(icon).clip(CircleShape).background(t.iconBg), contentAlignment = Alignment.Center) { Text(a.label.take(1).uppercase(), style = words(if (large) 24f else 21f, t.iconFg, FontWeight.Bold)) }
            }
            // App names are the one place a name is ellipsised (G2's exception, as every launcher does).
            Text(a.label, style = words(if (large) 16f else 12.5f, if (hiding) t.sub else t.text), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 3.dp))
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Add to Home") }, { menu = false; actions.pin(a) })
            DropdownMenuItem({ Text("App info") }, { menu = false; actions.info(a) })
            DropdownMenuItem({ Text("Hide from apps") }, { menu = false; actions.hide(a) })
            if (!a.system) DropdownMenuItem({ Text("Uninstall") }, { menu = false; actions.uninstall(a) })
        }
    }
}
