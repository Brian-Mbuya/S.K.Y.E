package com.jarvis.app.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisType

/**
 * Hold the wallpaper (v8 — One UI's edit mode, in one panel): the wallpaper,
 * Jarvis's own settings, the way back to the phone's own launcher, and the three
 * choices a home screen should let him make — how the drawer is ordered, what a
 * swipe down does, and whether FOR NOW shows.
 */
@Composable
fun HomeOptions(
    order: DrawerPages.Order,
    onOrder: (DrawerPages.Order) -> Unit,
    swipeDown: AppCatalog.SwipeDown,
    onSwipeDown: (AppCatalog.SwipeDown) -> Unit,
    forNow: Boolean,
    onForNow: (Boolean) -> Unit,
    onWallpaper: () -> Unit,
    onJarvisSettings: () -> Unit,
    onHomeApp: () -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.5f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() },
    ) {
        Column(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(12.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(JarvisColors.Surface)
                .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(20.dp))
                // A tap on the panel stays on the panel.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(18.dp),
        ) {
            Text("HOME", fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 2.5.sp, color = JarvisColors.Accent)
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile("WALLPAPER", "▦", Modifier.weight(1f), onWallpaper)
                Tile("JARVIS", "◎", Modifier.weight(1f), onJarvisSettings)
                Tile("HOME APP", "⌂", Modifier.weight(1f), onHomeApp)
            }
            Choice("APP DRAWER", listOf("By use" to DrawerPages.Order.BY_USE, "A to Z" to DrawerPages.Order.A_TO_Z), order, onOrder)
            Choice("SWIPE DOWN", listOf("Notifications" to AppCatalog.SwipeDown.SHADE, "Search" to AppCatalog.SwipeDown.SEARCH), swipeDown, onSwipeDown)
            Choice("FOR NOW", listOf("On" to true, "Off" to false), forNow, onForNow)
        }
    }
}

@Composable
private fun Tile(label: String, glyph: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.height(76.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(JarvisColors.Surface2)
            .border(1.dp, JarvisColors.HairlineSoft, RoundedCornerShape(14.dp))
            .clickable { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(glyph, fontSize = 20.sp, color = JarvisColors.Accent)
        Text(label, fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.Text, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun <T> Choice(title: String, options: List<Pair<String, T>>, selected: T, onPick: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Text(title, fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.TextFaint)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (label, value) ->
                val on = value == selected
                Box(
                    Modifier.weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .then(if (on) Modifier.background(JarvisColors.Accent) else Modifier.border(1.dp, JarvisColors.Hairline, RoundedCornerShape(20.dp)))
                        .clickable { onPick(value) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) JarvisColors.OnAccent else JarvisColors.Text)
                }
            }
        }
    }
}

/**
 * The first time the new home shows (v8): every gesture once, in the order he
 * will want them, on one card — and never again after GOT IT.
 */
@Composable
fun Guide(onDone: () -> Unit) {
    Box(
        Modifier.fillMaxSize()
            .background(JarvisColors.Background.copy(alpha = 0.92f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDone() }
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp)) {
            Text("JARVIS HOME", fontSize = 12.sp, fontFamily = JarvisType.Data, letterSpacing = 3.sp, color = JarvisColors.Accent)
            Text(
                "Your home screen works the way your phone's does now — with Jarvis in it.",
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
                color = JarvisColors.Text,
                modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
            )
            GuideRow("↑", "Swipe up", "Every app, in pages. Search sits at the bottom; the keyboard waits for a tap.")
            GuideRow("↓", "Swipe down", "Your notifications.")
            GuideRow("→", "Swipe right", "The whole day: Jarvis's page.")
            GuideRow("◉", "Hold an app", "Its shortcuts. Pin it to the dock, or hide it.")
            GuideRow("▦", "Hold the wallpaper", "Wallpaper, drawer order, what swipe down does.")
            Box(
                Modifier.padding(top = 26.dp).fillMaxWidth().height(48.dp).clip(RoundedCornerShape(24.dp)).background(JarvisColors.Accent).clickable { onDone() },
                contentAlignment = Alignment.Center,
            ) {
                Text("GOT IT", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp, color = JarvisColors.OnAccent)
            }
        }
    }
}

@Composable
private fun GuideRow(glyph: String, gesture: String, what: String) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Box(Modifier.width(30.dp)) { Text(glyph, fontSize = 18.sp, color = JarvisColors.Accent) }
        Column(Modifier.weight(1f)) {
            Text(gesture.uppercase(), fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 1.8.sp, color = JarvisColors.AccentHot)
            Text(what, fontSize = 14.sp, lineHeight = 19.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 2.dp))
        }
    }
}
