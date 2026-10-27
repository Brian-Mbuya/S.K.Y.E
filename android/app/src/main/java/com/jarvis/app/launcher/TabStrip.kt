package com.jarvis.app.launcher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ui.Hud
import com.jarvis.app.ui.SafeArea

/** One tab of the strip: its label and the colour it lights in (Brian's spec: red only ever means bad news). */
internal data class Tab(val label: String, val accent: Color)

/**
 * The tab strip (Brian's spec, step 2, 2026-10-27): BODY · HOME · TASKS · MONEY across the top, mono 10sp, 44dp tall,
 * a 2dp underline in the tab's colour. The underline follows the finger (drawn from the pager's offset, so a swipe
 * redraws one line and recomposes nothing); a tap goes to that tab.
 */
@Composable
internal fun TabStrip(tabs: List<Tab>, pager: PagerState, onTap: (Int) -> Unit, modifier: Modifier = Modifier) {
    val bar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val current by remember(pager) { derivedStateOf { pager.currentPage } }
    Row(
        modifier
            .fillMaxWidth()
            .padding(top = maxOf(SafeArea.Strip, bar), start = SafeArea.Side, end = SafeArea.Side)
            .height(SafeArea.StripHeight)
            .drawBehind {
                val w = size.width / tabs.size
                val at = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, tabs.size - 1f)
                val line = 2.dp.toPx()
                // The rule under all four, then the lit part under the tab the pages stand on.
                drawRect(Hud.Line, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx()))
                drawRect(tabs[Math.round(at).coerceIn(0, tabs.size - 1)].accent, Offset(at * w + w * 0.2f, size.height - line), Size(w * 0.6f, line))
            },
    ) {
        tabs.forEachIndexed { i, tab ->
            Box(
                Modifier.weight(1f).fillMaxHeight().clickable(remember { MutableInteractionSource() }, indication = null) { onTap(i) },
                contentAlignment = Alignment.Center,
            ) {
                Text(tab.label, style = Hud.mono(10.sp, if (i == current) tab.accent else Hud.Faint, 2.sp))
            }
        }
    }
}
