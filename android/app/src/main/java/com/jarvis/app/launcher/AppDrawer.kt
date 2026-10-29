package com.jarvis.app.launcher

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.capture.Commands
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisType

/**
 * Every app, One UI's way (v8, 2026-09-25: "horizontal app drawer … not making
 * the keyboard block everything when I get into the app drawer"): pages side to
 * side with a dash for each, in his order (by use, or A–Z), and the search at
 * the bottom where the thumb already is. The keyboard comes up only when he taps
 * the search; a swipe down anywhere puts the drawer away.
 *
 * What he types searches the apps and is read, in the same line, the way the
 * capture bar reads it: Enter opens the best app — or, when nothing is called
 * that, tells Jarvis ("remind me to call mum at 5") — and the row above the
 * field says which it will be before he presses it.
 */
@Composable
fun AppDrawer(
    /** What the pages show: everything not hidden, in his order. */
    apps: List<AppEntry>,
    hiddenApps: List<AppEntry>,
    order: DrawerPages.Order,
    actions: AppActions,
    query: String,
    onQuery: (String) -> Unit,
    /** What Enter would tell Jarvis, when that is worth a row ([TellLine.of]). */
    tell: TellLine?,
    /** "Reminder saved — 17:00", just after he told Jarvis something. */
    saved: String?,
    onTell: () -> Unit,
    onOrder: (DrawerPages.Order) -> Unit,
    onHomeOptions: () -> Unit,
    focus: FocusRequester,
    onFocused: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    showHidden: Boolean = false,
    onShowHidden: (Boolean) -> Unit = {},
    /** Changes each time the drawer closes: it opens on its first page again. */
    resetKey: Int = 0,
    /** The on-phone brain's answer to what he asked here (2026-10-08): thinking, then the words. */
    brain: com.jarvis.app.capture.CaptureUiState? = null,
    onBrainYes: () -> Unit = {},
    onBrainClose: () -> Unit = {},
    /** What is ahead and can be moved, for "move" on its own (2026-10-09). */
    upcoming: List<com.jarvis.app.ui.Row> = emptyList(),
    onEditRow: (com.jarvis.app.ui.Row) -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    // The grid follows the words once he pauses, not every letter (2026-10-27, device audit D3: 60% of the search's frames
    // were late while the whole grid was refiltered and redrawn per keystroke). The field itself stays live; the first
    // letter and a cleared field answer at once.
    val settled by androidx.compose.runtime.produceState(query, query) {
        if (query.length > 1) kotlinx.coroutines.delay(SEARCH_SETTLE_MS)
        value = query
    }
    val matches = remember(settled, apps) { found(apps, settled) }
    val searching = query.isNotBlank()
    fun go() {
        val first = matches.firstOrNull()
        // A question is for Jarvis even when an app's name matches a word of it.
        if (tell?.kind == "ASK") onTell() else if (first != null) actions.open(first, null) else if (searching) onTell()
    }

    Column(modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        // The top edge: how many, and the drawer's own menu.
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("+", fontSize = 12.sp, fontFamily = JarvisType.Data, color = JarvisColors.Accent)
            Spacer(Modifier.width(7.dp))
            val header =
                when {
                    showHidden -> "HIDDEN · ${hiddenApps.size}"
                    CommandMenu.isMenu(query) -> "COMMANDS · ${CommandMenu.ITEMS.size}"
                    CommandMenu.isMoveOnly(query) -> "MOVE · ${upcoming.size}"
                    searching -> "MATCHES · ${matches.size}"
                    else -> "APPS · ${apps.size}" + if (order == DrawerPages.Order.BY_USE) " · BY USE" else " · A–Z"
                }
            Text(header, fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.TextMuted, modifier = Modifier.weight(1f))
            Box {
                Box(Modifier.size(42.dp).clip(CircleShape).clickable { menu = true }, contentAlignment = Alignment.Center) {
                    Text("⋮", fontSize = 19.sp, color = JarvisColors.TextMuted)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = JarvisColors.Surface2) {
                    OrderItem("By use — most opened first", order == DrawerPages.Order.BY_USE) {
                        menu = false
                        onOrder(DrawerPages.Order.BY_USE)
                    }
                    OrderItem("A to Z", order == DrawerPages.Order.A_TO_Z) {
                        menu = false
                        onOrder(DrawerPages.Order.A_TO_Z)
                    }
                    HorizontalDivider(color = JarvisColors.HairlineSoft, modifier = Modifier.padding(vertical = 2.dp))
                    if (hiddenApps.isNotEmpty()) {
                        DropdownMenuItem(text = { Text("Hidden apps · ${hiddenApps.size}", fontSize = 14.sp, color = JarvisColors.Text) }, onClick = { menu = false; onShowHidden(true) })
                    }
                    DropdownMenuItem(text = { Text("Home settings", fontSize = 14.sp, color = JarvisColors.Text) }, onClick = { menu = false; onHomeOptions() })
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                showHidden -> Hidden(hiddenApps, actions, onDone = { onShowHidden(false) })
                // The › or "/" shows every command; "move" alone, what can be moved (2026-10-09).
                CommandMenu.isMenu(query) -> CommandList(onPick = { line -> onQuery(line); runCatching { focus.requestFocus() } })
                CommandMenu.isMoveOnly(query) -> UpcomingList(upcoming, onEditRow)
                searching -> Results(query, matches, tell, actions, onTell)
                else -> Pages(apps, actions, resetKey)
            }
        }

        if (!saved.isNullOrBlank()) {
            Text(saved, fontSize = 13.sp, color = JarvisColors.Ok, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
        }
        if (brain?.asked != null) {
            Box(Modifier.padding(horizontal = 14.dp)) { com.jarvis.app.capture.AnswerCard(brain, onYes = onBrainYes, onClose = onBrainClose) }
        }
        SearchField(query, onQuery, onGo = { go() }, focus = focus, onFocused = onFocused, modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 10.dp))
    }
}

