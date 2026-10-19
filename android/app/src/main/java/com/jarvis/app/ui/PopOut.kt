package com.jarvis.app.ui

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/**
 * One card, popped out over everything with what is behind it blurred (2026-10-19, Brian: "the messages in the phone
 * and its options are still not fully visible … you can only see the edge of buttons … make them pop out and the
 * background becomes blurry"). The card in the NEEDS YOU stack had grown in place inside a stack of fixed height, so its
 * buttons were cut off; here it has the whole screen: every word, every option as a full-width 48 dp button, Close,
 * and it scrolls if it is long. Android 12+ blurs the screen behind; older phones dim it.
 */
/** When the pop-out showed: its buttons ignore taps for [PopOutGuardMs] after (2026-10-19, a tap opened a card and answered it). */
val LocalPopShownAt = androidx.compose.runtime.compositionLocalOf { 0L }
const val PopOutGuardMs = 500L

@Composable
fun PopOut(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val shownAt = androidx.compose.runtime.remember { System.currentTimeMillis() }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { w ->
                if (Build.VERSION.SDK_INT >= 31) {
                    w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    w.attributes = w.attributes.apply { blurBehindRadius = 60 }
                }
                w.setDimAmount(0.55f)
            }
        }
        Box(Modifier.fillMaxWidth().imePadding().padding(16.dp).clickable(onClick = onDismiss, indication = null, interactionSource = null), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = 640.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Hud.Card)
                    .border(1.dp, Hud.Line2, RoundedCornerShape(16.dp))
                    // A tap on the card itself does not close it.
                    .clickable(onClick = {}, indication = null, interactionSource = null)
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) { androidx.compose.runtime.CompositionLocalProvider(LocalPopShownAt provides shownAt) { content() } }
        }
    }
}

/** The plain, readable face for words in a pop-out (the techy faces stay for labels). */
val PopBody = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 23.sp, color = Hud.Text)

@Composable
fun PopTitle(text: String) = Text(text, style = PopBody.copy(fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold))

@Composable
fun PopText(text: String, color: Color = Hud.Muted) = Text(text, style = PopBody.copy(fontSize = 15.sp, lineHeight = 22.sp, color = color))

/** One answer as a full-width button, at least 48 dp tall. */
@Composable
fun PopButton(label: String, tint: Color, filled: Boolean = false, onClick: () -> Unit) {
    val shownAt = LocalPopShownAt.current
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(26.dp))
            .then(if (filled) Modifier.background(tint) else Modifier.border(1.dp, tint, RoundedCornerShape(26.dp)))
            .clickable { if (System.currentTimeMillis() - shownAt >= PopOutGuardMs) onClick() }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = PopBody.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (filled) Hud.Ground else tint))
    }
}
