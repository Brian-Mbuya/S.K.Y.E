package com.jarvis.app.ui.skye

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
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

/**
 * ALL APPS (canvas "Apps · swipe up"): the search, then every app A–Z in pages of four across, side to side, with the
 * page dots and arrows under them. A search that matches no app is a line for Skye: Enter tells her.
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
    val shown = remember(apps, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) apps.sortedBy { it.label.lowercase() } else apps.filter { it.label.lowercase().contains(q) }.sortedBy { !it.label.lowercase().startsWith(q) }
    }
    PageColumn(insets, gap = 18.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Panel(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(SkyeIcons.Search, null, Modifier.size(18.dp), colorFilter = ColorFilter.tint(t.sub))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) Text("Search apps", style = words(15f, t.sub))
                        BasicTextField(
                            value = query,
                            onValueChange = onQuery,
                            singleLine = true,
                            textStyle = words(15f, t.text),
                            cursorBrush = SolidColor(t.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { if (shown.size == 1) actions.open(shown[0]) else if (query.isNotBlank()) onTell(query) }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Search apps" },
                        )
                    }
                }
            }
            IconBox(SkyeIcons.Down, "Close apps and go home", onClose, size = 46.dp)
        }
        Kicker(if (query.isBlank()) "ALL APPS · A–Z" else "${shown.size} MATCH${if (shown.size == 1) "" else "ES"}")
        if (shown.isEmpty() && query.isNotBlank()) {
            Panel(onClick = { onTell(query) }) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Diamond()
                    Text("Tell Skye: “$query”", style = words(15f, t.text), modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Image(SkyeIcons.Arrow, null, Modifier.size(18.dp), colorFilter = ColorFilter.tint(t.skyeText))
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val rows = (maxHeight.value / 92f).toInt().coerceAtLeast(1)
            val perPage = rows * 4
            val pages = shown.chunked(perPage).ifEmpty { listOf(emptyList()) }
            val pager = rememberPagerState { pages.size }
            val scope = rememberCoroutineScope()
            Column(Modifier.fillMaxSize()) {
                HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { it }) { p ->
                    Column(Modifier.fillMaxSize()) {
                        pages[p].chunked(4).forEach { line ->
                            Row(Modifier.fillMaxWidth().height(92.dp)) {
                                line.forEach { a -> AppCell(a, actions, Modifier.weight(1f)) }
                                repeat(4 - line.size) { Box(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                if (pages.size > 1) {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp).clip(cut(9.dp)).background(t.iconBg).clickable(role = Role.Button) { scope.launch { pager.animateScrollToPage((pager.currentPage - 1).coerceAtLeast(0)) } }.semantics { contentDescription = "Previous page" }, contentAlignment = Alignment.Center) {
                            Text("‹", style = words(18f, t.iconFg))
                        }
                        pages.indices.forEach { i ->
                            val on = i == pager.currentPage
                            Box(Modifier.width(if (on) 18.dp else 6.dp).height(4.dp).background(if (on) t.accent else t.dotOff).clickable(role = Role.Tab) { scope.launch { pager.animateScrollToPage(i) } }.semantics { contentDescription = "Page ${i + 1}" })
                        }
                        Box(Modifier.size(44.dp).clip(cut(9.dp)).background(t.iconBg).clickable(role = Role.Button) { scope.launch { pager.animateScrollToPage((pager.currentPage + 1).coerceAtMost(pages.lastIndex)) } }.semantics { contentDescription = "Next page" }, contentAlignment = Alignment.Center) {
                            Text("›", style = words(18f, t.iconFg))
                        }
                    }
                    Text("Swipe sideways for more · ${pager.currentPage + 1} of ${pages.size}", style = words(13f, t.sub), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppCell(a: AppEntry, actions: DrawerActions, modifier: Modifier) {
    val t = T
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth().clip(cut(6.dp)).combinedClickable(role = Role.Button, onClick = { actions.open(a) }, onLongClick = { menu = true }).padding(vertical = 4.dp).semantics { contentDescription = a.label },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(56.dp).then(if (a.icon == null) Modifier.clip(cut(10.dp)).background(t.iconBg) else Modifier), contentAlignment = Alignment.Center) {
                if (a.icon != null) Image(a.icon, null, Modifier.size(52.dp))
                else Text(a.label.take(1).uppercase(), style = words(20f, t.iconFg, FontWeight.SemiBold))
            }
            Text(a.label, style = words(12f, t.text), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 2.dp))
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Add to Home") }, { menu = false; actions.pin(a) })
            DropdownMenuItem({ Text("App info") }, { menu = false; actions.info(a) })
            DropdownMenuItem({ Text("Hide from apps") }, { menu = false; actions.hide(a) })
            if (!a.system) DropdownMenuItem({ Text("Uninstall") }, { menu = false; actions.uninstall(a) })
        }
    }
}