/**
 * The apps a search finds: by name, a word in the name, anywhere in it, the
 * package — and, when none, the one a slip of the thumb meant ("whatsap").
 */
internal fun found(apps: List<AppEntry>, query: String): List<AppEntry> {
    val direct = DrawerPages.search(apps, query, { it.label }, { it.packageName }, { it.minutes })
    if (direct.isNotEmpty() || query.trim().length < 4) return direct
    val meant = Commands.bestMatch(query, apps.map { it.label }) ?: return emptyList()
    return apps.filter { it.label == meant }
}

@Composable
private fun OrderItem(label: String, on: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, fontSize = 14.sp, color = if (on) JarvisColors.Accent else JarvisColors.Text) },
        leadingIcon = { Text(if (on) "●" else "○", fontSize = 11.sp, color = if (on) JarvisColors.Accent else JarvisColors.TextFaint) },
        onClick = onClick,
    )
}

/** The pages: a fixed grid each, as many as his apps need, a dash for each under them. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Pages(apps: List<AppEntry>, actions: AppActions, resetKey: Int = 0) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val dots = 26.dp
        val (columns, rows) = DrawerPages.grid(maxWidth.value, (maxHeight - dots).value)
        val pages = DrawerPages.pages(apps, columns * rows)
        val pager = rememberPagerState { pages.size }
        LaunchedEffect(resetKey) { if (pager.currentPage != 0) pager.scrollToPage(0) }
        Column(Modifier.fillMaxSize()) {
            HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 1) { page ->
                Grid(pages.getOrElse(page) { emptyList() }, columns, rows, actions)
            }
            Box(Modifier.fillMaxWidth().height(dots), contentAlignment = Alignment.Center) {
                PageDots(pages.size, pager.currentPage)
            }
        }
    }
}

@Composable
private fun Grid(items: List<AppEntry>, columns: Int, rows: Int, actions: AppActions) {
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        for (r in 0 until rows) {
            Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                for (c in 0 until columns) {
                    val app = items.getOrNull(r * columns + c)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (app != null) key(app.key) { AppCell(app, actions, iconSize = 50.dp) }
                    }
                }
            }
        }
    }
}

/** Rows of apps, as many as there are, at the width the drawer has. */
@Composable
private fun AppRows(items: List<AppEntry>, columns: Int, actions: AppActions, highlightFirst: Boolean = false) {
    items.chunked(columns).forEachIndexed { r, row ->
        Row(Modifier.fillMaxWidth()) {
            row.forEachIndexed { c, app ->
                key(app.key) { AppCell(app, actions, Modifier.weight(1f), iconSize = 50.dp, highlight = highlightFirst && r == 0 && c == 0) }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/**
 * What the search found, sitting on the field (nearest the thumb): the apps —
 * the one Enter opens ringed — then what Jarvis would do with the line, and
 * when nothing on the phone is called that, the web and the Play Store.
 */
@Composable
private fun Results(query: String, matches: List<AppEntry>, tell: TellLine?, actions: AppActions, onTell: () -> Unit) {
    val context = LocalContext.current
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 10.dp), contentAlignment = Alignment.BottomCenter) {
        val (columns, _) = DrawerPages.grid(maxWidth.value, maxHeight.value)
        Column(Modifier.fillMaxWidth()) {
            if (matches.isNotEmpty()) {
                AppRows(matches.take(columns * RESULT_ROWS), columns, actions, highlightFirst = true)
            } else {
                Text("No app called “${query.trim()}”.", fontSize = 13.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
            }
            tell?.let { TellRow(it, enterTells = matches.isEmpty(), onTell = onTell) }
            if (matches.isEmpty()) {
                LinkRow("Search the web for “${query.trim()}”") { HomeSystem.webSearch(context, query.trim()) }
                LinkRow("Find “${query.trim()}” in the Play Store") { HomeSystem.playStore(context, query.trim()) }
            }
        }
    }
}

/** Search results never need more than this many rows; the best are at the bottom anyway. */
private const val RESULT_ROWS = 3

/** How long the search waits for a pause before refiltering the grid. */
const val SEARCH_SETTLE_MS = 120L

@Composable
private fun TellRow(tell: TellLine, enterTells: Boolean, onTell: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(JarvisColors.Surface)
            .border(1.dp, JarvisColors.Accent.copy(alpha = if (enterTells) 0.75f else 0.35f), RoundedCornerShape(14.dp))
            .clickable { onTell() }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("SKYE · ${tell.kind}", fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 1.8.sp, color = JarvisColors.Accent)
            Text(tell.detail, fontSize = 14.sp, lineHeight = 19.sp, color = JarvisColors.Text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
        }
        Text(if (enterTells) "ENTER" else "TELL", fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.AccentHot, modifier = Modifier.padding(start = 10.dp))
    }
}

@Composable
private fun LinkRow(label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onClick() }.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, color = JarvisColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text("›", fontSize = 16.sp, fontFamily = JarvisType.Data, color = JarvisColors.Accent)
    }
}

/** What he hid, to bring back: hold one for "Show again". */
@Composable
private fun Hidden(apps: List<AppEntry>, actions: AppActions, onDone: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 10.dp), contentAlignment = Alignment.BottomCenter) {
        val (columns, rows) = DrawerPages.grid(maxWidth.value, (maxHeight - 60.dp).value)
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Hold one to show it again.", fontSize = 13.sp, color = JarvisColors.TextFaint, modifier = Modifier.weight(1f))
                Text("DONE", fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.Accent, modifier = Modifier.clickable { onDone() }.padding(8.dp))
            }
            AppRows(apps.take(columns * rows), columns, actions)
        }
    }
}
